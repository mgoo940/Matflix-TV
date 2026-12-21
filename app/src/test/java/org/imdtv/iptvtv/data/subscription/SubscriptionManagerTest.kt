package org.imdtv.iptvtv.data.subscription

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.StreamFormat
import org.imdtv.iptvtv.data.source.XtreamSource
import org.imdtv.iptvtv.data.source.parseXtreamAccountSnapshot
import org.imdtv.iptvtv.data.source.xtreamJson
import org.imdtv.iptvtv.ui.Screen
import org.imdtv.iptvtv.ui.subscription.isSubscriptionPromptAllowedScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
class SubscriptionManagerTest {

    @get:Rule val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var http: OkHttpClient
    private val json = xtreamJson()
    private val utc = ZoneOffset.UTC

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        http = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun epochMs(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, utc).toInstant().toEpochMilli()

    private fun userInfoJson(
        username: String = "alice",
        status: String? = "Active",
        auth: Int? = 1,
        expDateRaw: String? = "1800000000",
        maxConn: String? = "2",
        activeCons: String? = "1",
        includeExpDate: Boolean = true,
    ): String {
        val parts = mutableListOf<String>()
        parts += "\"username\":\"$username\""
        status?.let { parts += "\"status\":\"$it\"" }
        auth?.let { parts += "\"auth\":$it" }
        if (includeExpDate) {
            parts += if (expDateRaw == null) "\"exp_date\":null" else "\"exp_date\":\"$expDateRaw\""
        }
        maxConn?.let { parts += "\"max_connections\":\"$it\"" }
        activeCons?.let { parts += "\"active_cons\":\"$it\"" }
        return "{\"user_info\":{${parts.joinToString(",")}}}"
    }

    private fun provider(id: Long = 1L, name: String = "Matflix TV", url: String = server.url("/").toString().trimEnd('/'), username: String = "alice"): ProviderEntity =
        ProviderEntity(
            id = id,
            name = name,
            type = ProviderType.XTREAM,
            url = url,
            username = username,
            password = "super-secret-password",
            userAgent = null,
            streamFormat = StreamFormat.TS,
            epgOverrideUrls = emptyList(),
            lastSync = null,
        )

    private fun newRepo(
        storeFile: File = File(tempFolder.newFolder(), "sub.preferences_pb"),
        clock: AtomicLong,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ): Pair<SubscriptionRepository, CoroutineScope> {
        val ds = PreferenceDataStoreFactory.create(scope = scope) { storeFile }
        val repo = SubscriptionRepository(
            prefs = ds,
            json = json,
            sourceFor = { p -> XtreamSource(p.url, p.username.orEmpty(), p.password.orEmpty(), p.streamFormat, http, json, p.userAgent) },
            scope = scope,
            now = { clock.get() },
            zone = { utc },
        )
        return repo to scope
    }

    // 1. Active subscription (> 14 days remaining) -> Green, no notification
    @Test
    fun activeSubscriptionOver14DaysIsGreenWithNoNotification() = runBlocking {
        val nowMs = epochMs(2026, 3, 1)
        val expiryMs = epochMs(2026, 3, 30) // 29 days
        val clock = AtomicLong(nowMs)
        val (repo, scope) = newRepo(clock = clock)
        try {
            val snap = parseXtreamAccountSnapshot(userInfoJson(expDateRaw = (expiryMs / 1000).toString()), json)
            val renewal = repo.recordServerAccount(1L, "Matflix TV", "alice", snap)
            assertNull(renewal)

            val cached = repo.accounts.first()[1L]!!
            val eval = SubscriptionCalculator.evaluate(cached, nowMs, utc)
            assertEquals(SubscriptionHealth.ACTIVE, eval.health)
            assertEquals(SubscriptionBadgeColor.GREEN, eval.badgeColor)
            assertEquals(29, eval.daysRemaining)
            assertNull(eval.hoursRemaining)
            assertNull(eval.reminderTier)
            assertNull(repo.nextPrompt(listOf(provider(1L))))
        } finally {
            scope.cancel()
        }
    }

    // 2. Upcoming expiry at every threshold (14d, 8d, 7d, 4d, 3d, 2d, 1d daily, <24h hours)
    @Test
    fun upcomingExpiryTriggersExpectedScheduleAndDoesNotRepeat() = runBlocking {
        val expiryMs = epochMs(2026, 3, 20, 12, 0)
        val clock = AtomicLong(epochMs(2026, 3, 6, 12, 0)) // 14 days before
        val (repo, scope) = newRepo(clock = clock)
        val p = provider(1L)
        try {
            val snap = parseXtreamAccountSnapshot(userInfoJson(expDateRaw = (expiryMs / 1000).toString()), json)
            repo.recordServerAccount(1L, p.name, p.username, snap)

            // 14 days: 1 reminder for 8-14d window
            val p14 = repo.nextPrompt(listOf(p)) as SubscriptionPrompt.ExpiringSoon
            assertEquals(14, p14.daysRemaining)
            assertNull(p14.hoursRemaining)
            repo.acknowledgePrompt(p14)
            assertNull(repo.nextPrompt(listOf(p)))

            // 8 days: still same 8-14d window -> NO second reminder
            clock.set(epochMs(2026, 3, 12, 12, 0))
            assertNull(repo.nextPrompt(listOf(p)))

            // 7 days: 4-7d window -> 1 additional reminder
            clock.set(epochMs(2026, 3, 13, 12, 0))
            val p7 = repo.nextPrompt(listOf(p)) as SubscriptionPrompt.ExpiringSoon
            assertEquals(7, p7.daysRemaining)
            repo.acknowledgePrompt(p7)
            assertNull(repo.nextPrompt(listOf(p)))

            // 4 days: still 4-7d window -> NO second reminder
            clock.set(epochMs(2026, 3, 16, 12, 0))
            assertNull(repo.nextPrompt(listOf(p)))

            // 3 days, 2 days, 1 day: 1 reminder per day
            clock.set(epochMs(2026, 3, 17, 12, 0))
            val p3 = repo.nextPrompt(listOf(p)) as SubscriptionPrompt.ExpiringSoon
            assertEquals(3, p3.daysRemaining)
            repo.acknowledgePrompt(p3)
            assertNull(repo.nextPrompt(listOf(p)))

            clock.set(epochMs(2026, 3, 18, 12, 0))
            val p2 = repo.nextPrompt(listOf(p)) as SubscriptionPrompt.ExpiringSoon
            assertEquals(2, p2.daysRemaining)
            repo.acknowledgePrompt(p2)
            assertNull(repo.nextPrompt(listOf(p)))

            clock.set(epochMs(2026, 3, 19, 12, 0))
            val p1 = repo.nextPrompt(listOf(p)) as SubscriptionPrompt.ExpiringSoon
            assertEquals(1, p1.daysRemaining)
            repo.acknowledgePrompt(p1)
            assertNull(repo.nextPrompt(listOf(p)))

            // < 24 hours: 1 final reminder in hours
            clock.set(epochMs(2026, 3, 20, 6, 0)) // 6 hours remaining
            val pHours = repo.nextPrompt(listOf(p)) as SubscriptionPrompt.ExpiringSoon
            assertEquals(6, pHours.hoursRemaining)
            assertNull(pHours.daysRemaining)
            repo.acknowledgePrompt(pHours)
            assertNull(repo.nextPrompt(listOf(p)))
        } finally {
            scope.cancel()
        }
    }

    // 3. Multiple thresholds passed while app was closed -> only shows most relevant current reminder
    @Test
    fun skippedThresholdsOnlyShowMostRelevantCurrentReminder() = runBlocking {
        val expiryMs = epochMs(2026, 3, 20, 12, 0)
        val clock = AtomicLong(epochMs(2026, 3, 1, 12, 0)) // 19 days before
        val (repo, scope) = newRepo(clock = clock)
        val p = provider(1L)
        try {
            val snap = parseXtreamAccountSnapshot(userInfoJson(expDateRaw = (expiryMs / 1000).toString()), json)
            repo.recordServerAccount(1L, p.name, p.username, snap)

            // User doesn't open app until 5 hours before expiry
            clock.set(epochMs(2026, 3, 20, 7, 0))
            val prompt = repo.nextPrompt(listOf(p)) as SubscriptionPrompt.ExpiringSoon
            assertEquals(5, prompt.hoursRemaining)
            repo.acknowledgePrompt(prompt)
            // After acknowledging, earlier missed 8-14d / 4-7d / 1-3d buckets are NOT replayed
            assertNull(repo.nextPrompt(listOf(p)))
        } finally {
            scope.cancel()
        }
    }

    // 4. Confirmed expired vs cached expiry passed locally without server confirmation
    @Test
    fun cachedExpiryPassedWithoutServerConfirmationIsUnverifiedNotExpired() = runBlocking {
        val expiryMs = epochMs(2026, 3, 10, 12, 0)
        val clock = AtomicLong(epochMs(2026, 3, 1, 12, 0))
        val (repo, scope) = newRepo(clock = clock)
        val p = provider(1L)
        try {
            // Cached when active
            val activeSnap = parseXtreamAccountSnapshot(userInfoJson(status = "Active", auth = 1, expDateRaw = (expiryMs / 1000).toString()), json)
            repo.recordServerAccount(1L, p.name, p.username, activeSnap)

            // Clock advances past cached expiry without contacting server
            clock.set(epochMs(2026, 3, 12, 12, 0))
            val cached = repo.accounts.first()[1L]!!
            val unverifiedEval = SubscriptionCalculator.evaluate(cached, clock.get(), utc)
            assertEquals(SubscriptionHealth.EXPIRED_UNVERIFIED, unverifiedEval.health)
            assertEquals(SubscriptionBadgeColor.GREY, unverifiedEval.badgeColor)
            // Must NOT show Subscription Expired dialogue without server confirmation!
            assertNull(repo.nextPrompt(listOf(p)))

            // Now server explicitly confirms expired
            val expiredSnap = parseXtreamAccountSnapshot(userInfoJson(status = "Expired", auth = 0, expDateRaw = (expiryMs / 1000).toString()), json)
            repo.recordServerAccount(1L, p.name, p.username, expiredSnap)
            val confirmedCached = repo.accounts.first()[1L]!!
            val confirmedEval = SubscriptionCalculator.evaluate(confirmedCached, clock.get(), utc)
            assertEquals(SubscriptionHealth.EXPIRED, confirmedEval.health)
            assertEquals(SubscriptionBadgeColor.RED, confirmedEval.badgeColor)
            val prompt = repo.nextPrompt(listOf(p))
            assertTrue(prompt is SubscriptionPrompt.Expired)
        } finally {
            scope.cancel()
        }
    }

    // 5. Suspended/disabled accounts, unlimited no-expiry accounts, and malformed timestamps
    @Test
    fun inactiveUnlimitedAndMalformedAccountsAreHandledSafely() = runBlocking {
        val nowMs = epochMs(2026, 3, 1)
        val clock = AtomicLong(nowMs)
        val (repo, scope) = newRepo(clock = clock)
        try {
            // Disabled
            val disabledSnap = parseXtreamAccountSnapshot(userInfoJson(status = "Disabled", auth = 0), json)
            repo.recordServerAccount(1L, "P1", "u1", disabledSnap)
            val evalDisabled = SubscriptionCalculator.evaluate(repo.accounts.first()[1L]!!, nowMs, utc)
            assertEquals(SubscriptionHealth.INACTIVE, evalDisabled.health)
            assertEquals(SubscriptionBadgeColor.RED, evalDisabled.badgeColor)

            // Unlimited (exp_date = null)
            val noExpirySnap = parseXtreamAccountSnapshot(userInfoJson(status = "Active", auth = 1, expDateRaw = null), json)
            repo.recordServerAccount(2L, "P2", "u2", noExpirySnap)
            val cachedNoExp = repo.accounts.first()[2L]!!
            assertEquals(ExpiryKind.NO_EXPIRY, cachedNoExp.expiryKind)
            val evalNoExp = SubscriptionCalculator.evaluate(cachedNoExp, nowMs, utc)
            assertEquals(SubscriptionHealth.ACTIVE_NO_EXPIRY, evalNoExp.health)
            assertEquals(SubscriptionBadgeColor.GREEN, evalNoExp.badgeColor)
            assertNull(repo.nextPrompt(listOf(provider(2L))))

            // Malformed timestamp
            val badSnap = parseXtreamAccountSnapshot(userInfoJson(status = "Active", auth = 1, expDateRaw = "not-a-timestamp"), json)
            repo.recordServerAccount(3L, "P3", "u3", badSnap)
            val cachedBad = repo.accounts.first()[3L]!!
            assertEquals(ExpiryKind.UNKNOWN, cachedBad.expiryKind)
            val evalBad = SubscriptionCalculator.evaluate(cachedBad, nowMs, utc)
            assertEquals(SubscriptionHealth.UNKNOWN, evalBad.health)
            assertEquals(SubscriptionBadgeColor.GREY, evalBad.badgeColor)
            assertNull(repo.nextPrompt(listOf(provider(3L))))

            // Missing exp_date field completely
            val missingSnap = parseXtreamAccountSnapshot(userInfoJson(status = "Active", auth = 1, includeExpDate = false), json)
            repo.recordServerAccount(4L, "P4", "u4", missingSnap)
            assertEquals(ExpiryKind.UNKNOWN, repo.accounts.first()[4L]!!.expiryKind)
        } finally {
            scope.cancel()
        }
    }

    // 6. Calendar-aware renewal duration formatting (+1, +3, +6, +12, +18 months, leap years, month-end, non-standard, expired reactivation)
    @Test
    fun renewalDurationHandlesStandardMonthsLeapYearsMonthEndsNonStandardAndExpiredReactivations() {
        // Standard months
        assertEquals("+1 month", SubscriptionCalculator.formatExtensionDuration(epochMs(2026, 3, 15), epochMs(2026, 4, 15), epochMs(2026, 3, 10), false, utc))
        assertEquals("+3 months", SubscriptionCalculator.formatExtensionDuration(epochMs(2026, 3, 15), epochMs(2026, 6, 15), epochMs(2026, 3, 10), false, utc))
        assertEquals("+6 months", SubscriptionCalculator.formatExtensionDuration(epochMs(2026, 3, 15), epochMs(2026, 9, 15), epochMs(2026, 3, 10), false, utc))
        assertEquals("+12 months", SubscriptionCalculator.formatExtensionDuration(epochMs(2026, 3, 15), epochMs(2027, 3, 15), epochMs(2026, 3, 10), false, utc))
        assertEquals("+18 months", SubscriptionCalculator.formatExtensionDuration(epochMs(2026, 3, 15), epochMs(2027, 9, 15), epochMs(2026, 3, 10), false, utc))

        // Month-end & leap-year clamping
        assertEquals("+1 month", SubscriptionCalculator.formatExtensionDuration(epochMs(2025, 1, 31), epochMs(2025, 2, 28), epochMs(2025, 1, 20), false, utc))
        assertEquals("+1 month", SubscriptionCalculator.formatExtensionDuration(epochMs(2024, 1, 31), epochMs(2024, 2, 29), epochMs(2024, 1, 20), false, utc))
        assertEquals("+12 months", SubscriptionCalculator.formatExtensionDuration(epochMs(2024, 2, 29), epochMs(2025, 2, 28), epochMs(2024, 2, 20), false, utc))

        // Non-standard durations
        assertEquals("+14 days", SubscriptionCalculator.formatExtensionDuration(epochMs(2026, 3, 1), epochMs(2026, 3, 15), epochMs(2026, 2, 28), false, utc))
        assertEquals("+1 month, 14 days", SubscriptionCalculator.formatExtensionDuration(epochMs(2026, 3, 1), epochMs(2026, 4, 15), epochMs(2026, 2, 28), false, utc))

        // Previously expired account reactivated: must measure from detectedAt (not old expired date) so inactive gap isn't counted
        assertEquals(
            "+1 month",
            SubscriptionCalculator.formatExtensionDuration(
                previousExpiryEpochMs = epochMs(2026, 1, 1),
                newExpiryEpochMs = epochMs(2026, 4, 10),
                detectedAtMs = epochMs(2026, 3, 10),
                wasExpired = true,
                zone = utc,
            ),
        )

        // Previously expired where remaining time doesn't match a clean standard period (e.g. renewed weeks before opening app):
        // omit duration rather than claiming an inaccurate length
        assertNull(
            SubscriptionCalculator.formatExtensionDuration(
                previousExpiryEpochMs = epochMs(2026, 1, 1),
                newExpiryEpochMs = epochMs(2026, 3, 27),
                detectedAtMs = epochMs(2026, 3, 10),
                wasExpired = true,
                zone = utc,
            ),
        )
    }

    // 7. Renewal detection: ignores first retrieval, unchanged, shortened; deduplicates; handles reactivation; replaces obsolete expiry warnings
    @Test
    fun renewalDetectionDeduplicatesAndReplacesObsoleteWarnings() = runBlocking {
        val clock = AtomicLong(epochMs(2026, 3, 15))
        val (repo, scope) = newRepo(clock = clock)
        val p = provider(1L)
        try {
            // Initial retrieval: NEVER triggers renewal
            val initialExp = epochMs(2026, 3, 20)
            assertNull(repo.recordServerAccount(1L, p.name, p.username, parseXtreamAccountSnapshot(userInfoJson(expDateRaw = (initialExp / 1000).toString()), json)))

            // Unchanged expiry: NO renewal
            assertNull(repo.recordServerAccount(1L, p.name, p.username, parseXtreamAccountSnapshot(userInfoJson(expDateRaw = (initialExp / 1000).toString()), json)))

            // Shortened expiry: NO renewal
            val shorterExp = epochMs(2026, 3, 18)
            assertNull(repo.recordServerAccount(1L, p.name, p.username, parseXtreamAccountSnapshot(userInfoJson(expDateRaw = (shorterExp / 1000).toString()), json)))

            // Expiring soon reminder is now eligible (3 days left)
            assertTrue(repo.nextPrompt(listOf(p)) is SubscriptionPrompt.ExpiringSoon)

            // Extended by 6 months -> renewal replaces expiring warning
            val renewedExp = epochMs(2026, 9, 18)
            val renewal = repo.recordServerAccount(1L, p.name, p.username, parseXtreamAccountSnapshot(userInfoJson(expDateRaw = (renewedExp / 1000).toString()), json))
            assertNotNull(renewal)
            assertEquals(RenewalKind.EXTENDED, renewal!!.kind)
            assertEquals("+6 months", renewal.extensionLabel)

            val prompt = repo.nextPrompt(listOf(p)) as SubscriptionPrompt.Renewed
            assertEquals("+6 months", prompt.notification.extensionLabel)
            repo.acknowledgePrompt(prompt)

            // Repeated sync with same renewed expiry: NO duplicate renewal notification
            val dup = repo.recordServerAccount(1L, p.name, p.username, parseXtreamAccountSnapshot(userInfoJson(expDateRaw = (renewedExp / 1000).toString()), json))
            assertNull(dup)
            assertNull(repo.nextPrompt(listOf(p)))

            // Reactivation without changed expiry date
            repo.recordServerAccount(1L, p.name, p.username, parseXtreamAccountSnapshot(userInfoJson(status = "Disabled", auth = 0, expDateRaw = (renewedExp / 1000).toString()), json))
            val reactivated = repo.recordServerAccount(1L, p.name, p.username, parseXtreamAccountSnapshot(userInfoJson(status = "Active", auth = 1, expDateRaw = (renewedExp / 1000).toString()), json))
            assertNotNull(reactivated)
            assertEquals(RenewalKind.REACTIVATED, reactivated!!.kind)
            assertNull(reactivated.extensionLabel)
        } finally {
            scope.cancel()
        }
    }

    // 8. Manual Force Subscription Recheck: lightweight player_api.php only, deduplicates simultaneous calls, uses saved alt server URL, retains cache on error
    @Test
    fun manualRecheckCallsOnlyPlayerApiDeduplicatesAndRetainsCacheOnFailure() = runBlocking {
        val nowMs = epochMs(2026, 3, 10)
        val initialExp = epochMs(2026, 3, 12)
        val renewedExp = epochMs(2026, 6, 12)
        val clock = AtomicLong(nowMs)
        val (repo, scope) = newRepo(clock = clock)
        val altServerUrl = server.url("/custom-alt").toString().trimEnd('/')
        val p = provider(1L, "Matflix Alt", url = altServerUrl, username = "bob")
        try {
            // Seed cache
            repo.recordServerAccount(1L, p.name, p.username, parseXtreamAccountSnapshot(userInfoJson(username = "bob", expDateRaw = (initialExp / 1000).toString()), json))

            // Enqueue ONE slightly delayed response for 3 concurrent recheck calls (verifying deduplication)
            server.enqueue(
                MockResponse()
                    .setBodyDelay(150, TimeUnit.MILLISECONDS)
                    .setBody(userInfoJson(username = "bob", status = "Active", auth = 1, expDateRaw = (renewedExp / 1000).toString(), maxConn = "4", activeCons = "2")),
            )

            val results = listOf(
                async { repo.recheck(p) },
                async { repo.recheck(p) },
                async { repo.recheck(p) },
            ).awaitAll()

            // Exactly ONE HTTP request made, to saved alternative server path + player_api.php with NO action param
            assertEquals(1, server.requestCount)
            val req = server.takeRequest()
            assertEquals("/custom-alt/player_api.php", req.requestUrl?.encodedPath)
            assertNull(req.requestUrl?.queryParameter("action"))

            results.forEach { res ->
                assertTrue(res is RecheckResult.Success)
                val s = res as RecheckResult.Success
                assertEquals(renewedExp, s.cached.expiryEpochMs)
                assertEquals("+3 months", s.renewal?.extensionLabel)
                assertEquals(4, s.cached.maxConnections)
                assertEquals(2, s.cached.activeConnections)
            }

            // Now simulate server outage (HTTP 503): must fail gracefully and RETAIN cached subscription info!
            server.enqueue(MockResponse().setResponseCode(503).setBody("Service Unavailable"))
            val failure = repo.recheck(p)
            assertTrue(failure is RecheckResult.Failure)
            assertEquals(RecheckFailureKind.CONNECTION, (failure as RecheckResult.Failure).kind)
            val retained = repo.accounts.first()[1L]!!
            assertEquals(renewedExp, retained.expiryEpochMs)
            assertEquals(4, retained.maxConnections)
        } finally {
            scope.cancel()
        }
    }

    // 9. Normal XtreamSource playlist sync updates subscription cache automatically; startup evaluation makes ZERO HTTP requests
    @Test
    fun normalPlaylistSyncUpdatesCacheAndStartupUsesCacheWithZeroNetworkRequests() = runBlocking {
        val nowMs = epochMs(2026, 3, 10)
        val expiryMs = epochMs(2026, 3, 15) // 5 days remaining -> 4-7d reminder
        val clock = AtomicLong(nowMs)
        val storeFile = File(tempFolder.newFolder(), "restart.preferences_pb")
        val (repo1, scope1) = newRepo(storeFile = storeFile, clock = clock)
        val p = provider(1L)
        try {
            // Simulate normal sync calling liveCategories() on XtreamSource hooked to repo1
            server.enqueue(MockResponse().setBody(userInfoJson(expDateRaw = (expiryMs / 1000).toString())))
            server.enqueue(MockResponse().setBody("[{\"category_id\":\"1\",\"category_name\":\"News\"}]"))

            val source = XtreamSource(
                p.url, p.username.orEmpty(), p.password.orEmpty(), p.streamFormat, http, json, p.userAgent,
                onAccountInfo = { snap -> repo1.recordServerAccount(p.id, p.name, p.username, snap) },
            )
            val cats = source.liveCategories()
            assertEquals(1, cats.size)
            val requestsAfterSync = server.requestCount
            assertEquals(2, requestsAfterSync) // 1 auth + 1 liveCategories

            // Simulate app restart with a fresh repository on the same persisted DataStore file
            scope1.coroutineContext[Job]?.cancelAndJoin()
            val (repo2, scope2) = newRepo(storeFile = storeFile, clock = clock)
            try {
                // Startup evaluation makes ZERO HTTP requests!
                val prompt = repo2.nextPrompt(listOf(p)) as SubscriptionPrompt.ExpiringSoon
                assertEquals(5, prompt.daysRemaining)
                assertEquals(requestsAfterSync, server.requestCount)

                // Acknowledge and verify reminder history persists across another restart
                repo2.acknowledgePrompt(prompt)
            } finally {
                scope2.coroutineContext[Job]?.cancelAndJoin()
            }

            val (repo3, scope3) = newRepo(storeFile = storeFile, clock = clock)
            try {
                assertNull(repo3.nextPrompt(listOf(p)))
                assertEquals(requestsAfterSync, server.requestCount)
            } finally {
                scope3.coroutineContext[Job]?.cancelAndJoin()
            }
        } finally {
            scope1.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    // 10. Pending renewal persists across app restart & multiple playlists track independently
    @Test
    fun pendingRenewalPersistsAcrossRestartAndMultiplePlaylistsAreIndependent() = runBlocking {
        val nowMs = epochMs(2026, 3, 10)
        val clock = AtomicLong(nowMs)
        val storeFile = File(tempFolder.newFolder(), "multi.preferences_pb")
        val p1 = provider(1L, "Matflix Primary", username = "user1")
        val p2 = provider(2L, "Matflix Spare", username = "user2")

        val (repo1, scope1) = newRepo(storeFile = storeFile, clock = clock)
        try {
            // Playlist 1: expiring in 2 days
            repo1.recordServerAccount(1L, p1.name, p1.username, parseXtreamAccountSnapshot(userInfoJson(username = "user1", expDateRaw = (epochMs(2026, 3, 12) / 1000).toString()), json))
            // Playlist 2: initially expiring in 5 days, then renewed by +12 months
            repo1.recordServerAccount(2L, p2.name, p2.username, parseXtreamAccountSnapshot(userInfoJson(username = "user2", expDateRaw = (epochMs(2026, 3, 15) / 1000).toString()), json))
            repo1.recordServerAccount(2L, p2.name, p2.username, parseXtreamAccountSnapshot(userInfoJson(username = "user2", expDateRaw = (epochMs(2027, 3, 15) / 1000).toString()), json))
        } finally {
            scope1.coroutineContext[Job]?.cancelAndJoin()
        }

        // Restart: pending renewal for Playlist 2 must still be delivered FIRST, then Playlist 1's expiring warning
        val (repo2, scope2) = newRepo(storeFile = storeFile, clock = clock)
        try {
            val firstPrompt = repo2.nextPrompt(listOf(p1, p2)) as SubscriptionPrompt.Renewed
            assertEquals(2L, firstPrompt.providerId)
            assertEquals("+12 months", firstPrompt.notification.extensionLabel)
            repo2.acknowledgePrompt(firstPrompt)

            val secondPrompt = repo2.nextPrompt(listOf(p1, p2)) as SubscriptionPrompt.ExpiringSoon
            assertEquals(1L, secondPrompt.providerId)
            assertEquals(2, secondPrompt.daysRemaining)
            repo2.acknowledgePrompt(secondPrompt)

            assertNull(repo2.nextPrompt(listOf(p1, p2)))
        } finally {
            scope2.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    // 11. Fullscreen playback deferral guard
    @Test
    fun fullscreenPlaybackScreensNeverAllowSubscriptionPrompts() {
        assertFalse(isSubscriptionPromptAllowedScreen(Screen.Player("BBC One", live = true)))
        assertFalse(isSubscriptionPromptAllowedScreen(Screen.Player("Inception", live = false)))
        assertFalse(isSubscriptionPromptAllowedScreen(Screen.MultiWatch))
        assertFalse(isSubscriptionPromptAllowedScreen(Screen.Loading))
        assertFalse(isSubscriptionPromptAllowedScreen(Screen.Setup()))
        assertFalse(isSubscriptionPromptAllowedScreen(Screen.Settings()))

        assertTrue(isSubscriptionPromptAllowedScreen(Screen.Home))
        assertTrue(isSubscriptionPromptAllowedScreen(Screen.Live))
        assertTrue(isSubscriptionPromptAllowedScreen(Screen.Vod))
        assertTrue(isSubscriptionPromptAllowedScreen(Screen.Search))
        assertTrue(isSubscriptionPromptAllowedScreen(Screen.Recordings))
        assertTrue(isSubscriptionPromptAllowedScreen(Screen.Sports))
    }
}
