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

/**
 * TMDB's recommendations (then its similar titles) for a movie, as add-on catalog entries with IMDb ids so they open
 * through the add-ons like any other. [key]: a v3 API key (sent as `api_key`) or a v4 read access token (a Bearer
 * header). The key is never logged; failures give nothing and the add-on sources are used instead.
 */
class Tmdb(private val client: AddonClient, private val key: String, private val api: String = API) {
    private val bearer = key.length > 40 // v4 tokens are long JWTs; v3 keys are 32 hex characters
    private val headers = if (bearer) mapOf("Authorization" to "Bearer $key") else emptyMap()
    private fun url(path: String, query: String = "") =
        "$api$path?" + listOfNotNull(query.ifEmpty { null }, if (bearer) null else "api_key=${AddonUrls.encode(key)}").joinToString("&")

    private suspend fun get(path: String, query: String = ""): JsonElement? = withTimeoutOrNull(FETCH_MS) {
        try { client.get(url(path, query), keepSecs = 6 * 3600, headers = headers) }
        // Only the kind of failure: a message could quote the address, and a v3 key is in it.
        catch (e: CancellationException) { throw e } catch (e: Exception) { warn("TMDB: ${(e as? AddonException)?.message ?: e::class.simpleName}"); null }
    }

    suspend fun recommendations(imdbId: String): List<JsonElement> = coroutineScope {
        val found = get("/find/${AddonUrls.encode(imdbId)}", "external_source=imdb_id").a("movie_results").firstOrNull() ?: return@coroutineScope emptyList()
        val tmdbId = found.s("id") ?: return@coroutineScope emptyList()
        val list = get("/movie/$tmdbId/recommendations").a("results").ifEmpty { get("/movie/$tmdbId/similar").a("results") }
            .filter { it.s("id") != null && it.s("title") != null }.distinctBy { it.s("id") }.take(AddonSimilar.LIMIT)
        // Each title's IMDb id (the add-ons know titles by it): one small request each, at once; titles without one are left out.
        list.map { m -> async { get("/movie/${m.s("id")}/external_ids").s("imdb_id")?.takeIf { it.startsWith("tt") }?.let { card(m, it) } } }
            .awaitAll().filterNotNull().filter { (it as JsonObject)["id"].let { v -> (v as JsonPrimitive).content != imdbId } }
    }

    companion object {
        const val API = "https://api.themoviedb.org/3"
        const val IMAGES = "https://image.tmdb.org/t/p/w342"
        const val FETCH_MS = 8_000L
        private fun JsonElement?.s(k: String) = (this as? JsonObject)?.get(k)?.let { it as? JsonPrimitive }?.contentOrNull?.takeIf { it.isNotBlank() }
        private fun JsonElement?.a(k: String) = ((this as? JsonObject)?.get(k) as? JsonArray).orEmpty()

        /** A TMDB movie as an add-on catalog entry (id, name, poster, releaseInfo, imdbRating). */
        fun card(m: JsonElement, imdbId: String): JsonElement = JsonObject(buildMap {
            put("id", JsonPrimitive(imdbId)); put("type", JsonPrimitive("movie")); put("name", JsonPrimitive(m.s("title")!!))
            m.s("poster_path")?.let { put("poster", JsonPrimitive(IMAGES + it)) }
            m.s("release_date")?.take(4)?.let { put("releaseInfo", JsonPrimitive(it)) }
            ((m as JsonObject)["vote_average"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 }?.let { put("imdbRating", JsonPrimitive(Math.round(it * 10) / 10.0)) }
        })

        /** "••••••1a2b": only the last 4 characters show. */
        fun masked(key: String) = if (key.length <= 4) "••••" else "••••••" + key.takeLast(4)
    }
}
