package org.imdtv.iptvtv.data.addons

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.imdtv.iptvtv.data.db.ProviderDao
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.settings.PosterSource
import org.imdtv.iptvtv.data.settings.SettingsRepository
import org.imdtv.iptvtv.data.source.StremioAuth
import org.imdtv.iptvtv.data.source.xtreamJson
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BetterPostersTest {
    @get:Rule val tmp = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val json = xtreamJson()
    private val http = OkHttpClient.Builder().build()
    private val server = MockWebServer()

    @After
    fun tearDown() {
        scope.cancel()
        runCatching { server.shutdown() }
    }

    // --- TitleMatcher tests ---

    @Test
    fun titleMatcherCleansIptvTagsAndSharesKeyAcrossQualityVariants() {
        val v1 = TitleMatcher.parse("UK | The Matrix (1999) 4K HDR DV", null)
        val v2 = TitleMatcher.parse("EN - The Matrix 1999 FHD 1080p", null)
        val v3 = TitleMatcher.parse("[UHD] The Matrix [1999] Remastered Atmos", null)

        assertEquals("The Matrix", v1.cleanTitle)
        assertEquals(1999, v1.year)
        assertEquals(TitleMatcher.matchKey(Kind.MOVIE, v1), TitleMatcher.matchKey(Kind.MOVIE, v2))
        assertEquals(TitleMatcher.matchKey(Kind.MOVIE, v1), TitleMatcher.matchKey(Kind.MOVIE, v3))

        // Numeric movie titles must stay intact.
        val y1917 = TitleMatcher.parse("UK | 1917 (2019) 4K", null)
        assertEquals("1917", y1917.cleanTitle)
        assertEquals(2019, y1917.year)

        val y2012 = TitleMatcher.parse("2012", 2009)
        assertEquals("2012", y2012.cleanTitle)
        assertEquals(2009, y2012.year)

        // Direct IMDb IDs extracted from remoteId (including series episode suffix).
        val direct = TitleMatcher.parse("Breaking Bad 4K", 2008, remoteId = "tt0903747:1:2")
        assertEquals("tt0903747", direct.directImdbId)
    }

    @Test
    fun titleMatcherDisambiguatesRemakesAndRejectsAmbiguousMatches() {
        val duneCandidates = listOf(
            MetaCandidate("tt0087182", "movie", "Dune", 1984),
            MetaCandidate("tt1160419", "movie", "Dune", 2021),
        )
        // Exact year picks the right remake.
        assertEquals("tt0087182", TitleMatcher.pickBestMatch(TitleMatcher.parse("Dune (1984) 4K", null), Kind.MOVIE, duneCandidates))
        assertEquals("tt1160419", TitleMatcher.pickBestMatch(TitleMatcher.parse("Dune (2021) UHD HDR", null), Kind.MOVIE, duneCandidates))
        // Missing year with multiple remakes -> reject to avoid wrong poster.
        assertNull(TitleMatcher.pickBestMatch(TitleMatcher.parse("Dune 4K", null), Kind.MOVIE, duneCandidates))
        // Year mismatch >= 2 years -> reject.
        assertNull(TitleMatcher.pickBestMatch(TitleMatcher.parse("Dune (1995)", null), Kind.MOVIE, duneCandidates))
        // Type mismatch (series vs movie) -> reject.
        assertNull(TitleMatcher.pickBestMatch(TitleMatcher.parse("Dune (2021)", null), Kind.SERIES, duneCandidates))
    }

    @Test
    fun titleMatcherValidatesPosterUrls() {
        assertTrue(TitleMatcher.isValidPosterUrl("https://images.btttr.cc/posters/tt0133093.jpg"))
        assertTrue(TitleMatcher.isValidPosterUrl("http://cdn.example.com/poster.png"))
        assertFalse(TitleMatcher.isValidPosterUrl(""))
        assertFalse(TitleMatcher.isValidPosterUrl("ftp://cdn.example.com/poster.jpg"))
        assertFalse(TitleMatcher.isValidPosterUrl("javascript:alert(1)"))
        assertFalse(TitleMatcher.isValidPosterUrl("https://cdn.example.com/has space.jpg"))
        assertFalse(TitleMatcher.isValidPosterUrl("not-a-url"))
    }

    // --- BetterPostersRepository integration tests ---

    private fun newPrefs(name: String) =
        PreferenceDataStoreFactory.create(scope = scope) { tmp.newFile("$name.preferences_pb") }

    private fun stremioProvider(authKey: String = "secret-stremio-auth-key-999") = ProviderEntity(
        id = 1L,
        name = "Stremio",
        type = ProviderType.STREMIO,
        url = "https://api.strem.io",
        username = "user@example.com",
        password = authKey,
        userAgent = null,
        streamFormat = org.imdtv.iptvtv.data.model.StreamFormat.TS,
        epgOverrideUrls = emptyList(),
        lastSync = null,
        enabled = true,
    )

    private fun betterPostersManifestJson(version: String = "1.0.0") = """
        {
          "id": "cc.btttr.betterposters",
          "name": "BetterPosters",
          "version": "$version",
          "resources": ["meta"],
          "types": ["movie", "series"],
          "idPrefixes": ["tt"]
        }
    """.trimIndent()

    @Test
    fun stremioAccountWithBetterPostersDiscoversResolvesAndDeduplicates() = runBlocking {
        val cinemetaHits = AtomicInteger(0)
        val bpMetaHits = AtomicInteger(0)
        val secretConfigToken = "personal-rpdb-secret-token-xyz"
        var baseUrl = ""

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/addonCollectionGet" -> MockResponse().setBody(
                        """
                        {
                          "result": {
                            "addons": [
                              {
                                "transportUrl": "$baseUrl/bp/$secretConfigToken/manifest.json",
                                "manifest": ${betterPostersManifestJson()}
                              }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/cinemeta/catalog/movie/top/search=") -> {
                        cinemetaHits.incrementAndGet()
                        MockResponse().setBody(
                            """
                            {
                              "metas": [
                                {"id": "tt0133093", "type": "movie", "name": "The Matrix", "releaseInfo": "1999", "poster": "https://cinemeta.example/matrix.jpg"}
                              ]
                            }
                            """.trimIndent(),
                        )
                    }
                    path == "/bp/$secretConfigToken/meta/movie/tt0133093.json" -> {
                        bpMetaHits.incrementAndGet()
                        MockResponse().setBody(
                            """
                            {
                              "meta": {
                                "id": "tt0133093",
                                "type": "movie",
                                "name": "The Matrix",
                                "poster": "https://images.btttr.cc/custom/tt0133093.jpg"
                              }
                            }
                            """.trimIndent(),
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        baseUrl = server.url("").toString().trimEnd('/')

        val prefs = newPrefs("bp_detected")
        val settings = SettingsRepository(prefs)
        val addonClient = AddonClient(http, null, json)
        val addonRepo = AddonRepository(prefs, addonClient, json)
        val providerDao = FakeProviderDao(listOf(stremioProvider()))
        val stremioAuth = StremioAuth(http, json, api = baseUrl, link = baseUrl)
        val cacheDir = tmp.newFolder("cache_detected")

        val repo = BetterPostersRepository(
            cacheDir = cacheDir,
            providerDao = providerDao,
            stremioAuth = stremioAuth,
            addonClient = addonClient,
            addonRepo = addonRepo,
            settings = settings,
            json = json,
            scope = scope,
            cinemetaManifestUrl = "$baseUrl/cinemeta/manifest.json",
        )

        val detected = withTimeout(5_000) { repo.state.first { it.status == BetterPostersStatus.DETECTED } }
        assertTrue(detected.active)

        // Resolve two quality variants simultaneously: must share a single Cinemeta & BetterPosters lookup.
        val (p1, p2) = listOf(
            async { repo.resolvePoster(Kind.MOVIE, "101", "UK | The Matrix (1999) 4K HDR", null) },
            async { repo.resolvePoster(Kind.MOVIE, "102", "EN - The Matrix 1999 FHD", 1999) },
        ).awaitAll()

        assertEquals("https://images.btttr.cc/custom/tt0133093.jpg", p1)
        assertEquals("https://images.btttr.cc/custom/tt0133093.jpg", p2)
        assertEquals(1, cinemetaHits.get())
        assertEquals(1, bpMetaHits.get())
        assertEquals("https://images.btttr.cc/custom/tt0133093.jpg", repo.cachedPoster(Kind.MOVIE, "103", "The Matrix (1999) [DV]", null))

        // Switch setting to Playlist: immediately disables BetterPosters without restart.
        settings.update { it.copy(posterSource = PosterSource.PLAYLIST) }
        withTimeout(5_000) { repo.state.first { it.source == PosterSource.PLAYLIST } }
        assertNull(repo.cachedPoster(Kind.MOVIE, "101", "UK | The Matrix (1999) 4K HDR", null))
        assertNull(repo.resolvePoster(Kind.MOVIE, "101", "UK | The Matrix (1999) 4K HDR", null))

        // Switch back to BetterPosters: cached artwork is immediately restored without new network calls.
        settings.update { it.copy(posterSource = PosterSource.BETTER_POSTERS) }
        withTimeout(5_000) { repo.state.first { it.source == PosterSource.BETTER_POSTERS } }
        assertEquals("https://images.btttr.cc/custom/tt0133093.jpg", repo.cachedPoster(Kind.MOVIE, "101", "UK | The Matrix (1999) 4K HDR", null))
        assertEquals(1, bpMetaHits.get())

        // Image download failure triggers immediate fallback to playlist artwork.
        repo.markImageFailed("https://images.btttr.cc/custom/tt0133093.jpg")
        assertNull(repo.cachedPoster(Kind.MOVIE, "101", "UK | The Matrix (1999) 4K HDR", null))
        assertNull(repo.resolvePoster(Kind.MOVIE, "101", "UK | The Matrix (1999) 4K HDR", null))

        // Persist cache to disk and verify zero secrets/tokens are written in clear text.
        repo.flushDiskCache()
        val cacheText = File(cacheDir, "better_posters_cache.json").readText()
        assertFalse("Auth key must never appear in cache file", secretConfigToken in cacheText)
        assertFalse("Stremio auth key must never appear in cache file", "secret-stremio-auth-key-999" in cacheText)
    }

    @Test
    fun stremioAccountWithoutBetterPostersReportsNotInstalledAndFallsBack() = runBlocking {
        var baseUrl = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/addonCollectionGet" -> MockResponse().setBody(
                    """
                    {
                      "result": {
                        "addons": [
                          {
                            "transportUrl": "$baseUrl/other/manifest.json",
                            "manifest": {"id": "org.other.addon", "name": "Other Addon", "resources": ["stream"], "types": ["movie"]}
                          }
                        ]
                      }
                    }
                    """.trimIndent(),
                )
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        baseUrl = server.url("").toString().trimEnd('/')

        val prefs = newPrefs("bp_not_installed")
        val settings = SettingsRepository(prefs)
        val addonClient = AddonClient(http, null, json)
        val addonRepo = AddonRepository(prefs, addonClient, json)
        val providerDao = FakeProviderDao(listOf(stremioProvider()))
        val stremioAuth = StremioAuth(http, json, api = baseUrl, link = baseUrl)

        val repo = BetterPostersRepository(
            cacheDir = tmp.newFolder("cache_not_installed"),
            providerDao = providerDao,
            stremioAuth = stremioAuth,
            addonClient = addonClient,
            addonRepo = addonRepo,
            settings = settings,
            json = json,
            scope = scope,
            cinemetaManifestUrl = "$baseUrl/cinemeta/manifest.json",
        )

        val st = withTimeout(5_000) { repo.state.first { it.status == BetterPostersStatus.NOT_INSTALLED } }
        assertFalse(st.active)
        assertNull(repo.resolvePoster(Kind.MOVIE, "tt0133093", "The Matrix", 1999))
    }

    @Test
    fun noStremioAccountReportsNotConnectedAndMakesNoNetworkRequests() = runBlocking {
        server.start()
        val baseUrl = server.url("").toString().trimEnd('/')

        val prefs = newPrefs("bp_not_connected")
        val settings = SettingsRepository(prefs)
        val addonClient = AddonClient(http, null, json)
        val addonRepo = AddonRepository(prefs, addonClient, json)
        val providerDao = FakeProviderDao(emptyList())
        val stremioAuth = StremioAuth(http, json, api = baseUrl, link = baseUrl)

        val repo = BetterPostersRepository(
            cacheDir = tmp.newFolder("cache_not_connected"),
            providerDao = providerDao,
            stremioAuth = stremioAuth,
            addonClient = addonClient,
            addonRepo = addonRepo,
            settings = settings,
            json = json,
            scope = scope,
            cinemetaManifestUrl = "$baseUrl/cinemeta/manifest.json",
        )

        val st = withTimeout(5_000) { repo.state.first { it.status == BetterPostersStatus.NOT_CONNECTED } }
        assertFalse(st.active)
        assertNull(repo.resolvePoster(Kind.MOVIE, "tt0133093", "The Matrix", 1999))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun errorAndRemovalFallBackAndConfigChangeInvalidatesPosterCache() = runBlocking {
        var configPath = "configA"
        var returnInvalidPoster = false
        var returnServerError = false
        var includeBetterPosters = true
        val cinemetaHits = AtomicInteger(0)
        var baseUrl = ""

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/addonCollectionGet" -> {
                        val addonsJson = if (includeBetterPosters) {
                            """[{"transportUrl": "$baseUrl/bp/$configPath/manifest.json", "manifest": ${betterPostersManifestJson()}}]"""
                        } else {
                            "[]"
                        }
                        MockResponse().setBody("""{"result": {"addons": $addonsJson}}""")
                    }
                    path.startsWith("/cinemeta/catalog/series/top/search=") -> {
                        cinemetaHits.incrementAndGet()
                        MockResponse().setBody(
                            """{"metas": [{"id": "tt0903747", "type": "series", "name": "Breaking Bad", "releaseInfo": "2008-2013"}]}""",
                        )
                    }
                    path == "/bp/configA/meta/series/tt0903747.json" -> when {
                        returnServerError -> MockResponse().setResponseCode(500)
                        returnInvalidPoster -> MockResponse().setBody("""{"meta": {"id": "tt0903747", "poster": "not-a-valid-url"}}""")
                        else -> MockResponse().setBody("""{"meta": {"id": "tt0903747", "poster": "https://images.btttr.cc/a/tt0903747.jpg"}}""")
                    }
                    path == "/bp/configB/meta/series/tt0903747.json" ->
                        MockResponse().setBody("""{"meta": {"id": "tt0903747", "poster": "https://images.btttr.cc/b/tt0903747.jpg"}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        baseUrl = server.url("").toString().trimEnd('/')

        val prefs = newPrefs("bp_errors_and_reload")
        val settings = SettingsRepository(prefs)
        val addonClient = AddonClient(http, null, json)
        val addonRepo = AddonRepository(prefs, addonClient, json)
        val providerDao = FakeProviderDao(listOf(stremioProvider()))
        val stremioAuth = StremioAuth(http, json, api = baseUrl, link = baseUrl)
        val cacheDir = tmp.newFolder("cache_reload")

        val repo = BetterPostersRepository(
            cacheDir = cacheDir,
            providerDao = providerDao,
            stremioAuth = stremioAuth,
            addonClient = addonClient,
            addonRepo = addonRepo,
            settings = settings,
            json = json,
            scope = scope,
            cinemetaManifestUrl = "$baseUrl/cinemeta/manifest.json",
        )
        withTimeout(5_000) { repo.state.first { it.status == BetterPostersStatus.DETECTED } }

        // 1. Resolve with configA and persist to disk.
        val firstPoster = repo.resolvePoster(Kind.SERIES, "201", "Breaking Bad (2008) 4K", null)
        assertEquals("https://images.btttr.cc/a/tt0903747.jpg", firstPoster)
        assertEquals(1, cinemetaHits.get())
        repo.flushDiskCache()

        // 2. Recreate repository (simulating app restart): persisted cache returns poster immediately without Cinemeta call.
        val restarted = BetterPostersRepository(
            cacheDir = cacheDir,
            providerDao = providerDao,
            stremioAuth = stremioAuth,
            addonClient = addonClient,
            addonRepo = addonRepo,
            settings = settings,
            json = json,
            scope = scope,
            cinemetaManifestUrl = "$baseUrl/cinemeta/manifest.json",
        )
        withTimeout(5_000) { restarted.state.first { it.status == BetterPostersStatus.DETECTED } }
        assertEquals("https://images.btttr.cc/a/tt0903747.jpg", restarted.cachedPoster(Kind.SERIES, "201", "Breaking Bad (2008) 4K", null))
        assertEquals(1, cinemetaHits.get())

        // 3. BetterPosters configuration changes (configA -> configB): poster cache invalidates, IMDb cache stays!
        configPath = "configB"
        restarted.refresh(force = true)
        assertNull(restarted.cachedPoster(Kind.SERIES, "201", "Breaking Bad (2008) 4K", null))
        val updatedPoster = restarted.resolvePoster(Kind.SERIES, "201", "Breaking Bad (2008) 4K", null)
        assertEquals("https://images.btttr.cc/b/tt0903747.jpg", updatedPoster)
        assertEquals("IMDb ID cache should be retained across poster config changes", 1, cinemetaHits.get())

        // 4. BetterPosters removed from Stremio account -> status flips to NOT_INSTALLED and falls back immediately.
        includeBetterPosters = false
        restarted.refresh(force = true)
        assertEquals(BetterPostersStatus.NOT_INSTALLED, restarted.state.value.status)
        assertNull(restarted.cachedPoster(Kind.SERIES, "201", "Breaking Bad (2008) 4K", null))
        assertNull(restarted.resolvePoster(Kind.SERIES, "201", "Breaking Bad (2008) 4K", null))

        // 5. Re-enable with HTTP 500 error -> falls back cleanly without crashing.
        includeBetterPosters = true
        configPath = "configA"
        returnServerError = true
        restarted.refresh(force = true)
        assertNull(restarted.resolvePoster(Kind.SERIES, "201", "Breaking Bad (2008) 4K", null))

        // 6. Invalid poster URL returned -> rejected & falls back cleanly.
        returnServerError = false
        returnInvalidPoster = true
        configPath = "configA"
        // Use a direct IMDb ID to avoid the 5-minute transient miss from step 5.
        assertNull(restarted.resolvePoster(Kind.SERIES, "tt0903747", "Breaking Bad", 2008))
    }

    @Test
    fun inFlightDeduplicationPreventsDuplicateJobsAndHandlesCancellationAndCompletionCleanly() = runBlocking {
        val bpHits = AtomicInteger(0)
        val slowMovieHits = AtomicInteger(0)
        var baseUrl = ""

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/addonCollectionGet" -> MockResponse().setBody(
                        """{"result": {"addons": [{"transportUrl": "$baseUrl/bp/manifest.json", "manifest": ${betterPostersManifestJson()}}]}}""",
                    )
                    path == "/bp/meta/movie/tt0133093.json" -> {
                        bpHits.incrementAndGet()
                        MockResponse()
                            .setBodyDelay(120, TimeUnit.MILLISECONDS)
                            .setBody("""{"meta": {"id": "tt0133093", "poster": "https://images.btttr.cc/tt0133093.jpg"}}""")
                    }
                    path == "/bp/meta/movie/tt0110912.json" -> {
                        MockResponse()
                            .setBodyDelay(180, TimeUnit.MILLISECONDS)
                            .setBody("""{"meta": {"id": "tt0110912", "poster": "https://images.btttr.cc/tt0110912.jpg"}}""")
                    }
                    path == "/bp/meta/movie/tt0068646.json" -> {
                        slowMovieHits.incrementAndGet()
                        MockResponse()
                            .setBodyDelay(250, TimeUnit.MILLISECONDS)
                            .setBody("""{"meta": {"id": "tt0068646", "poster": "https://images.btttr.cc/tt0068646.jpg"}}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        baseUrl = server.url("").toString().trimEnd('/')

        val prefs = newPrefs("bp_inflight")
        val settings = SettingsRepository(prefs)
        val addonClient = AddonClient(http, null, json)
        val addonRepo = AddonRepository(prefs, addonClient, json)
        val providerDao = FakeProviderDao(listOf(stremioProvider()))
        val stremioAuth = StremioAuth(http, json, api = baseUrl, link = baseUrl)

        val repo = BetterPostersRepository(
            cacheDir = tmp.newFolder("cache_inflight"),
            providerDao = providerDao,
            stremioAuth = stremioAuth,
            addonClient = addonClient,
            addonRepo = addonRepo,
            settings = settings,
            json = json,
            scope = scope,
            cinemetaManifestUrl = "$baseUrl/cinemeta/manifest.json",
        )
        withTimeout(5_000) { repo.state.first { it.status == BetterPostersStatus.DETECTED } }

        // 1. 20 concurrent callers share a single registered Deferred and trigger exactly one HTTP request.
        val results = (1..20).map { idx ->
            async(Dispatchers.IO) {
                repo.resolvePoster(Kind.MOVIE, "tt0133093", "The Matrix #$idx", 1999)
            }
        }.awaitAll()
        assertTrue(results.all { it == "https://images.btttr.cc/tt0133093.jpg" })
        assertEquals("Concurrent callers must not start duplicate network jobs", 1, bpHits.get())
        assertEquals("Completed Deferred must be evicted from inFlight map", 0, repo.inFlightCount())

        // 2. Cancelling one of two concurrent waiters must NOT cancel the shared job for the remaining waiter.
        val waiter1 = async(Dispatchers.IO) { repo.resolvePoster(Kind.MOVIE, "tt0110912", "Pulp Fiction", 1994) }
        val waiter2 = async(Dispatchers.IO) { repo.resolvePoster(Kind.MOVIE, "tt0110912", "Pulp Fiction", 1994) }
        delay(30)
        waiter1.cancel()
        assertEquals("https://images.btttr.cc/tt0110912.jpg", waiter2.await())
        assertEquals(0, repo.inFlightCount())

        // 3. Cancelling the sole waiter evicts and cancels the Deferred so a later caller succeeds cleanly without spinning.
        val solo = async(Dispatchers.IO) { repo.resolvePoster(Kind.MOVIE, "tt0068646", "The Godfather", 1972) }
        delay(40)
        solo.cancel()
        solo.join()
        assertEquals("Cancelled Deferred must not remain in inFlight map", 0, repo.inFlightCount())

        val retry = withTimeout(5_000) { repo.resolvePoster(Kind.MOVIE, "tt0068646", "The Godfather", 1972) }
        assertEquals("https://images.btttr.cc/tt0068646.jpg", retry)
        assertEquals(0, repo.inFlightCount())
    }

    @Test
    fun periodicDiscoveryDetectsBetterPostersInstalledLaterWithoutSettingsOrRestart() = runBlocking {
        val installBetterPosters = AtomicBoolean(false)
        var baseUrl = ""

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/addonCollectionGet" -> {
                        val addons = if (installBetterPosters.get()) {
                            """[{"transportUrl": "$baseUrl/bp/manifest.json", "manifest": ${betterPostersManifestJson()}}]"""
                        } else {
                            "[]"
                        }
                        MockResponse().setBody("""{"result": {"addons": $addons}}""")
                    }
                    path == "/bp/meta/movie/tt0133093.json" ->
                        MockResponse().setBody("""{"meta": {"id": "tt0133093", "poster": "https://images.btttr.cc/auto/tt0133093.jpg"}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        baseUrl = server.url("").toString().trimEnd('/')

        val prefs = newPrefs("bp_periodic_install")
        val settings = SettingsRepository(prefs)
        val addonClient = AddonClient(http, null, json)
        val addonRepo = AddonRepository(prefs, addonClient, json)
        val providerDao = FakeProviderDao(listOf(stremioProvider()))
        val stremioAuth = StremioAuth(http, json, api = baseUrl, link = baseUrl)

        val repo = BetterPostersRepository(
            cacheDir = tmp.newFolder("cache_periodic_install"),
            providerDao = providerDao,
            stremioAuth = stremioAuth,
            addonClient = addonClient,
            addonRepo = addonRepo,
            settings = settings,
            json = json,
            scope = scope,
            cinemetaManifestUrl = "$baseUrl/cinemeta/manifest.json",
            discoveryRefreshMs = 80L,
            discoveryRetryMs = 50L,
        )

        val initial = withTimeout(5_000) { repo.state.first { it.status == BetterPostersStatus.NOT_INSTALLED } }
        assertFalse(initial.active)
        assertNull(repo.resolvePoster(Kind.MOVIE, "tt0133093", "The Matrix", 1999))

        // User installs BetterPosters on their Stremio account externally; periodic refresh detects it automatically.
        installBetterPosters.set(true)
        val detected = withTimeout(3_000) { repo.state.first { it.status == BetterPostersStatus.DETECTED } }
        assertTrue(detected.active)
        assertTrue(detected.generation > initial.generation)
        assertEquals(
            "https://images.btttr.cc/auto/tt0133093.jpg",
            repo.resolvePoster(Kind.MOVIE, "tt0133093", "The Matrix", 1999),
        )
    }

    @Test
    fun periodicDiscoveryRecoversAutomaticallyAfterInitialDiscoveryFailure() = runBlocking {
        val stremioOutage = AtomicBoolean(true)
        val discoveryAttempts = AtomicInteger(0)
        var baseUrl = ""

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/addonCollectionGet" -> {
                        discoveryAttempts.incrementAndGet()
                        if (stremioOutage.get()) {
                            MockResponse().setResponseCode(500)
                        } else {
                            MockResponse().setBody(
                                """{"result": {"addons": [{"transportUrl": "$baseUrl/bp/manifest.json", "manifest": ${betterPostersManifestJson()}}]}}""",
                            )
                        }
                    }
                    path == "/bp/meta/movie/tt0133093.json" ->
                        MockResponse().setBody("""{"meta": {"id": "tt0133093", "poster": "https://images.btttr.cc/recovered/tt0133093.jpg"}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        baseUrl = server.url("").toString().trimEnd('/')

        val prefs = newPrefs("bp_periodic_recovery")
        val settings = SettingsRepository(prefs)
        val addonClient = AddonClient(http, null, json)
        val addonRepo = AddonRepository(prefs, addonClient, json)
        val providerDao = FakeProviderDao(listOf(stremioProvider()))
        val stremioAuth = StremioAuth(http, json, api = baseUrl, link = baseUrl)

        val repo = BetterPostersRepository(
            cacheDir = tmp.newFolder("cache_periodic_recovery"),
            providerDao = providerDao,
            stremioAuth = stremioAuth,
            addonClient = addonClient,
            addonRepo = addonRepo,
            settings = settings,
            json = json,
            scope = scope,
            cinemetaManifestUrl = "$baseUrl/cinemeta/manifest.json",
            discoveryRefreshMs = 60_000L, // long normal TTL proves retry uses the shorter discoveryRetryMs
            discoveryRetryMs = 60L,
        )

        withTimeout(5_000) { repo.state.first { it.status == BetterPostersStatus.NOT_INSTALLED && discoveryAttempts.get() >= 1 } }

        // Stremio API recovers -> shorter failure retry interval picks up BetterPosters automatically without Settings/restart.
        stremioOutage.set(false)
        val recovered = withTimeout(3_000) { repo.state.first { it.status == BetterPostersStatus.DETECTED } }
        assertTrue(recovered.active)
        assertEquals(
            "https://images.btttr.cc/recovered/tt0133093.jpg",
            repo.resolvePoster(Kind.MOVIE, "tt0133093", "The Matrix", 1999),
        )
    }

    /** Minimal in-memory [ProviderDao] for fast JVM tests without Room/Robolectric overhead. */
    private class FakeProviderDao(initial: List<ProviderEntity>) : ProviderDao() {
        private val flow = MutableStateFlow(initial)
        fun set(list: List<ProviderEntity>) { flow.value = list }

        override suspend fun insertRaw(p: ProviderEntity): Long { flow.value = flow.value + p; return p.id }
        override suspend fun updateRaw(p: ProviderEntity) { flow.value = flow.value.map { if (it.id == p.id) p else it } }
        override suspend fun getRaw(id: Long): ProviderEntity? = flow.value.firstOrNull { it.id == id }
        override fun observeRaw(id: Long): Flow<ProviderEntity?> = MutableStateFlow(flow.value.firstOrNull { it.id == id })
        override fun observeAllRaw(): Flow<List<ProviderEntity>> = flow
        override suspend fun allRaw(): List<ProviderEntity> = flow.value
        override suspend fun delete(p: ProviderEntity) { flow.value = flow.value.filterNot { it.id == p.id } }
        override suspend fun ids(): List<Long> = flow.value.map { it.id }
        override suspend fun liveIds(): List<Long> = emptyList()
        override suspend fun setNameStrip(id: Long, s: String) = Unit
        override suspend fun setMergeOn(id: Long, on: Boolean) = Unit
        override suspend fun setCatchUpOffset(id: Long, minutes: Int) = Unit
        override suspend fun setCategoryStrip(id: Long, s: String) = Unit
        override suspend fun setContentOff(id: Long, s: String) = Unit
        override suspend fun setEnabled(id: Long, on: Boolean) = Unit
        override suspend fun setDvrKeyRaw(id: Long, sealed: String) = Unit
        override suspend fun setLastSync(id: Long, t: Long) = Unit
        override suspend fun setMaxConnections(id: Long, n: Int?) = Unit
        override suspend fun replaceInChannelUrls(pid: Long, from: String, to: String) = Unit
        override suspend fun replaceInMovieUrls(pid: Long, from: String, to: String) = Unit
        override suspend fun replaceInEpisodeUrls(pid: Long, from: String, to: String) = Unit
    }
}
