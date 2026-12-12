package org.imdtv.iptvtv.data.addons

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.imdtv.iptvtv.data.source.StremioCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AddonSimilarTest {
    private fun m(s: String): JsonElement = Json.parseToJsonElement(s)
    private fun ids(l: List<JsonElement>) = l.map { ((it as JsonObject)["id"] as JsonPrimitive).content }
    private fun movie(id: String, year: Int, vararg genres: String) =
        m("""{"id":"$id","name":"$id","type":"movie","releaseInfo":"$year","genres":[${genres.joinToString { "\"$it\"" }}]}""")

    @Test fun genresSharedComeFirstThenYearThenPlace() {
        val drama = listOf(movie("tt1", 2026, "Drama"), movie("tt0", 2000, "Drama", "Crime"), movie("tt2", 1999, "Drama", "Crime"), movie("tt3", 1960, "Drama", "Crime"))
        val crime = listOf(movie("tt2", 1999, "Drama", "Crime"), movie("tt4", 2001, "Crime"))
        val r = AddonSimilar.rank(listOf(drama, crime), "tt0", listOf("Drama", "Crime"), 2000)
        // tt0 is the movie itself; tt2 and tt3 share both genres (tt2 the closer year); then tt4 (2001) before tt1 (2026).
        assertEquals(listOf("tt2", "tt3", "tt4", "tt1"), ids(r))
    }

    @Test fun withoutTheirOwnGenresPagesFoundInCount() {
        val a = m("""{"id":"a","name":"A"}"""); val b = m("""{"id":"b","name":"B"}""")
        assertEquals(listOf("b", "a"), ids(AddonSimilar.rank(listOf(listOf(a, b), listOf(b)), "x", listOf("Action", "Drama"), null)))
    }

    @Test fun theMetaCanListThemItself() {
        val meta = m("""{"id":"tt0","genres":["Drama"],"similar":[{"id":"tt5","name":"Five"},"tt6",{"id":"tt0","name":"Self"}],
            "links":[{"name":"Seven","category":"Similar","url":"stremio:///detail/movie/tt7"},{"name":"Drama","category":"Genres","url":"stremio:///discover/x"}]}""")
        assertEquals(listOf("tt5", "tt6", "tt7"), ids(AddonSimilar.fromMeta(meta, "tt0")))
        assertEquals(listOf("Drama"), AddonSimilar.genresOf(meta))
    }

    @Test fun aSimilarCatalogTakesTheIdInItsOwnExtra() {
        fun cat(id: String, vararg extras: String) = StremioCatalog("k", "movie", id, id, null, extras = extras.toList())
        assertEquals("ids", AddonSimilar.similarCatalog(cat("tmdb.similar", "ids", "skip")))
        assertNull(AddonSimilar.similarCatalog(cat("top", "genre", "skip")))
        assertNull(AddonSimilar.similarCatalog(cat("recommended", "genre", "skip")))
    }
}
