package org.imdtv.iptvtv.data.source

/**
 * Central configuration for the dedicated Matflix TV Xtream Codes server.
 * Update these constants if the Matflix TV backend URL or default playlist name changes.
 */
object MatflixConfig {
    const val XTREAM_SERVER_URL = "https://matflixtv.xyz"
    const val XTREAM_PLAYLIST_NAME = "Matflix TV"

    fun isMatflixServer(url: String?): Boolean {
        val normalized = url?.trim()?.trimEnd('/') ?: return false
        return normalized.equals(XTREAM_SERVER_URL.trimEnd('/'), ignoreCase = true)
    }
}
