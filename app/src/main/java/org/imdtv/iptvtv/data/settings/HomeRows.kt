package org.imdtv.iptvtv.data.settings

import androidx.annotation.StringRes
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.imdtv.iptvtv.R

/** The Home screen's rows, in their default order. [name] is the stable id saved in the settings: never rename one. */
enum class HomeRow(@StringRes val labelRes: Int) {
    ON_NOW(R.string.home_row_on_now),
    CONTINUE(R.string.home_row_continue),
    RECENT_CHANNELS(R.string.home_row_recent),
    COMING_UP(R.string.home_row_coming_up),
    RECORDINGS(R.string.home_row_recordings),
    FAVOURITE_CHANNELS(R.string.home_row_favourites),
    NEW_MOVIES(R.string.home_row_new_movies),
    NEW_SERIES(R.string.home_row_new_series),
    /** One row per enabled add-on catalog (their order and on/off follow Settings › Addons). */
    ADDON_CATALOGS(R.string.home_row_addons),
    SPORT_ON_NOW(R.string.home_row_sport),
}

/** One Home row as the user set it (Settings › Home): its id ([HomeRow] name) and whether it shows. */
@Serializable
data class HomeRowEntry(val id: String, val on: Boolean = true)

/** Settings › General › Start screen. Existing installs keep the TV guide (see SettingsRepository.ensureStartScreen). */
enum class StartScreen(@StringRes val labelRes: Int) { HOME(R.string.set_h_start_home), GUIDE(R.string.set_h_start_guide), LAST(R.string.set_h_start_last) }

/** Settings › Home › Items per row. */
val HOME_ROW_ITEMS = listOf(10, 20, 30)

object HomeRows {
    private val json = Json { ignoreUnknownKeys = true }
    private val ser = ListSerializer(HomeRowEntry.serializer())

    /** The saved list made whole: saved rows in their saved order, unknown ones dropped, rows new to the app added in their default place. */
    fun normalized(saved: List<HomeRowEntry>): List<HomeRowEntry> {
        val ids = HomeRow.entries.map { it.name }
        val kept = saved.filter { it.id in ids }.distinctBy { it.id }.toMutableList()
        ids.forEachIndexed { i, id ->
            if (kept.none { it.id == id }) {
                // Before the first kept row that comes after it by default, else at the end.
                val after = ids.drop(i + 1).toSet()
                val at = kept.indexOfFirst { it.id in after }.takeIf { it >= 0 } ?: kept.size
                kept.add(at, HomeRowEntry(id))
            }
        }
        return kept
    }

    /** The rows to show, in order. */
    fun shown(saved: List<HomeRowEntry>): List<HomeRow> = normalized(saved).filter { it.on }.mapNotNull { e -> HomeRow.entries.find { it.name == e.id } }

    fun move(list: List<HomeRowEntry>, id: String, delta: Int): List<HomeRowEntry> {
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return list
        val j = (i + delta).coerceIn(0, list.lastIndex)
        return if (i == j) list else list.toMutableList().apply { add(j, removeAt(i)) }
    }

    fun encode(list: List<HomeRowEntry>): String = json.encodeToString(ser, list)
    fun decode(text: String?): List<HomeRowEntry> = text?.let { runCatching { json.decodeFromString(ser, it) }.getOrNull() }.orEmpty()
}
