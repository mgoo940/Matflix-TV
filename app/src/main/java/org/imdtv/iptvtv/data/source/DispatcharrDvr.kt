package org.imdtv.iptvtv.data.source

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.imdtv.iptvtv.R
import java.time.Instant
import java.time.OffsetDateTime

/** What a Dispatcharr user may do with recordings: Dispatcharr's "DVR access" (admins always manage). */
enum class DvrAccess { MANAGE, VIEW, NONE }

/** One recording on the Dispatcharr server, as its API lists it. [status]: scheduled, recording, completed, interrupted, stopped, error… */
data class ServerRecording(
    val id: Long, val channelId: Long, val start: Long, val end: Long, val status: String,
    val title: String?, val description: String?, val programmeStart: Long?, val seriesRule: Boolean,
    /** A live pause recording (Save live pause to: Dispatcharr): the box that made it, by [DispatcharrDvr.PAUSE_KEY]. Never listed. */
    val pauseOf: String? = null,
)

/**
 * Dispatcharr's recording (DVR) API, signed in with an API key (`X-API-Key`). The server records, keeps and deletes the
 * files; the box asks it to and plays them from `/api/channels/recordings/<id>/file/`. Its channel ids are the Xtream
 * stream ids the playlist already has. The key is never logged or put in a URL.
 */
class DispatcharrDvr(private val http: OkHttpClient, private val json: Json) {

    /** The key's user and what Dispatcharr lets it do with recordings. Throws [DispatcharrException] (wrong key, blocked, …). */
    suspend fun access(base: String, key: String): DvrAccess = withContext(Dispatchers.IO) {
        accessOf(call(get(base, key, "/api/accounts/users/me/")).obj())
    }

    suspend fun list(base: String, key: String): List<ServerRecording> = withContext(Dispatchers.IO) {
        parseList(call(get(base, key, "/api/channels/recordings/")))
    }

    /**
     * Records [channelId] from [start] to [end] (ms), the programme's own times: the server adds its own "start early /
     * end late" minutes (it does for anything sent with a "program"), and a start already passed records from now.
     * Returns the server's id.
     */
    suspend fun create(base: String, key: String, channelId: Long, start: Long, end: Long, title: String, description: String?,
                       programmeStart: Long?, programmeEnd: Long?): Long = withContext(Dispatchers.IO) {
        val program = buildMap<String, JsonElement> {
            put("title", JsonPrimitive(title))
            description?.let { put("description", JsonPrimitive(it)) }
            if (programmeStart != null && programmeEnd != null) { put("start_time", JsonPrimitive(iso(programmeStart))); put("end_time", JsonPrimitive(iso(programmeEnd))) }
        }
        val body = JsonObject(mapOf(
            "channel" to JsonPrimitive(channelId.toString()),
            "start_time" to JsonPrimitive(iso(start)), "end_time" to JsonPrimitive(iso(end)),
            "custom_properties" to JsonObject(mapOf("program" to JsonObject(program)))))
        call(send(base, key, "/api/channels/recordings/", "POST", body)).obj()["id"]?.jsonPrimitive?.longOrNull
            ?: throw DispatcharrException("no id", R.string.set_b_dp_not_dispatcharr)
    }

    /**
     * Live pause: records [channelId] from now until [end] (ms), with no programme (so no "start early / end late") and marked
     * with this box's [device] tag, so it stays out of Recordings and this box can clear it up. A start already passed makes the
     * server start it at once. Returns the server's id.
     */
    suspend fun createPause(base: String, key: String, channelId: Long, end: Long, device: String, now: Long = System.currentTimeMillis()): Long = withContext(Dispatchers.IO) {
        val body = JsonObject(mapOf(
            "channel" to JsonPrimitive(channelId.toString()),
            "start_time" to JsonPrimitive(iso(now - 30_000)), "end_time" to JsonPrimitive(iso(end)),
            "custom_properties" to JsonObject(mapOf(PAUSE_KEY to JsonPrimitive(device)))))
        call(send(base, key, "/api/channels/recordings/", "POST", body)).obj()["id"]?.jsonPrimitive?.longOrNull
            ?: throw DispatcharrException("no id", R.string.set_b_dp_not_dispatcharr)
    }

    /** Moves a running recording's end [minutes] later without a break in it. */
    suspend fun extend(base: String, key: String, id: Long, minutes: Int) = withContext(Dispatchers.IO) {
        call(send(base, key, "/api/channels/recordings/$id/extend/", "POST", JsonObject(mapOf("extra_minutes" to JsonPrimitive(minutes))))); Unit
    }

    /** Cancels a scheduled one, or deletes a finished one with its file (the server removes it). */
    suspend fun delete(base: String, key: String, id: Long) = withContext(Dispatchers.IO) {
        call(Request.Builder().url(url(base, "/api/channels/recordings/$id/")).delete().auth(key), allow404 = true); Unit
    }

    /** Stops a running one early; the server keeps what it recorded. */
    suspend fun stop(base: String, key: String, id: Long) = withContext(Dispatchers.IO) {
        call(send(base, key, "/api/channels/recordings/$id/stop/", "POST", JsonObject(emptyMap()))); Unit
    }

    /**
     * Record series on the server: a rule for [title] on the channel's guide id (all or new episodes), pinned to [channelId],
     * then evaluated so its showings are scheduled now. The guide id is Dispatcharr's own (the Xtream feed gives only a number).
     */
    suspend fun recordSeries(base: String, key: String, channelId: Long, title: String, newOnly: Boolean) = withContext(Dispatchers.IO) {
        val ch = call(get(base, key, "/api/channels/channels/$channelId/")).obj()
        val epgId = ch["epg_data_id"]?.jsonPrimitive?.longOrNull ?: throw DispatcharrException("no guide", R.string.vod_rec_srv_no_guide)
        val epg = call(get(base, key, "/api/epg/epgdata/$epgId/")).obj()
        val tvgId = epg["tvg_id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: throw DispatcharrException("no tvg id", R.string.vod_rec_srv_no_guide)
        val rule = buildMap<String, JsonElement> {
            put("tvg_id", JsonPrimitive(tvgId)); put("mode", JsonPrimitive(if (newOnly) "new" else "all"))
            put("title", JsonPrimitive(title)); put("title_mode", JsonPrimitive("exact")); put("channel_id", JsonPrimitive(channelId))
            epg["epg_source"]?.jsonPrimitive?.longOrNull?.let { put("epg_source_id", JsonPrimitive(it)) }
        }
        call(send(base, key, "/api/channels/series-rules/", "POST", JsonObject(rule)))
        call(send(base, key, "/api/channels/series-rules/evaluate/", "POST", JsonObject(mapOf("tvg_id" to JsonPrimitive(tvgId)))))
        Unit
    }

    private fun get(base: String, key: String, path: String) = Request.Builder().url(url(base, path)).get().auth(key)
    private fun send(base: String, key: String, path: String, method: String, body: JsonObject) =
        Request.Builder().url(url(base, path)).method(method, body.toString().toRequestBody("application/json".toMediaType())).auth(key)
    private fun Request.Builder.auth(key: String) = header("X-API-Key", key.trim()).header("Accept", "application/json")

    private fun call(r: Request.Builder, allow404: Boolean = false): JsonElement =
        http.newCall(r.build()).execute().use { resp ->
            when (resp.code) {
                in 200..299 -> Unit
                404 -> if (allow404) return JsonObject(emptyMap()) else throw DispatcharrException("HTTP 404", R.string.vod_rec_srv_gone)
                401 -> throw DispatcharrException("HTTP 401", R.string.vod_rec_srv_bad_key)
                403 -> throw DispatcharrException("HTTP 403", R.string.vod_rec_srv_not_allowed)
                400 -> throw DispatcharrException("HTTP 400", R.string.vod_rec_srv_refused, listOf(reason(resp.body?.string())))
                429 -> throw DispatcharrException("HTTP 429", R.string.set_b_dp_rate_limited)
                else -> throw DispatcharrException("HTTP ${resp.code}", R.string.set_b_dp_failed, listOf(resp.code))
            }
            val text = resp.body?.string().orEmpty()
            if (text.isBlank()) JsonObject(emptyMap())
            else runCatching { json.parseToJsonElement(text) }.getOrNull() ?: throw DispatcharrException("not JSON", R.string.set_b_dp_not_dispatcharr)
        }

    /** The server's words for a refusal ("End time must be in the future."), short. */
    private fun reason(body: String?): String {
        val e = runCatching { json.parseToJsonElement(body.orEmpty()) }.getOrNull()
        fun first(x: JsonElement?): String? = when (x) {
            is JsonPrimitive -> x.contentOrNull
            is JsonArray -> x.firstNotNullOfOrNull { first(it) }
            is JsonObject -> (x["error"] ?: x["detail"] ?: x["non_field_errors"])?.let(::first) ?: x.values.firstNotNullOfOrNull { first(it) }
            else -> null
        }
        return first(e)?.take(120) ?: "?"
    }

    private fun JsonElement.obj() = this as? JsonObject ?: throw DispatcharrException("not an object", R.string.set_b_dp_not_dispatcharr)

    companion object {
        fun url(base: String, path: String): String = base.trimEnd('/') + path

        /** Where the box plays server recording [id] from (with the key in X-API-Key). */
        fun fileUrl(base: String, id: Long) = url(base, "/api/channels/recordings/$id/file/")

        /** A recording still being made, as the server serves it: an HLS playlist that grows (every segment kept), so it seeks. */
        fun hlsUrl(base: String, id: Long) = url(base, "/api/channels/recordings/$id/hls/index.m3u8")

        /** The mark a live pause recording carries in custom_properties (its value: the box's tag). */
        const val PAUSE_KEY = "imdtv_live_pause"

        /** A server recording's file address (the player then needs the key, and it isn't a provider stream). */
        fun isFileUrl(u: String) = u.toHttpUrlOrNull()?.encodedPath?.let { FILE_PATH.containsMatchIn(it) } == true
        private val FILE_PATH = Regex("/api/channels/recordings/\\d+/file/?$")

        fun iso(ms: Long): String = Instant.ofEpochMilli(ms).toString()
        fun parseTime(s: String?): Long? = s?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }

        /** users/me: admins (user_level 10+) manage; streamers (0) have none; others by custom_properties.dvr_access (default view). */
        fun accessOf(me: JsonObject): DvrAccess {
            val level = me["user_level"]?.jsonPrimitive?.intOrNull ?: 0
            if (level >= 10) return DvrAccess.MANAGE
            if (level < 1) return DvrAccess.NONE
            return when ((me["custom_properties"] as? JsonObject)?.get("dvr_access")?.jsonPrimitive?.contentOrNull) {
                "manage" -> DvrAccess.MANAGE
                "none" -> DvrAccess.NONE
                else -> DvrAccess.VIEW
            }
        }

        fun parseList(e: JsonElement): List<ServerRecording> {
            val rows = (e as? JsonArray) ?: ((e as? JsonObject)?.get("results") as? JsonArray) ?: return emptyList()
            return rows.mapNotNull { r ->
                val o = r as? JsonObject ?: return@mapNotNull null
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                val ch = o["channel"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: return@mapNotNull null
                val start = parseTime(o["start_time"]?.jsonPrimitive?.contentOrNull) ?: return@mapNotNull null
                val end = parseTime(o["end_time"]?.jsonPrimitive?.contentOrNull) ?: return@mapNotNull null
                val cp = o["custom_properties"] as? JsonObject
                val prog = cp?.get("program") as? JsonObject
                fun str(x: JsonObject?, k: String) = (x?.get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                val sub = str(prog, "sub_title")
                ServerRecording(
                    id, ch, start, end, str(cp, "status") ?: "scheduled",
                    title = str(prog, "title")?.let { t -> sub?.let { "$t — $it" } ?: t },
                    description = str(prog, "description") ?: str(cp, "description"),
                    programmeStart = parseTime(str(prog, "start_time")),
                    seriesRule = cp?.get("rule") != null || cp?.get("series_rule") != null,
                    pauseOf = str(cp, PAUSE_KEY),
                )
            }
        }
    }
}
