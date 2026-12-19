package org.imdtv.iptvtv.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import org.imdtv.iptvtv.player.SubColor
import org.imdtv.iptvtv.player.SubEdge
import org.imdtv.iptvtv.player.SubFont
import org.imdtv.iptvtv.player.SubtitleLook
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Appearance › Subtitles: the preview draws with the player's subtitle view; the bundled fonts load. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-xhdpi")
class SubtitlePreviewTest {
    val rule = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()
    @get:Rule val chain: org.junit.rules.RuleChain = org.junit.rules.RuleChain.outerRule(object : org.junit.rules.ExternalResource() {
        override fun before() {
            val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
            org.robolectric.Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(android.content.ComponentName(app, androidx.activity.ComponentActivity::class.java))
        }
    }).around(rule)

    @Test fun previewDrawsAndBundledFontsLoad() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        SubFont.entries.filter { it != SubFont.DEFAULT }.forEach { f ->
            assertNotEquals("${f.label} loads", android.graphics.Typeface.DEFAULT, org.imdtv.iptvtv.player.subtitleTypeface(ctx, f, false))
        }
        rule.setContent {
            Column(Modifier.width(600.dp)) {
                SubtitlePreview(SubtitleLook())
                SubtitlePreview(SubtitleLook(sizePct = 140, color = SubColor.YELLOW, bgPct = 0, edge = SubEdge.OUTLINE, positionPct = 20, bold = true, font = SubFont.POPPINS))
            }
        }
        rule.waitForIdle()
        val dir = System.getenv("HOME_SCREENS") ?: return
        val v = rule.activity.window.decorView
        val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(android.graphics.Canvas(b)) }
        java.io.File(dir).mkdirs()
        java.io.File(dir, "subtitle-preview.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
}
