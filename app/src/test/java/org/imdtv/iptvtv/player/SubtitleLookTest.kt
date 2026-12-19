package org.imdtv.iptvtv.player

import androidx.media3.exoplayer.Renderer
import org.junit.Assert.assertEquals
import org.junit.Test

/** Appearance › Subtitles: the delay shifts the text renderer's clock both ways; size, position and labels. */
class SubtitleLookTest {
    @Test fun delayShiftsWhatTheTextRendererIsToldBothWays() {
        val seen = mutableListOf<Pair<String, Long>>()
        val fake = java.lang.reflect.Proxy.newProxyInstance(Renderer::class.java.classLoader, arrayOf(Renderer::class.java)) { _, m, args ->
            if (m.name == "render" || m.name == "resetPosition") seen += m.name to (args[0] as Long)
            when (m.returnType) { java.lang.Boolean.TYPE -> false; Integer.TYPE -> 0; java.lang.Long.TYPE -> 0L; else -> null }
        } as Renderer
        var delay = 1_500L
        val r = DelayedTextRenderer(fake) { delay }
        r.render(10_000_000, 0) // 10 s with subtitles 1.5 s later: the text renderer is at 8.5 s
        delay = -2_000
        r.render(10_000_000, 0) // 2 s earlier: 12 s
        r.resetPosition(5_000_000)
        delay = 20_000
        r.render(1_000_000, 0) // never before the start
        assertEquals(listOf("render" to 8_500_000L, "render" to 12_000_000L, "resetPosition" to 7_000_000L, "render" to 0L), seen)
    }

    @Test fun labelsSizeAndPosition() {
        assertEquals("0.0s", delayLabel(0)); assertEquals("+1.5s", delayLabel(1500)); assertEquals("-0.3s", delayLabel(-300))
        assertEquals(.08f, subtitleBottom(SubtitleLook(positionPct = 8), lifted = false), 1e-6f)
        assertEquals("above the controls while they show", .34f, subtitleBottom(SubtitleLook(positionPct = 8), lifted = true), 1e-6f)
        assertEquals(.40f, subtitleBottom(SubtitleLook(positionPct = 40), lifted = true), 1e-6f)
        // 150% on a 1080-line picture: half as big again as Media3's usual size.
        assertEquals(1080 * .0533f * 1.5f, subtitleTextPx(150, 1080), .01f)
    }
}
