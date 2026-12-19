package org.imdtv.iptvtv.data.sports

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** SportsHub's add-on streams: events read from sports add-ons' lists (as Nuvio Live Sports and Nebula Sports give them) and matched to a game. */
class AddonSportsTest {
    private val now = java.time.Instant.parse("2026-12-19T14:30:00Z").toEpochMilli()
    private fun ev(json: String, addon: String = "A") = AddonSports.parseEvent(addon, "tv", Json.parseToJsonElement(json), now)!!

    @Test fun eventsAsTheAddonsListThem() {
        val nuvio = ev("""{"id":"nuvio_sport_dlv_event_96de","type":"tv","name":"⏱️ Manchester City vs. Hull City","releaseInfo":"3:00 PM (Europe/London)","released":"2026-12-19T15:00:00.000Z"}""")
        assertEquals("Manchester City vs. Hull City", nuvio.name); assertEquals(java.time.Instant.parse("2026-12-19T15:00:00Z").toEpochMilli(), nuvio.start)
        assertEquals("stremio:tv/nuvio_sport_dlv_event_96de", nuvio.play)
        val live = ev("""{"id":"x","type":"tv","name":"🔴 LIVE: Sevilla vs. Racing Santander","releaseInfo":"LIVE","released":"2026-12-19T13:00:00.000Z"}""")
        assertEquals("Sevilla vs. Racing Santander", live.name); assertTrue(live.live)
        val nebula = ev("""{"id":"streamed:sportzx-50148","type":"sports","name":"Konyaspor vs Eyüpspor","releaseInfo":"2026-12-19 10:30 UTC"}""")
        assertEquals("sports", nebula.type); assertEquals(java.time.Instant.parse("2026-12-19T10:30:00Z").toEpochMilli(), nebula.start)
        assertTrue(ev("""{"id":"y","type":"sports","name":"Brentford vs Newcastle United","releaseInfo":"🔴 LIVE"}""").live)
    }

    @Test fun matchedByBothTeamsAndTheTime() {
        val league = League(Sport.FOOTBALL, "eng.1", "Premier League")
        fun side(n: String) = Side(n, n, n, n.take(3).uppercase(), null, null)
        val kick = java.time.Instant.parse("2026-12-19T15:00:00Z").toEpochMilli()
        val g = Game("1", league, "Premier League", null, kick, GameState.PRE, "", side("Manchester City"), side("Hull City"), emptyList())
        val right = AddonEvent("Nuvio Live Sports", "tv", "a", "Manchester City vs. Hull City", kick, false)
        val wrongDay = right.copy(id = "b", start = kick - 7 * 24 * 3_600_000L)
        val otherGame = right.copy(id = "c", name = "Manchester United vs Hull City")
        val oneTeam = right.copy(id = "d", name = "Manchester City Highlights")
        assertEquals(listOf("a"), AddonSports.matches(listOf(wrongDay, otherGame, oneTeam, right), g, now).map { it.id })
        // Live with no time: only while the game is on.
        val liveNoTime = right.copy(id = "e", start = null, live = true)
        assertEquals(emptyList<AddonEvent>(), AddonSports.matches(listOf(liveNoTime), g, kick - 3 * 3_600_000L))
        assertEquals(listOf("e"), AddonSports.matches(listOf(liveNoTime), g.copy(state = GameState.IN), kick + 600_000).map { it.id })
    }

    @Test fun onlyLiveAndUpcomingListsOfSportsAddons() {
        fun cat(type: String, id: String, name: String) = org.imdtv.iptvtv.data.source.StremioCatalog("k/$type/$id", type, id, name, null)
        val cats = listOf(cat("tv", "nuvio_sports_live", "🔴 Live Now"), cat("tv", "nuvio_sports_upcoming", "⏱️ Upcoming"), cat("tv", "nuvio_sports_networks", "📺 24/7 Live TV"),
            cat("tv", "nuvio_sports_replays", "⏪ Sports Replays"), cat("sports", "all", "Nebula Sports: Schedule"), cat("sports", "streamed-events-dlhd-channels", "Nebula Sports: Channels"))
        val a = org.imdtv.iptvtv.data.source.StremioAddon("https://x/manifest.json", "id", "Sports", emptyList(), listOf(Triple("stream", null, null)), allCatalogs = cats)
        assertTrue(AddonSports.isSportsAddon(a))
        assertEquals(listOf("nuvio_sports_live", "nuvio_sports_upcoming", "all"), AddonSports.eventCatalogs(a).map { it.id })
    }
}
