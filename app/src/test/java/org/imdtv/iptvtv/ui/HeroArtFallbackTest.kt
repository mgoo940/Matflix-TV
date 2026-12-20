package org.imdtv.iptvtv.ui

import android.app.Application
import android.content.ComponentName
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageResult
import coil.request.SuccessResult
import org.imdtv.iptvtv.data.settings.LogoKind
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.ui.celestialq.HomeBackdrop
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.themeOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class HeroArtFallbackTest {
    val rule = createComposeRule()

    @get:Rule val chain: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        }
    }).around(rule)

    @After
    fun tearDown() {
        Coil.reset()
    }

    private fun installFakeCoil(responses: Map<String, Result<Int>>) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val interceptor = Interceptor { chain ->
            val data = chain.request.data?.toString()
            val outcome = responses[data]
            when {
                outcome == null -> ErrorResult(null, chain.request, IOException("Unexpected URL: $data"))
                outcome.isSuccess -> SuccessResult(
                    drawable = ColorDrawable(outcome.getOrThrow()),
                    request = chain.request,
                    dataSource = DataSource.MEMORY,
                )
                else -> ErrorResult(
                    drawable = null,
                    request = chain.request,
                    throwable = outcome.exceptionOrNull() ?: IOException("Image error"),
                )
            }
        }
        Coil.setImageLoader(
            ImageLoader.Builder(app)
                .components { add(interceptor) }
                .build(),
        )
    }

    @Test
    fun heroArtViewFallsBackToPlaylistPosterAndReportsErrorWhenBetterPostersImageFails() {
        val brokenBetterPoster = "https://images.btttr.cc/broken/tt0133093.jpg"
        val playlistPoster = "https://playlist.example/matrix.jpg"
        installFakeCoil(
            mapOf(
                brokenBetterPoster to Result.failure(IOException("HTTP 503")),
                playlistPoster to Result.success(Color.BLUE),
            ),
        )

        val failedUrls = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalTheme provides themeOf(ThemeId.CELESTIAL_GLASS)) {
                HeroArtView(
                    art = HeroArt(
                        key = "vod/1/$brokenBetterPoster",
                        image = brokenBetterPoster,
                        channel = null,
                        name = null,
                        title = null,
                        fallbackImage = playlistPoster,
                        onPrimaryImageError = { failedUrls += it },
                    ),
                    logoSource = listOf(LogoKind.PLAYLIST),
                )
            }
        }

        rule.waitUntil(5_000) { failedUrls.contains(brokenBetterPoster) }
        rule.waitForIdle()

        assertEquals(listOf(brokenBetterPoster), failedUrls)
        rule.onNodeWithTag("heroArtPrimary").assertDoesNotExist()
        rule.onNodeWithTag("heroArtFallback").assertIsDisplayed()
    }

    @Test
    fun heroArtViewPreservesLandscapeBackdropWithoutFallbackLayer() {
        val landscapeBackdrop = "https://tmdb.example/backdrop.jpg"
        installFakeCoil(mapOf(landscapeBackdrop to Result.success(Color.GREEN)))

        val failedUrls = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalTheme provides themeOf(ThemeId.CELESTIAL_GLASS)) {
                HeroArtView(
                    art = HeroArt(
                        key = "vod/1/$landscapeBackdrop",
                        image = landscapeBackdrop,
                        channel = null,
                        name = null,
                        title = null,
                        fallbackImage = null,
                        onPrimaryImageError = null,
                    ),
                    logoSource = listOf(LogoKind.PLAYLIST),
                )
            }
        }

        rule.waitForIdle()
        assertTrue(failedUrls.isEmpty())
        rule.onNodeWithTag("heroArtPrimary").assertIsDisplayed()
        rule.onNodeWithTag("heroArtFallback").assertDoesNotExist()
    }

    @Test
    fun celestialQHomeBackdropFallsBackToPlaylistPosterAndPreservesLandscapeBackdrop() {
        val brokenBetterPoster = "https://images.btttr.cc/broken/tt0903747.jpg"
        val playlistPoster = "https://playlist.example/breaking_bad.jpg"
        installFakeCoil(
            mapOf(
                brokenBetterPoster to Result.failure(IOException("HTTP 502")),
                playlistPoster to Result.success(Color.CYAN),
            ),
        )

        val failedUrls = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalTheme provides themeOf(ThemeId.CELESTIAL_GLASS)) {
                HomeBackdrop(
                    url = brokenBetterPoster,
                    fallbackUrl = playlistPoster,
                    onPrimaryError = { failedUrls += it },
                )
            }
        }

        rule.waitUntil(5_000) { failedUrls.contains(brokenBetterPoster) }
        rule.waitForIdle()

        assertEquals(listOf(brokenBetterPoster), failedUrls)
        rule.onNodeWithTag("qHeroPrimary").assertDoesNotExist()
        rule.onNodeWithTag("qHeroFallback").assertIsDisplayed()
    }
}
