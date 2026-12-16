package org.imdtv.iptvtv.recording

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.CategoryEntity
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.StreamFormat
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.repo.GuideProgramme
import org.imdtv.iptvtv.data.settings.AppSettings
import org.imdtv.iptvtv.data.source.DispatcharrDvr
import org.imdtv.iptvtv.data.source.DvrAccess
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList

/** Record to: Dispatcharr server — the box asks the server's DVR API and mirrors its list. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ServerRecordingTest {
    private lateinit var db: AppDatabase
    private val server = MockWebServer()
    private val json = Json { ignoreUnknownKeys = true }
    private val key = "k".repeat(54)
    private val now = System.currentTimeMillis()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    /** What GET /api/channels/recordings/ answers. */
    @Volatile private var listBody = "[]"
    /** Status for every non-GET call (201 = accepted). */
    @Volatile private var writeCode = 201
    private val armed = mutableListOf<Long>()
    /** Settings › Recording › Save to. */
    private var saveTo = RecStorage.SERVER

    @Before fun setUp() {
        db = androidx.room.Room.inMemoryDatabaseBuilder(androidx.test.core.app.ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().setQueryExecutor { it.run() }.setTransactionExecutor { it.run() }.build()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                if (request.getHeader("X-API-Key") != key) return MockResponse().setResponseCode(401)
                val path = request.path.orEmpty()
                return when {
                    request.method == "GET" && path == "/api/channels/recordings/" -> MockResponse().setBody(listBody)
                    request.method == "GET" && path == "/api/accounts/users/me/" -> MockResponse().setBody("""{"username":"tv","user_level":1,"custom_properties":{"dvr_access":"manage"}}""")
                    request.method == "GET" && path == "/api/channels/channels/7/" -> MockResponse().setBody("""{"id":7,"epg_data_id":31}""")
                    request.method == "GET" && path == "/api/epg/epgdata/31/" -> MockResponse().setBody("""{"id":31,"tvg_id":"bbc1.uk","epg_source":2}""")
                    writeCode >= 400 -> MockResponse().setResponseCode(writeCode).setBody("""{"non_field_errors":["End time must be in the future."]}""")
                    request.method == "POST" && path == "/api/channels/recordings/" -> MockResponse().setResponseCode(201).setBody("""{"id":55}""")
                    request.method == "DELETE" -> MockResponse().setResponseCode(204)
                    else -> MockResponse().setBody("""{"success":true}""")
                }
            }
        }
        server.start()
    }
    @After fun tearDown() { db.close(); server.shutdown() }

    private val base get() = server.url("/").toString().trimEnd('/')
    private val dvr by lazy { DispatcharrDvr(OkHttpClient(), json) }

    private fun TestScope.repo() = RecordingRepository(
        db, settings = { AppSettings(recordingOn = true, recordTo = saveTo) }, arm = { armed += it.id }, disarm = {},
        limitOf = { null }, storedLimit = { null }, activeProviderId = { 1L },
        startService = {}, stopService = {}, stopPlayer = {}, watching = { false }, scope = this,
        server = servers(),
    )

    private fun servers() = ServerRecordings(db, dvr) { saveTo == RecStorage.SERVER }

    /** A Dispatcharr playlist with channel 7 (its Xtream stream id is Dispatcharr's channel id). */
    private suspend fun channel(toServer: Boolean = true, withKey: Boolean = true): ChannelEntity {
        val p = db.providerDao().insert(ProviderEntity(name = "d", type = ProviderType.DISPATCHARR, url = base, username = "tv", password = "xc",
            userAgent = null, streamFormat = StreamFormat.TS, epgOverrideUrls = emptyList(), lastSync = null,
            dvrKey = if (withKey) key else ""))
        saveTo = if (toServer) RecStorage.SERVER else RecStorage.INTERNAL
        db.categoryDao().upsert(listOf(CategoryEntity(providerId = p, kind = Kind.LIVE, remoteId = "c", name = "c")))
        val cat = db.categoryDao().byRemoteIds(p, Kind.LIVE).single().id
        db.channelDao().upsert(listOf(ChannelEntity(providerId = p, categoryId = cat, remoteId = "7", name = "BBC One", logo = "http://l/1.png",
            number = 1, tvgId = null, streamUrl = "http://s/7.ts")))
        return db.channelDao().byProvider(p).single()
    }

    private fun iso(ms: Long) = DispatcharrDvr.iso(ms)
    private fun rec(id: Long, status: String, start: Long, end: Long, title: String = "News", progStart: Long? = start) =
        """{"id":$id,"channel":7,"start_time":"${iso(start)}","end_time":"${iso(end)}","custom_properties":{"status":"$status",
            "program":{"title":"$title","sub_title":"Part 1","description":"d"${progStart?.let { ",\"start_time\":\"${iso(it)}\"" } ?: ""}}}}"""
    private suspend fun rows() = db.recordingDao().observeAll().first()
    private fun prog(start: Long, stop: Long) = GuideProgramme("News", "d", null, start, stop)

    @Test fun scheduleAsksTheServerAndListsItsRecording() = runTest {
        val r = repo(); val ch = channel()
        val start = now + 3_600_000L; val stop = start + 1_800_000L
        listBody = "[${rec(55, "scheduled", start - 120_000, stop + 300_000, progStart = start)}]"
        r.schedule(ch, "BBC One", prog(start, stop))
        val post = requests.first { it.method == "POST" }
        assertEquals("/api/channels/recordings/", post.path)
        val body = json.parseToJsonElement(post.body.readUtf8()).jsonObject
        assertEquals("7", body["channel"]!!.jsonPrimitive.content)
        // The programme's own times: the server adds its Start early / End late.
        assertEquals(iso(start), body["start_time"]!!.jsonPrimitive.content)
        assertEquals("News", body["custom_properties"]!!.jsonObject["program"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        val row = rows().single()
        assertEquals(55L, row.serverId); assertEquals(RecStatus.SCHEDULED, row.status); assertEquals("News — Part 1", row.title)
        assertEquals(ch.id, row.channelId); assertEquals("BBC One", row.channelName)
        assertTrue("the guide's red dot", (ch.id to start) in r.marks().first())
        assertTrue("never armed on the box", armed.isEmpty())
        assertEquals(R.string.vod_rec_srv_scheduled, (r.prompt.value as Prompt.Notice).res)
        // The box's own queries (alarms, connection limits) never see it.
        assertTrue(db.recordingDao().withStatus(RecStatus.SCHEDULED).isEmpty())
    }

    @Test fun recordNowSendsTheCurrentProgramme() = runTest {
        val r = repo(); val ch = channel()
        r.recordNow(ch, "BBC One", prog(now - 600_000, now + 1_200_000))
        val body = json.parseToJsonElement(requests.first { it.method == "POST" }.body.readUtf8()).jsonObject
        assertEquals(iso(now + 1_200_000), body["end_time"]!!.jsonPrimitive.content)
        assertEquals(R.string.vod_rec_srv_recording, (r.prompt.value as Prompt.Notice).res)
    }

    @Test fun recordNowShowsAsRecordingAtOnceAndASecondPressAddsNone() = runTest {
        val r = repo(); val ch = channel()
        // Just made: the server still lists it as scheduled (its job starts a moment later).
        listBody = "[${rec(55, "scheduled", now - 1_000, now + 1_200_000)}]"
        r.recordNow(ch, "BBC One", prog(now - 600_000, now + 1_200_000))
        assertEquals(RecStatus.RECORDING, rows().single().status)
        r.recordNow(ch, "BBC One", prog(now - 600_000, now + 1_200_000))
        assertEquals("one recording on the server", 1, requests.count { it.method == "POST" })
        assertEquals(1, rows().size)
    }

    @Test fun refusalIsToldAndNothingIsAdded() = runTest {
        writeCode = 403
        val r = repo(); val ch = channel()
        r.schedule(ch, "BBC One", prog(now + 3_600_000, now + 7_200_000))
        assertEquals(R.string.vod_rec_srv_not_allowed, (r.prompt.value as Prompt.Notice).res)
        assertTrue(rows().isEmpty())
    }

    @Test fun refreshFollowsTheServer() = runTest {
        val r = repo(); val ch = channel()
        listBody = "[${rec(1, "completed", now - 7_200_000, now - 3_600_000)},${rec(2, "recording", now - 60_000, now + 60_000)},${rec(3, "interrupted", now - 9_000_000, now - 8_000_000)},${rec(4, "error", now - 9_000_000, now - 8_000_000)}]"
        r.refreshServer()
        val byId = rows().associateBy { it.serverId }
        assertEquals(RecStatus.DONE, byId[1]!!.status); assertEquals(RecStatus.RECORDING, byId[2]!!.status)
        assertEquals(RecStatus.STOPPED, byId[3]!!.status); assertEquals(ServerRecordings.REASON_INTERRUPTED, byId[3]!!.statusReason)
        assertEquals(RecStatus.FAILED, byId[4]!!.status)
        assertTrue(byId[1]!!.location != null); assertNull(byId[2]!!.location)
        // Where it was left survives the next read; a recording gone from the server goes here too.
        db.recordingDao().setPosition(byId[1]!!.id, 42_000)
        listBody = "[${rec(1, "completed", now - 7_200_000, now - 3_600_000)}]"
        r.refreshServer()
        assertEquals(42_000L, rows().single().positionMs)
        assertEquals(ch.id, rows().single().channelId)
    }

    @Test fun serverUnreachableKeepsTheRows() = runTest {
        val r = repo(); channel()
        listBody = "[${rec(1, "completed", now - 7_200_000, now - 3_600_000)}]"
        r.refreshServer()
        server.shutdown()
        r.refreshServer()
        assertEquals(1, rows().size)
        assertEquals(R.string.vod_rec_srv_unreachable, (r.prompt.value as Prompt.Notice).res)
    }

    @Test fun cancelAndDeleteGoToTheServer() = runTest {
        val r = repo(); channel()
        listBody = "[${rec(9, "scheduled", now + 3_600_000, now + 7_200_000)},${rec(10, "completed", now - 7_200_000, now - 3_600_000)}]"
        r.refreshServer()
        val (sched, done) = rows().partition { it.status == RecStatus.SCHEDULED }
        listBody = "[]"
        r.cancel(sched.single().id)
        var deleted = false
        r.delete(done.single().id) { deleted = true }
        assertEquals(listOf("/api/channels/recordings/9/", "/api/channels/recordings/10/"), requests.filter { it.method == "DELETE" }.map { it.path })
        assertFalse("the server deletes its own file", deleted)
        assertTrue(rows().isEmpty())
    }

    @Test fun stopAsksTheServer() = runTest {
        val r = repo(); channel()
        listBody = "[${rec(5, "recording", now - 60_000, now + 600_000)}]"
        r.refreshServer()
        r.stop(rows().single().id)
        // stop() launches; the call itself runs on a real IO thread.
        fun sent() = requests.any { it.method == "POST" && it.path == "/api/channels/recordings/5/stop/" }
        repeat(100) { if (!sent()) { advanceUntilIdle(); Thread.sleep(30) } }
        assertTrue(sent())
    }

    @Test fun seriesRuleUsesTheServersGuideId() = runTest {
        val r = repo(); val ch = channel()
        r.recordSeries(ch, "BBC One", prog(now + 3_600_000, now + 7_200_000), newOnly = true)
        val rule = requests.first { it.path == "/api/channels/series-rules/" }
        val body = json.parseToJsonElement(rule.body.readUtf8()).jsonObject
        assertEquals("bbc1.uk", body["tvg_id"]!!.jsonPrimitive.content); assertEquals("new", body["mode"]!!.jsonPrimitive.content)
        assertEquals("7", body["channel_id"]!!.jsonPrimitive.content); assertEquals("2", body["epg_source_id"]!!.jsonPrimitive.content)
        assertTrue(requests.any { it.path == "/api/channels/series-rules/evaluate/" })
        assertTrue("no rule kept on the box", db.seriesRuleDao().all().isEmpty())
    }

    @Test fun recordToBoxRecordsHere() = runTest {
        val r = repo(); val ch = channel(toServer = false)
        r.schedule(ch, "BBC One", prog(now + 3_600_000, now + 7_200_000))
        assertTrue(requests.none { it.method == "POST" })
        assertNull(rows().single().serverId); assertEquals(1, armed.size)
    }

    @Test fun otherPlaylistsRecordOnTheBoxInternalStorage() = runTest {
        val r = repo(); channel()
        val m3u = db.providerDao().insert(ProviderEntity(name = "m", type = ProviderType.M3U, url = "http://x/l.m3u", username = null, password = null,
            userAgent = null, streamFormat = StreamFormat.TS, epgOverrideUrls = emptyList(), lastSync = null))
        db.channelDao().upsert(listOf(ChannelEntity(providerId = m3u, categoryId = null, remoteId = "a", name = "Other", logo = null,
            number = 2, tvgId = null, streamUrl = "http://s/a.ts")))
        r.schedule(db.channelDao().byProvider(m3u).single(), "Other", prog(now + 3_600_000, now + 7_200_000))
        assertTrue(requests.none { it.method == "POST" }); assertEquals(1, armed.size)
    }

    @Test fun recordToServerWithoutKeyRecordsHere() = runTest {
        val r = repo(); val ch = channel(toServer = true, withKey = false)
        r.schedule(ch, "BBC One", prog(now + 3_600_000, now + 7_200_000))
        assertTrue(requests.isEmpty()); assertEquals(1, armed.size)
    }

    @Test fun playbackSendsTheKeyInAHeader() = runTest {
        repo(); channel()
        listBody = "[${rec(10, "completed", now - 7_200_000, now - 3_600_000)}]"
        val s = servers(); s.refresh()
        val (url, headers) = s.playback(rows().single())!!
        assertEquals("$base/api/channels/recordings/10/file/", url)
        assertEquals(key, headers["X-API-Key"])
        assertFalse("the key is never in the address", url.contains(key))
        assertTrue(isRecordingLocation(url))
    }

    @Test fun accessLevels() = runTest {
        channel()
        assertEquals(DvrAccess.MANAGE, dvr.access(base, key))
        fun me(s: String) = DispatcharrDvr.accessOf(json.parseToJsonElement(s).jsonObject)
        assertEquals(DvrAccess.MANAGE, me("""{"user_level":10}"""))
        assertEquals(DvrAccess.VIEW, me("""{"user_level":1,"custom_properties":{}}"""))
        assertEquals(DvrAccess.NONE, me("""{"user_level":1,"custom_properties":{"dvr_access":"none"}}"""))
        assertEquals(DvrAccess.NONE, me("""{"user_level":0,"custom_properties":{"dvr_access":"manage"}}"""))
    }

    @Test fun keyIsStoredEncryptedAndSyncsInTheLogin() = runTest {
        val ch = channel()
        val p = db.providerDao().get(ch.providerId)!!
        assertEquals(key, p.dvrKey)
        assertTrue(servers().target(p.id) != null)
        saveTo = RecStorage.USB
        assertNull("Save to elsewhere: the box records", servers().target(p.id))
        // An older master's snapshot has no key: it still reads.
        val old = org.imdtv.iptvtv.data.sync.SLogin("u", "p")
        assertNull(old.dvrKey)
    }

    // --- Live pause on the server (Save live pause to: Dispatcharr) ---

    private fun pauseRec(id: Long, device: String, status: String = "recording") =
        """{"id":$id,"channel":7,"start_time":"${iso(now - 60_000)}","end_time":"${iso(now + 3_600_000)}","custom_properties":{"status":"$status","imdtv_live_pause":"$device"}}"""
    private val target get() = org.imdtv.iptvtv.player.ServerPauseTarget(base, key, 7)

    @Test fun pauseRecordsFromNowMarkedAndHiddenFromRecordings() = runTest {
        channel()
        val srv = ServerRecordings(db, dvr, device = "box1") { true }
        val r = srv.beginPause(target, 30)
        assertEquals(55L, r.id); assertTrue(r.owned)
        val body = json.parseToJsonElement(requests.single { it.method == "POST" }.body.readUtf8()).jsonObject
        assertEquals("7", body["channel"]!!.jsonPrimitive.content)
        // No programme (so no Start early / End late), this box's mark, a start already passed (the server starts it at once).
        val cp = body["custom_properties"]!!.jsonObject
        assertNull(cp["program"]); assertEquals("box1", cp["imdtv_live_pause"]!!.jsonPrimitive.content)
        assertTrue(DispatcharrDvr.parseTime(body["start_time"]!!.jsonPrimitive.content)!! < System.currentTimeMillis())
        listBody = "[${pauseRec(55, "box1")},${rec(56, "completed", now - 7_200_000, now - 3_600_000)}]"
        srv.refresh()
        assertEquals("only the real recording is listed", listOf(56L), rows().map { it.serverId })
        srv.endPause(target, r)
        assertEquals("/api/channels/recordings/55/", requests.single { it.method == "DELETE" }.path)
    }

    @Test fun pauseUsesTheRecordingAlreadyRunningOnTheChannelAndKeepsIt() = runTest {
        channel()
        listBody = "[${rec(60, "recording", now - 600_000, now + 1_800_000)}]"
        val srv = ServerRecordings(db, dvr, device = "box1") { true }
        val r = srv.beginPause(target, 30)
        assertEquals(60L, r.id); assertFalse(r.owned)
        assertTrue("nothing new recorded", requests.none { it.method == "POST" })
        srv.endPause(target, r)
        assertTrue("the user's recording stays", requests.none { it.method == "DELETE" })
    }

    @Test fun appStartClearsOnlyThisBoxsLeftOverPauses() = runTest {
        channel()
        listBody = "[${pauseRec(70, "box1", "completed")},${pauseRec(71, "box2")},${rec(72, "completed", now - 7_200_000, now - 3_600_000)}]"
        ServerRecordings(db, dvr, device = "box1") { true }.cleanPauses()
        assertEquals(listOf("/api/channels/recordings/70/"), requests.filter { it.method == "DELETE" }.map { it.path })
    }
}
