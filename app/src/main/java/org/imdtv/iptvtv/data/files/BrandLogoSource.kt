package org.imdtv.iptvtv.data.files

import android.content.Context
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import okhttp3.OkHttpClient
import okhttp3.Request
import org.imdtv.iptvtv.data.settings.SettingsRepository

/**
 * THE branding logo, for every place that draws it (ui.AppLogo, via LocalBrandLogo): the custom one decoded once from
 * its copy in app storage (the disk cache: there after restarts and offline), trimmed and at display size (the memory
 * cache), or null = the app's own logo. Follows the setting, so Apply, a new URL, Reset or a restore show everywhere
 * at once. A URL with no copy here (a backup restored without its image) is downloaded once per run; until then, and
 * if that fails, the default logo shows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BrandLogoSource(private val context: Context, private val settings: SettingsRepository, private val http: OkHttpClient, scope: CoroutineScope) {
    private val fetched = HashSet<String>()

    val image: StateFlow<ImageBitmap?> = settings.settings.map { it.brandLogoPath to it.brandLogoUrl }.distinctUntilChanged()
        .mapLatest { (path, url) ->
            val file = BrandLogo.existing(path)
            if (file == null && url != null && fetched.add(url)) refetch(url)
            file?.let { runCatching { BrandLogo.decodeForDisplay(it)?.asImageBitmap() }.getOrNull() }
        }.flowOn(Dispatchers.IO).stateIn(scope, SharingStarted.Eagerly, null)

    /** Downloads [url] into app storage; the setting's new path then shows it. Failures leave the default logo. */
    private suspend fun refetch(url: String) {
        try {
            val u = BrandLogo.validUrl(url) ?: return
            val client = http.newBuilder().callTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build()
            val path = BrandLogo.save(context) {
                val r = client.newCall(Request.Builder().url(u).build()).execute()
                if (!r.isSuccessful) { r.close(); throw BrandLogo.HttpFailure(r.code) }
                r.body?.byteStream() ?: throw java.io.IOException("empty")
            }
            settings.update { if (it.brandLogoUrl == url) it.copy(brandLogoPath = path) else it }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w("IptvBrand", "Branding logo not downloaded: ${e::class.simpleName}")
        }
    }
}
