package org.imdtv.iptvtv.data.addons

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** TMDB recommendations become add-on entries with IMDb ids; a v3 key goes in the query, a v4 token in a Bearer header. */
class TmdbTest {
    private fun server(seen: MutableList<RecordedRequest>, recs: String = """{"results":[{"id":2,"title":"Two","poster_path":"/p2.jpg","release_date":"1999-03-31","vote_average":8.24},{"id":3,"title":"Three"}]}""") =
        MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    seen += request
                    val p = request.requestUrl!!.encodedPath
                    val body = when {
                        p.startsWith("/find/tt0") -> """{"movie_results":[{"id":1}]}"""
                        p == "/movie/1/recommendations" -> recs
                        p == "/movie/1/similar" -> """{"results":[{"id":4,"title":"Four"}]}"""
                        p == "/movie/2/external_ids" -> """{"imdb_id":"tt2"}"""
                        p == "/movie/4/external_ids" -> """{"imdb_id":"tt4"}"""
                        p == "/movie/3/external_ids" -> """{"imdb_id":null}"""
                        else -> return MockResponse().setResponseCode(404)
                    }
                    return MockResponse().setBody(body)
                }
            }
            start()
        }

    private fun tmdb(s: MockWebServer, key: String) = Tmdb(AddonClient(OkHttpClient(), null, Json), key, s.url("").toString().trimEnd('/'))

    @Test fun recommendationsWithImdbIds() = runBlocking {
        val seen = mutableListOf<RecordedRequest>()
        val s = server(seen)
        val r = tmdb(s, "0123456789abcdef0123456789abcdef").recommendations("tt0")
        assertEquals(1, r.size) // "Three" has no IMDb id
        val m = r[0] as JsonObject
        assertEquals("tt2", (m["id"] as JsonPrimitive).content)
        assertEquals("https://image.tmdb.org/t/p/w342/p2.jpg", (m["poster"] as JsonPrimitive).content)
        assertEquals("1999", (m["releaseInfo"] as JsonPrimitive).content)
        assertEquals(8.2, (m["imdbRating"] as JsonPrimitive).content.toDouble(), 0.0)
        assertTrue(seen.all { it.requestUrl!!.queryParameter("api_key") == "0123456789abcdef0123456789abcdef" && it.getHeader("Authorization") == null })
        s.shutdown()
    }

    @Test fun noRecommendationsFallsBackToSimilarAndATokenGoesInAHeader() = runBlocking {
        val seen = mutableListOf<RecordedRequest>()
        val s = server(seen, recs = """{"results":[]}""")
        val token = "eyJ" + "a".repeat(60)
        val r = tmdb(s, token).recommendations("tt0")
        assertEquals("tt4", ((r.single() as JsonObject)["id"] as JsonPrimitive).content)
        assertTrue(seen.all { it.getHeader("Authorization") == "Bearer $token" && it.requestUrl!!.queryParameter("api_key") == null })
        s.shutdown()
    }

    @Test fun aKeyIsShownMasked() {
        assertEquals("••••••cdef", Tmdb.masked("0123456789abcdef0123456789abcdef"))
    }
}
