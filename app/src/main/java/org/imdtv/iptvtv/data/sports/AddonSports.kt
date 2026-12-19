package org.imdtv.iptvtv.data.sports

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.imdtv.iptvtv.data.addons.AddonClient
import org.imdtv.iptvtv.data.source.StremioAddon
import org.imdtv.iptvtv.data.source.StremioCatalog
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * A live or upcoming event a sports add-on (Settings › Addons) lists: "Brentford vs Newcastle United", when it starts (null =
 * not said) and whether it is on now. Its streams are the add-on's own for [type]/[id] (the app's stream list plays them).
 */
data class AddonEvent(val addon: String, val type: String, val id: String, val name: String, val start: Long?, val live: Boolean) {
    /** The address the app's stream list asks the add-ons with. */
    val play get() = "${org.imdtv.iptvtv.data.source.STREMIO_PLAY}$type/$id"
}

/**
 * SportsHub's second place to look, beside the TV guide (which this never touches): the live and upcoming lists of the sports
 * add-ons installed in Settings › Addons (any add-on with streams and a non-film catalog named Live / Upcoming / Schedule). The
 * lists are read at most every [keepMs] and matched to a game by its teams and kick-off.
 */
class AddonSports(private val client: AddonClient, private val addons: suspend () -> List<StremioAddon>, private val keepMs: Long = 3 * 60_000L,
                  private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Mutex()
    private var events: List<AddonEvent> = emptyList()
    private var readAt = 0L
    private var readFrom: Set<String> = emptySet()

    /** Every event the sports add-ons list now (from memory when read less than [keepMs] ago with the same add-ons). */
    suspend fun events(): List<AddonEvent> = lock.withLock {
        val list = addons().filter(::isSportsAddon)
        val keys = list.map { it.manifestUrl }.toSet()
        if (clock() - readAt < keepMs && keys == readFrom) return events
        events = coroutineScope {
            list.flatMap { a -> eventCatalogs(a).map { c -> a to c } }.map { (a, c) ->
                async {
                    withTimeoutOrNull(15_000) {
                        runCatching { client.catalog(a, c).mapNotNull { parseEvent(a.name, c.type, it, clock()) } }
                            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
                    }.orEmpty()
                }
            }.awaitAll().flatten().distinctBy { it.addon + "|" + it.id }
        }
        readAt = clock(); readFrom = keys
        events
    }

    /** The events showing [g] (team games: both teams named; kick-off within half an hour, or on now while the game is). */
    suspend fun streamsFor(g: Game): List<AddonEvent> = matches(events(), g, clock())

    companion object {
        /** An add-on with streams and at least one catalog that isn't films or series (sports add-ons use "tv", "sports", "channel"…). */
        fun isSportsAddon(a: StremioAddon) = a.hasResource("stream") && a.allCatalogs.any { it.kind == null }

        /** Its live and upcoming lists: not channels, 24/7, replays or highlights; browsable with no extra. */
        fun eventCatalogs(a: StremioAddon): List<StremioCatalog> = a.allCatalogs.filter { c ->
            val t = (c.id + " " + c.name).lowercase()
            c.kind == null && c.browse && listOf("live", "upcoming", "schedule", "today").any { it in t } || c.kind == null && c.browse && c.id == "all"
        }.filter { c -> val t = (c.id + " " + c.name).lowercase(); listOf("replay", "channel", "24/7", "network", "highlight", "clown").none { it in t } }

        private fun JsonElement.s(k: String) = ((this as? JsonObject)?.get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        private val PREFIX = Regex("^[^\\p{L}\\p{N}]*(live( now)?\\s*[:\\-–]\\s*)?", RegexOption.IGNORE_CASE)
        private val NEBULA_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

        /** One catalog entry as an event: its name without the "🔴 LIVE:" / "⏱️" marks, its start and whether it is live. */
        fun parseEvent(addon: String, type: String, m: JsonElement, now: Long): AddonEvent? {
            val id = m.s("id") ?: return null
            val raw = m.s("name") ?: return null
            val info = m.s("releaseInfo").orEmpty()
            val live = raw.contains("LIVE", ignoreCase = true) && raw.indexOf("LIVE", ignoreCase = true) < 6 || info.contains("live", ignoreCase = true)
            val start = m.s("released")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                ?: Regex("(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2})\\s*UTC").find(info)?.let { runCatching { LocalDateTime.parse(it.groupValues[1], NEBULA_TIME).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull() }
            val name = raw.replace(PREFIX, "").trim().ifEmpty { raw }
            return AddonEvent(addon, m.s("type") ?: type, id, name, start, live)
        }

        /** [events] showing [g]: both teams named (as the TV guide's match), and at the same time. Best first: live, then the closest start. */
        fun matches(events: List<AddonEvent>, g: Game, now: Long): List<AddonEvent> {
            if (g.race != null) return emptyList() // races, golf, tennis draws: team games only for now
            val gameOn = g.state == GameState.IN || now in g.start - 15 * 60_000L..g.start + 3 * 3_600_000L
            return events.filter { e ->
                val strength = gameMatch(e.name, g.home, g.away) ?: return@filter false
                strength == 0 && when { // as a fixture ("A vs B"): an add-on lists one event per name
                    e.start != null -> kotlin.math.abs(e.start - g.start) <= 30 * 60_000L
                    e.live -> gameOn
                    else -> false
                }
            }.sortedWith(compareBy({ !it.live }, { kotlin.math.abs((it.start ?: g.start) - g.start) }))
        }
    }
}
