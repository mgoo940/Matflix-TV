package org.imdtv.iptvtv.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.imdtv.iptvtv.data.settings.ThemeId
import org.imdtv.iptvtv.data.settings.ThemeColour
import org.imdtv.iptvtv.data.settings.themeIdOf

class ThemesTest {
    @Test fun oldNamesReadAsCelestialGlass() {
        listOf("SKY_GLASS", "MIDNIGHT", "PLEZY", "CUSTOM", "nonsense", null)
            .forEach { assertEquals(it, ThemeId.CELESTIAL_GLASS, themeIdOf(it)) }
    }

    /** Liquid Glass, Xcube 360 and Gamestation were removed: a box set to one opens in Celestial Glass. */
    @Test fun removedThemesReadAsCelestialGlass() = listOf("LIQUID_GLASS", "XCUBE_180", "GAMESTATION", "TELETEXT")
        .forEach { assertEquals(it, ThemeId.CELESTIAL_GLASS, themeIdOf(it)) }

    @Test fun theThemesThisBuildHas() = assertEquals(listOf(ThemeId.CELESTIAL_GLASS, ThemeId.CELESTIAL_Q, ThemeId.CELESTIAL_PLUS, ThemeId.CELESTIAL_RETRO, ThemeId.TV_FRIEND), ThemeId.entries.toList())

    /** The default colour keeps Celestial Glass exactly as it was signed off. */
    @Test fun defaultColourKeepsGlass() = assertEquals(colorsOf(ThemeId.CELESTIAL_GLASS), colorsOf(ThemeId.CELESTIAL_GLASS, ThemeColour.DEFAULT))

    @Test fun colourChangesGlassBackground() {
        // Custom with no colours typed is the theme's own (#92).
        ThemeColour.entries.drop(1).filter { it != ThemeColour.CUSTOM }.forEach { c -> assertTrue(c.name, colorsOf(ThemeId.CELESTIAL_GLASS, c).bg != colorsOf(ThemeId.CELESTIAL_GLASS).bg) }
    }

    @Test fun colourIgnoredByOtherThemes() = assertEquals(colorsOf(ThemeId.CELESTIAL_PLUS), colorsOf(ThemeId.CELESTIAL_PLUS, ThemeColour.RED))

    /** Theme mode › Dark: every colour's background is darker than its light version. */
    @Test fun darkIsDarkerForEveryColour() {
        fun sum(c: ThemeColors) = c.bg.sumOf { (it.red + it.green + it.blue).toDouble() }
        for (id in listOf(ThemeId.CELESTIAL_GLASS, ThemeId.TV_FRIEND)) ThemeColour.entries.forEach { c ->
            assertTrue("$id $c", sum(colorsOf(id, c, dark = true)) < sum(colorsOf(id, c)))
            assertTrue("$id $c", colorsOf(id, c, dark = true).bg.all { it.alpha == 1f })
        }
    }

    /** dark = false is today's output exactly (default argument and explicit false). */
    @Test fun lightIsUnchanged() {
        assertEquals(colorsOf(ThemeId.CELESTIAL_GLASS), colorsOf(ThemeId.CELESTIAL_GLASS, ThemeColour.DEFAULT, dark = false))
        ThemeId.entries.forEach { id -> ThemeColour.entries.forEach { c -> assertEquals("$id $c", colorsOf(id, c), colorsOf(id, c, false)) } }
        assertEquals(androidx.compose.ui.graphics.Color(0xFF0A1753), colorsOf(ThemeId.CELESTIAL_GLASS).bg[0])
    }

    @Test fun darkIgnoredByOtherThemes() = listOf(ThemeId.CELESTIAL_PLUS, ThemeId.CELESTIAL_RETRO)
        .forEach { assertEquals(it.name, colorsOf(it, ThemeColour.RED), colorsOf(it, ThemeColour.RED, dark = true)) }

    /** TV Friend's default is Celestial Glass's blue, and it follows the colour picked. */
    @Test fun tvFriendFollowsCelestialColours() {
        assertEquals(colorsOf(ThemeId.CELESTIAL_GLASS).onFocus, colorsOf(ThemeId.TV_FRIEND).onFocus)
        assertTrue(colorsOf(ThemeId.TV_FRIEND, ThemeColour.RED).bg[0] != colorsOf(ThemeId.TV_FRIEND).bg[0])
    }

    @Test fun everyThemeHasColours() {
        ThemeId.entries.forEach { assertTrue(it.name, colorsOf(it).bg.size >= 2) }
    }

    @Test fun interForGlassTvFriendAndCelestialQ() = assertEquals(
        setOf(ThemeId.CELESTIAL_GLASS, ThemeId.TV_FRIEND, ThemeId.CELESTIAL_Q), ThemeId.entries.filter { themeFont(it) == Inter }.toSet())
}
