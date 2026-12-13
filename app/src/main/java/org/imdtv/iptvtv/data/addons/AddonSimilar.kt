package org.imdtv.iptvtv.data.addons

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.imdtv.iptvtv.data.source.StremioAddon
import org.imdtv.iptvtv.data.source.StremioCatalog

/**
 * "More like this" for an add-on movie, from the first source that gives anything:
 * 1. [Source.META]: the movie's own details list them (`similar` / `recommendations` / `suggestions`, or links in a
 *    Similar / Recommended category pointing at other titles);
 * 2. [Source.CATALOG]: an add-on catalog named for it (similar, recommended, related) that takes the movie's id as an extra;
 * 3. [Source.GENRES]: the installed movie catalogs filtered by the movie's genres, ranked by genres shared, then a close
 *    year, then popularity (the catalog's own order).
 * Duplicates and the movie itself are left out; at most [LIMIT] titles. Each fetch has [FETCH_MS]; failures give nothing.
 */
class AddonSimilar(private val client: AddonClient) {
    enum class Source { TMDB, META, CATALOG, GENRES, NONE }
    data class Result(val metas: List<JsonElement>, val source: Source)

    /** [tmdbKey]: when set (Settings › Movies & Series), TMDB's recommendations for an IMDb id come first. */
    suspend fun find(addons: List<StremioAddon>, id: String, meta: JsonElement?, tmdbKey: String = ""): Result {
        if (tmdbKey.isNotBlank() && id.startsWith("tt")) Tmdb(client, tmdbKey.trim()).recommendations(id).takeIf { it.isNotEmpty() }?.let { return Result(it, Source.TMDB) }
        fromMeta(meta, id).takeIf { it.isNotEmpty() }?.let { return Result(it, Source.META) }
        fromCatalogs(addons, id).takeIf { it.isNotEmpty() }?.let { return Result(it, Source.CATALOG) }
        val genres = genresOf(meta)
        val byGenre = if (genres.isEmpty()) emptyList() else fromGenres(addons, id, genres, yearOf(meta))
        return if (byGenre.isEmpty()) Result(emptyList(), Source.NONE) else Result(byGenre, Source.GENRES)
    }

    private suspend fun fromCatalogs(addons: List<StremioAddon>, id: String): List<JsonElement> = coroutineScope {
        addons.flatMap { a -> a.allCatalogs.filter { it.type == "movie" && similarCatalog(it) != null }.map { a to it } }.take(3).map { (a, c) ->
            async { page(a, c, AddonUrls.extra(similarCatalog(c)!! to id)) }
        }.awaitAll().flatten().let { clean(it, id) }
    }

    private suspend fun fromGenres(addons: List<StremioAddon>, id: String, genres: List<String>, year: Int?): List<JsonElement> = coroutineScope {
        // Per genre, the first two catalogs offering it (manifest order: an add-on's main one, usually Popular, first).
        val asks = genres.take(MAX_GENRES).flatMap { g ->
            addons.flatMap { a -> a.allCatalogs.filter { it.type == "movie" }.mapNotNull { c -> c.genres.firstOrNull { it.equals(g, true) }?.let { Triple(a, c, it) } } }.take(2)
        }
        val pages = asks.map { (a, c, g) -> async { page(a, c, AddonUrls.extra("genre" to g)) } }.awaitAll()
        rank(pages, id, genres, year)
    }

    private suspend fun page(a: StremioAddon, c: StremioCatalog, extra: String?): List<JsonElement> = withTimeoutOrNull(FETCH_MS) {
        try { (client.get(a.url("catalog", c.type, c.id, extra)) as? JsonObject)?.get("metas").let { it as? JsonArray }.orEmpty() }
        catch (e: CancellationException) { throw e } catch (e: Exception) { warn("${a.name}: similar failed (${e.message})"); emptyList() }
    }.orEmpty()

    companion object {
        const val LIMIT = 20
        const val MAX_GENRES = 3
        const val FETCH_MS = 8_000L
        private val SIMILAR = Regex("similar|recommend|related|more.?like|suggest", RegexOption.IGNORE_CASE)
        private val DETAIL = Regex("^stremio:///detail/movie/([^/?#]+)")

        private fun JsonElement?.s(k: String) = (this as? JsonObject)?.get(k)?.let { it as? JsonPrimitive }?.contentOrNull?.takeIf { it.isNotBlank() }
        private fun JsonElement?.a(k: String) = ((this as? JsonObject)?.get(k) as? JsonArray).orEmpty()
        private fun idOf(m: JsonElement) = m.s("id") ?: m.s("imdb_id")

        /** The extra a "similar" catalog takes the movie's id in (not genre, search or skip); null if [c] isn't one. */
        fun similarCatalog(c: StremioCatalog): String? =
            if (!SIMILAR.containsMatchIn(c.id) && !SIMILAR.containsMatchIn(c.name)) null
            else c.extras.firstOrNull { it !in setOf("genre", "search", "skip") }

        /** Titles the details list themselves: preview objects (or bare ids) in similar arrays, or Similar links to other titles. */
        fun fromMeta(meta: JsonElement?, id: String): List<JsonElement> {
            val arrays = listOf("similar", "recommendations", "suggestions").flatMap { k -> meta.a(k) }.mapNotNull { e ->
                when (e) {
                    is JsonPrimitive -> e.contentOrNull?.let { JsonObject(mapOf("id" to JsonPrimitive(it), "name" to JsonPrimitive(it))) }
                    is JsonObject -> e.takeIf { idOf(it) != null && it.s("name") != null }
                    else -> null
                }
            }
            val links = meta.a("links").filter { SIMILAR.containsMatchIn(it.s("category").orEmpty()) }.mapNotNull { l ->
                val target = DETAIL.find(l.s("url").orEmpty())?.groupValues?.get(1) ?: return@mapNotNull null
                JsonObject(mapOf("id" to JsonPrimitive(target), "name" to JsonPrimitive(l.s("name") ?: target)))
            }
            return clean(arrays + links, id)
        }

        fun genresOf(meta: JsonElement?): List<String> =
            (meta.a("genres").ifEmpty { meta.a("genre") }).mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.isNotBlank() } }.distinctBy { it.lowercase() }

        fun yearOf(m: JsonElement?) = (m.s("releaseInfo") ?: m.s("year"))?.take(4)?.toIntOrNull()

        private fun clean(metas: List<JsonElement>, id: String) =
            metas.filter { m -> idOf(m).let { it != null && it != id } && m.s("name") != null }.distinctBy { idOf(it) }.take(LIMIT)

        /**
         * [pages] are genre catalog pages in the order asked. A title scores the genres it shares with the movie (its own
         * genres when the catalog lists them, else how many genre pages it came up in), then the closeness of its year
         * (in 5-year steps), then its best place in a page (the catalog's popularity), then its rating.
         */
        fun rank(pages: List<List<JsonElement>>, id: String, genres: List<String>, year: Int?): List<JsonElement> {
            val want = genres.map { it.lowercase() }.toSet()
            class Hit(val meta: JsonElement, var pages: Int, var place: Int)
            val hits = LinkedHashMap<String, Hit>()
            for (page in pages) page.forEachIndexed { i, m ->
                val mid = idOf(m) ?: return@forEachIndexed
                if (mid == id || m.s("name") == null || (m.s("type") ?: "movie") != "movie") return@forEachIndexed
                val h = hits.getOrPut(mid) { Hit(m, 0, i) }
                h.pages++; h.place = minOf(h.place, i)
            }
            fun shared(h: Hit): Int = genresOf(h.meta).count { it.lowercase() in want }.takeIf { it > 0 } ?: h.pages
            fun yearGap(h: Hit) = if (year == null) 0 else yearOf(h.meta)?.let { kotlin.math.abs(it - year) / 5 } ?: 4
            fun rating(h: Hit) = ((h.meta as? JsonObject)?.get("imdbRating") as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() } ?: 0.0
            return hits.values.sortedWith(compareByDescending<Hit> { shared(it) }.thenBy { yearGap(it) }.thenBy { it.place }.thenByDescending { rating(it) })
                .map { it.meta }.take(LIMIT)
        }
    }
}
