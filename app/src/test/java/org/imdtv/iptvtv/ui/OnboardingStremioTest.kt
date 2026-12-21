package org.imdtv.iptvtv.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.imdtv.iptvtv.AppContainer
import org.imdtv.iptvtv.data.addons.AddonClient
import org.imdtv.iptvtv.data.addons.AddonRepository
import org.imdtv.iptvtv.data.addons.BetterPostersRepository
import org.imdtv.iptvtv.data.addons.BetterPostersStatus
import org.imdtv.iptvtv.data.db.AppDatabase
import org.imdtv.iptvtv.data.db.ProviderEntity
import org.imdtv.iptvtv.data.db.ProviderType
import org.imdtv.iptvtv.data.model.Kind
import org.imdtv.iptvtv.data.model.StreamFormat
import org.imdtv.iptvtv.data.repo.CatalogueSync
import org.imdtv.iptvtv.data.repo.ProviderRepository
import org.imdtv.iptvtv.data.settings.SettingsRepository
import org.imdtv.iptvtv.data.source.MatflixConfig
import org.imdtv.iptvtv.data.source.STREMIO_ADDONS
import org.imdtv.iptvtv.data.source.StremioAuth
import org.imdtv.iptvtv.data.source.StremioSource
import org.imdtv.iptvtv.ui.settings.STREMIO_ADDONS_URL
import org.imdtv.iptvtv.ui.settings.ServerStep
import org.imdtv.iptvtv.ui.settings.StremioAddFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-mdpi")
@OptIn(ExperimentalComposeUiApi::class)
class OnboardingStremioTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var mode: InputModeManager
    private lateinit var server: MockWebServer
    private lateinit var testScope: CoroutineScope
    private lateinit var container: AppContainer
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient()

    private val recordedPaths = CopyOnWriteArrayList<String>()
    private val failCreateLink = AtomicBoolean(false)
    private val pollApprovalCount = AtomicInteger(0)
    private val approveLinkAfterPolls = AtomicInteger(Int.MAX_VALUE)
    private val includeBetterPosters = AtomicBoolean(true)

    private fun cinemetaManifest() = """{"id":"com.linvo.cinemeta","name":"Cinemeta","types":["movie","series"],"idPrefixes":["tt"],"resources":["catalog","meta"],"catalogs":[
        {"type":"movie","id":"top","name":"Popular","extra":[]},
        {"type":"series","id":"top","name":"Popular","extra":[]}
    ]}"""

    private fun betterPostersManifest() = """{"id":"org.betterposters","name":"BetterPosters","types":["movie","series"],"idPrefixes":["tt"],"resources":["meta"],"catalogs":[]}"""

    private fun addonsResponse(): String {
        val list = buildList {
            add("""{"transportUrl":"${server.url("/cm/manifest.json")}","manifest":${cinemetaManifest()}}""")
            if (includeBetterPosters.get()) {
                add("""{"transportUrl":"${server.url("/bp/manifest.json")}","manifest":${betterPostersManifest()}}""")
            }
        }
        return """{"result":{"addons":[${list.joinToString(",")}]}}"""
    }

    @Before
    fun setUp() {
        recordedPaths.clear()
        failCreateLink.set(false)
        pollApprovalCount.set(0)
        approveLinkAfterPolls.set(Int.MAX_VALUE)
        includeBetterPosters.set(true)

        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                recordedPaths += path
                return when {
                    path.startsWith("/link/api/v2/create") -> {
                        if (failCreateLink.get()) {
                            MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Service unavailable"}}""")
                        } else {
                            MockResponse().setBody("""{"result":{"code":"ABCD","link":"https://link.stremio.com/?code=ABCD"}}""")
                        }
                    }
                    path.startsWith("/link/api/v2/read") -> {
                        val n = pollApprovalCount.incrementAndGet()
                        if (n >= approveLinkAfterPolls.get()) {
                            MockResponse().setBody("""{"result":{"authKey":"LINK_AUTH_KEY"}}""")
                        } else {
                            MockResponse().setBody("""{"result":null}""")
                        }
                    }
                    path == "/api/login" -> {
                        val body = request.body.readUtf8()
                        if ("\"password\":\"secret123\"" in body) {
                            MockResponse().setBody("""{"result":{"authKey":"PASS_AUTH_KEY"}}""")
                        } else {
                            MockResponse().setBody("""{"error":{"code":3,"message":"Wrong email or password","wrongPass":true}}""")
                        }
                    }
                    path == "/api/addonCollectionGet" -> MockResponse().setBody(addonsResponse())
                    path == "/cm/manifest.json" -> MockResponse().setBody(cinemetaManifest())
                    path == "/bp/manifest.json" -> MockResponse().setBody(betterPostersManifest())
                    path == "/cm/catalog/movie/top.json" -> MockResponse().setBody("""{"metas":[{"id":"tt0133093","type":"movie","name":"The Matrix","releaseInfo":"1999","poster":"https://p/m1.jpg"}]}""")
                    path == "/cm/catalog/series/top.json" -> MockResponse().setBody("""{"metas":[{"id":"tt0903747","type":"series","name":"Breaking Bad","releaseInfo":"2008","poster":"https://p/s1.jpg"}]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        container = AppContainer(ctx)
    }

    @After
    fun tearDown() {
        testScope.cancel()
        server.shutdown()
    }

    private fun testAuth() = StremioAuth(
        http = http,
        json = json,
        api = server.url("/").toString().trimEnd('/'),
        link = server.url("/link").toString(),
    )

    private fun newFlow() = StremioAddFlow(container, testScope, authOverride = testAuth())

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            mode = LocalInputModeManager.current
            Box(Modifier.fillMaxSize()) { content() }
        }
        rule.runOnIdle { mode.requestInputMode(InputMode.Keyboard) }
        rule.waitForIdle()
    }

    private fun focusedOn(text: String) = rule.onNode(isFocused()).assert(
        hasAnyDescendant(hasText(text)).let { d ->
            SemanticsMatcher("shows $text") { d.matches(it) || hasText(text).matches(it) }
        },
    )

    private fun waitUntilStep(flow: StremioAddFlow, timeoutMs: Long = 5_000, predicate: (ServerStep?) -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (predicate(flow.step.value)) return
            Thread.sleep(25)
        }
        assertTrue("Timed out waiting for expected step, current=${flow.step.value}", predicate(flow.step.value))
    }

    private fun stremioProvider(
        url: String = "https://api.strem.io",
        password: String? = "AUTH_KEY",
        enabled: Boolean = true,
    ) = ProviderEntity(
        id = 2L,
        name = "Stremio",
        type = ProviderType.STREMIO,
        url = url,
        username = "",
        password = password,
        userAgent = null,
        streamFormat = StreamFormat.TS,
        epgOverrideUrls = emptyList(),
        lastSync = null,
        enabled = enabled,
        contentOff = Kind.LIVE.name,
    )

    @Test
    fun eligibilityOnlyAppliesToInitialSetupWithoutLinkedStremioAccount() {
        assertTrue(shouldOfferOnboardingStremio(FormJob.ADD, isInitialSetup = true, hasLinkedStremio = false))
        // Automatically bypassed if a Stremio account is already linked.
        assertFalse(shouldOfferOnboardingStremio(FormJob.ADD, isInitialSetup = true, hasLinkedStremio = true))
        // Never offered when adding another playlist from Settings, editing, restoring, or following.
        assertFalse(shouldOfferOnboardingStremio(FormJob.ADD, isInitialSetup = false, hasLinkedStremio = false))
        assertFalse(shouldOfferOnboardingStremio(FormJob.EDIT, isInitialSetup = true, hasLinkedStremio = false))
        assertFalse(shouldOfferOnboardingStremio(FormJob.RESTORE, isInitialSetup = true, hasLinkedStremio = false))
        assertFalse(shouldOfferOnboardingStremio(FormJob.FOLLOW, isInitialSetup = true, hasLinkedStremio = false))
    }

    @Test
    fun linkedStremioDetectionIgnoresStandaloneAddonsAndDisabledAccounts() {
        assertFalse(hasLinkedStremioAccount(emptyList()))
        assertTrue(hasLinkedStremioAccount(listOf(stremioProvider())))
        // Standalone add-ons by URL are not a linked Stremio account.
        assertFalse(hasLinkedStremioAccount(listOf(stremioProvider(url = STREMIO_ADDONS_URL, password = "${STREMIO_ADDONS}https://example/manifest.json"))))
        assertFalse(hasLinkedStremioAccount(listOf(stremioProvider(password = ""))))
        assertFalse(hasLinkedStremioAccount(listOf(stremioProvider(enabled = false))))
    }

    @Test
    fun introShowsRequiredCopyNoPrematurePollingAndClearOfSetupLogo() {
        val flow = newFlow()
        var skipped = 0
        var linked = 0
        show { OnboardingStremioScreen(flow = flow, onLinked = { linked++ }, onSkip = { skipped++ }) }

        rule.onNodeWithText("Link your Stremio account").assertIsDisplayed()
        rule.onNodeWithText("Optional").assertIsDisplayed()
        rule.onNodeWithText("Access your existing Stremio add-ons and catalogues.").assertIsDisplayed()
        rule.onNodeWithText("Enhanced movie and series artwork through BetterPosters, when available in your linked account.").assertIsDisplayed()
        rule.onNodeWithText("Easy account linking using your phone or email and password.").assertIsDisplayed()
        rule.onNodeWithTag("onboarding_stremio_link_button").assertIsDisplayed()
        rule.onNodeWithTag("onboarding_stremio_skip_button").assertIsDisplayed()
        focusedOn("Link Stremio account")

        // No network or polling request may start until the user explicitly chooses to link.
        assertTrue("Expected zero requests before clicking Link, got $recordedPaths", recordedPaths.isEmpty())
        assertNull(flow.step.value)
        assertEquals(0, skipped)
        assertEquals(0, linked)

        // Nothing on the screen overlaps SetupLogo (848..912, 24..88).
        val logo = Rect(848f, 24f, 912f, 88f)
        val nodes = rule.onAllNodes(
            SemanticsMatcher("text or button") { SemanticsProperties.Text in it.config || SemanticsActions.OnClick in it.config },
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        val overlapped = nodes.filter { it.boundsInRoot.overlaps(logo) }.map { it.config.getOrNull(SemanticsProperties.Text) }
        assertEquals(emptyList<Any?>(), overlapped)
    }

    @Test
    fun skipForNowProceedsWithoutNetworkCallsOrBlockingSetup() {
        val flow = newFlow()
        var skipped = 0
        show { OnboardingStremioScreen(flow = flow, onLinked = {}, onSkip = { skipped++ }) }

        rule.onNodeWithTag("onboarding_stremio_skip_button").performClick()
        rule.waitForIdle()

        assertEquals(1, skipped)
        assertTrue(recordedPaths.isEmpty())
        assertNull(flow.step.value)
    }

    @Test
    fun cancelAndBackDuringQrPollingStopPollingAndReturnToOptionalChoice() {
        val flow = newFlow()
        var skipped = 0
        show { OnboardingStremioScreen(flow = flow, onLinked = {}, onSkip = { skipped++ }) }

        // Start linking only when user clicks "Link Stremio account".
        rule.onNodeWithTag("onboarding_stremio_link_button").performClick()
        waitUntilStep(flow) { it is ServerStep.Code }
        rule.waitForIdle()

        rule.onNodeWithTag("stremio_qr_image").assertIsDisplayed()
        rule.onNodeWithTag("stremio_use_password_row").assertIsDisplayed()
        assertTrue(recordedPaths.any { it.startsWith("/link/api/v2/create") })

        // Cancel stops polling and returns cleanly to the optional choice page.
        rule.onNodeWithTag("onboarding_stremio_cancel_button").performClick()
        rule.waitForIdle()
        assertNull(flow.step.value)
        rule.onNodeWithTag("onboarding_stremio_link_button").assertIsDisplayed()
        val pollsAfterCancel = pollApprovalCount.get()

        // Start again and press Back: cancels polling and returns to intro without skipping.
        rule.onNodeWithTag("onboarding_stremio_link_button").performClick()
        waitUntilStep(flow) { it is ServerStep.Code }
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertNull(flow.step.value)
        assertEquals(0, skipped)
        assertEquals(pollsAfterCancel, pollApprovalCount.get())

        // Skip for now works cleanly after cancelling.
        rule.onNodeWithTag("onboarding_stremio_skip_button").performClick()
        rule.waitForIdle()
        assertEquals(1, skipped)
    }

    @Test
    fun failedAuthenticationAndConnectivityErrorAllowRetryOrSkip() {
        failCreateLink.set(true)
        val flow = newFlow()
        var skipped = 0
        show { OnboardingStremioScreen(flow = flow, onLinked = {}, onSkip = { skipped++ }) }

        // Connectivity error while generating link code shows Failed state with Retry + Email/Password + Skip.
        rule.onNodeWithTag("onboarding_stremio_link_button").performClick()
        waitUntilStep(flow) { it is ServerStep.Failed }
        rule.waitForIdle()

        rule.onNodeWithTag("onboarding_stremio_retry_button").assertIsDisplayed()
        rule.onNodeWithTag("onboarding_stremio_retry_password_button").assertIsDisplayed()
        rule.onNodeWithTag("onboarding_stremio_skip_button").assertIsDisplayed()

        // Retry recovers once the server is reachable again.
        failCreateLink.set(false)
        rule.onNodeWithTag("onboarding_stremio_retry_button").performClick()
        waitUntilStep(flow) { it is ServerStep.Code }
        rule.waitForIdle()

        // Switch to email & password sign-in and submit wrong password -> inline error, never blocks retry or skip.
        rule.onNodeWithTag("stremio_use_password_row").performClick()
        waitUntilStep(flow) { it is ServerStep.SignIn }
        rule.runOnIdle {
            flow.setUser("user@example.com")
            flow.setPassword("wrong")
            flow.signIn()
        }
        waitUntilStep(flow) { it is ServerStep.SignIn && it.error != null }
        rule.waitForIdle()

        val signInStep = flow.step.value as ServerStep.SignIn
        assertEquals("user@example.com", signInStep.user)
        assertNotNull(signInStep.error)
        rule.onNodeWithText(signInStep.error!!).assertIsDisplayed()

        // User can always skip even after an authentication error.
        rule.onNodeWithTag("onboarding_stremio_skip_button").performClick()
        rule.waitForIdle()
        assertEquals(1, skipped)
        assertNull(flow.step.value)
    }

    @Test
    fun passwordSignInSuccessShowsCataloguesAndDoneCompletesOnboarding() {
        val flow = newFlow()
        var linked = 0
        show { OnboardingStremioScreen(flow = flow, onLinked = { linked++ }, onSkip = {}) }

        rule.onNodeWithTag("onboarding_stremio_link_button").performClick()
        waitUntilStep(flow) { it is ServerStep.Code }
        rule.waitForIdle()

        rule.onNodeWithTag("stremio_use_password_row").performClick()
        waitUntilStep(flow) { it is ServerStep.SignIn }
        rule.runOnIdle {
            flow.setUser("viewer@matflix.tv")
            flow.setPassword("secret123")
            flow.signIn()
        }
        waitUntilStep(flow) { it is ServerStep.Libraries }
        rule.waitForIdle()

        val libs = flow.step.value as ServerStep.Libraries
        assertEquals(ProviderType.STREMIO, libs.provider.type)
        assertEquals("PASS_AUTH_KEY", libs.provider.password)
        assertEquals(Kind.LIVE.name, libs.provider.contentOff)
        assertEquals(2, libs.libs.size)
        rule.onNodeWithTag("stremio_add_server_row").assertIsDisplayed()

        // Once StremioAddFlow reports Done, OnboardingStremioScreen clears step and completes onboarding.
        rule.runOnIdle { flow.step.value = ServerStep.Done("1 movie, 1 series") }
        rule.waitForIdle()
        assertEquals(1, linked)
        assertNull(flow.step.value)
    }

    @Test
    fun qrCodeApprovalDiscoversCataloguesAndAllowsToggleBeforeAdding() {
        approveLinkAfterPolls.set(1)
        val flow = newFlow()
        show { OnboardingStremioScreen(flow = flow, onLinked = {}, onSkip = {}) }

        rule.onNodeWithTag("onboarding_stremio_link_button").performClick()
        waitUntilStep(flow, timeoutMs = 6_000) { it is ServerStep.Libraries }
        rule.waitForIdle()

        val libs = flow.step.value as ServerStep.Libraries
        assertEquals(ProviderType.STREMIO, libs.provider.type)
        assertEquals("LINK_AUTH_KEY", libs.provider.password)
        assertEquals(2, libs.libs.size)
        val firstKey = libs.libs.first().first
        rule.onNodeWithTag("stremio_library_row_$firstKey").performClick()
        rule.waitForIdle()
        assertTrue(firstKey in (flow.step.value as ServerStep.Libraries).skip)
    }

    @Test
    fun savingStremioKeepsMatflixXtreamActiveAndTriggersBetterPostersDiscovery() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        val tempDir = File(ctx.cacheDir, "onboarding_stremio_${System.nanoTime()}").apply { mkdirs() }
        val prefs = PreferenceDataStoreFactory.create { File(tempDir, "prefs.preferences_pb") }
        val settingsRepo = SettingsRepository(prefs)
        val auth = testAuth()
        val addonClient = AddonClient(http, tempDir, json)
        val addonRepo = AddonRepository(prefs, addonClient, json)
        val sync = CatalogueSync(db)
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val providerRepo = ProviderRepository(
            db = db,
            sync = sync,
            sourceFor = { p -> StremioSource(p.password.orEmpty(), emptySet(), auth, addonClient) },
            prefs = prefs,
        )
        val bpRepo = BetterPostersRepository(
            cacheDir = tempDir,
            providerDao = db.providerDao(),
            stremioAuth = auth,
            addonClient = addonClient,
            addonRepo = addonRepo,
            settings = settingsRepo,
            json = json,
            scope = repoScope,
        )
        try {
            // 1. Primary Matflix TV Xtream playlist is added and active during onboarding.
            val xtreamId = providerRepo.add(
                ProviderEntity(
                    name = MatflixConfig.XTREAM_PLAYLIST_NAME,
                    type = ProviderType.XTREAM,
                    url = MatflixConfig.XTREAM_SERVER_URL,
                    username = "customer",
                    password = "pw",
                    userAgent = null,
                    streamFormat = StreamFormat.TS,
                    epgOverrideUrls = emptyList(),
                    lastSync = null,
                ),
            )
            providerRepo.setActive(xtreamId)
            assertEquals(xtreamId, providerRepo.activeProviderId.first())
            assertFalse(hasLinkedStremioAccount(db.providerDao().all()))

            // 2. Linking Stremio saves ProviderType.STREMIO (Movies + Series only) via the existing repository.
            val stremioId = providerRepo.add(
                ProviderEntity(
                    name = "Stremio",
                    type = ProviderType.STREMIO,
                    url = "https://api.strem.io",
                    username = "",
                    password = "PASS_AUTH_KEY",
                    userAgent = null,
                    streamFormat = StreamFormat.TS,
                    epgOverrideUrls = emptyList(),
                    lastSync = null,
                    contentOff = Kind.LIVE.name,
                ),
            )
            val syncResult = providerRepo.syncNow(stremioId)
            assertEquals(1, syncResult.movies)
            assertEquals(1, syncResult.series)

            // 3. Connected Stremio account is stored for Settings -> Media Servers -> Stremio and bypasses future onboarding.
            val allProviders = db.providerDao().all()
            assertTrue(allProviders.any { it.id == stremioId && it.type == ProviderType.STREMIO })
            assertTrue(hasLinkedStremioAccount(allProviders))
            assertFalse(shouldOfferOnboardingStremio(FormJob.ADD, isInitialSetup = true, hasLinkedStremio = hasLinkedStremioAccount(allProviders)))

            // 4. Primary Matflix TV Xtream playlist remains the active primary playlist!
            assertEquals(xtreamId, providerRepo.activeProviderId.first())

            // 5. BetterPostersRepository automatically detects BetterPosters from the newly linked Stremio account.
            val deadline = System.currentTimeMillis() + 5_000
            while (bpRepo.state.value.status != BetterPostersStatus.DETECTED && System.currentTimeMillis() < deadline) {
                delay(25)
            }
            assertEquals(BetterPostersStatus.DETECTED, bpRepo.state.value.status)
            assertTrue(bpRepo.state.value.active)
        } finally {
            repoScope.cancel()
            db.close()
            tempDir.deleteRecursively()
        }
    }
}
