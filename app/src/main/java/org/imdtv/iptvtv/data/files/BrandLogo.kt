package org.imdtv.iptvtv.data.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The guide's brand logo (Appearance › Live TV › Brand logo): the picked image is copied into app storage, so it
 * survives the original moving or a USB stick leaving. Each copy gets a new name, so Coil never shows a cached old one.
 */
object BrandLogo {
    /** Larger than any sensible logo; stops a wrong pick (a video) filling the box's storage. */
    const val MAX_BYTES = 8L * 1024 * 1024

    private fun dir(context: Context) = File(context.filesDir, "brand_logo")

    /** Copies [open]'s image in and returns its path, or throws [IOException] when it can't be read or isn't an image. */
    suspend fun save(context: Context, open: () -> InputStream): String = withContext(Dispatchers.IO) {
        val d = dir(context).apply { mkdirs() }
        val tmp = File(d, "incoming.tmp")
        try {
            open().use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) throw TooLarge()
                        out.write(buf, 0, n)
                    }
                }
            }
            // Only the header is decoded: checks it's an image BitmapFactory (and so Coil) can show.
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.path, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) throw NotImage()
            val ext = when (o.outMimeType) { "image/jpeg" -> "jpg"; "image/webp" -> "webp"; "image/gif" -> "gif"; else -> "png" }
            val dest = File(d, "logo_${System.currentTimeMillis()}.$ext")
            if (!tmp.renameTo(dest)) throw IOException("rename failed")
            // Only the new copy stays.
            d.listFiles().orEmpty().filter { it != dest }.forEach { it.delete() }
            dest.path
        } finally {
            tmp.delete()
        }
    }

    /** Why a logo wasn't taken; the current one stays. */
    class TooLarge : IOException("too large")
    class NotImage : IOException("not an image")
    class HttpFailure(val code: Int) : IOException("HTTP $code")

    /** A typed Logo image URL when it's a usable http(s) address with a host; null otherwise. */
    fun validUrl(text: String): HttpUrl? = text.trim().takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        ?.takeIf { ' ' !in it }?.toHttpUrlOrNull()?.takeIf { it.host.isNotBlank() }

    /** Reset to default: the copy goes too. */
    suspend fun clear(context: Context) = withContext(Dispatchers.IO) { dir(context).deleteRecursively(); Unit }

    /** The saved path while its file is still there (app data cleared by hand: back to the default logo). */
    fun existing(path: String?): File? = path?.let(::File)?.takeIf { it.isFile }

    /** The longest side the logo is kept at in memory: more than any place draws it, even the top bar at 1080p. */
    const val DISPLAY_PX = 512
    /** A backup carries the logo image up to this size. */
    const val BACKUP_BYTES = 200 * 1024

    /**
     * [file] decoded for drawing: sampled down while still at least [maxPx], its transparent edges trimmed (so it sits
     * on the start line like the default logo), then scaled to [maxPx] at most. Null when it isn't a readable image.
     */
    fun decodeForDisplay(file: File, maxPx: Int = DISPLAY_PX): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= maxPx) sample *= 2
        val raw = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val t = trim(raw)
        val longest = maxOf(t.width, t.height)
        return if (longest <= maxPx) t else Bitmap.createScaledBitmap(t, maxOf(1, t.width * maxPx / longest), maxOf(1, t.height * maxPx / longest), true)
    }

    /** [b] without its fully (nearly) transparent rows and columns at the edges; [b] itself when there are none. */
    fun trim(b: Bitmap): Bitmap {
        if (!b.hasAlpha()) return b
        val w = b.width; val h = b.height
        val px = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        for (y in 0 until h) for (x in 0 until w) if ((px[y * w + x] ushr 24) > ALPHA_EDGE) {
            if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        if (maxX < 0 || (minX == 0 && minY == 0 && maxX == w - 1 && maxY == h - 1)) return b
        return Bitmap.createBitmap(b, minX, minY, maxX - minX + 1, maxY - minY + 1)
    }
    private const val ALPHA_EDGE = 8

    /** The logo as a backup carries it: PNG, or WebP (smaller each try) when that's over [BACKUP_BYTES]; null if unreadable. */
    @Suppress("DEPRECATION") // WEBP: the only WebP format before API 30 (minSdk 25)
    fun exportForBackup(file: File): ByteArray? {
        var b = decodeForDisplay(file) ?: return null
        fun bytes(f: Bitmap.CompressFormat, q: Int) = java.io.ByteArrayOutputStream().also { b.compress(f, q, it) }.toByteArray()
        bytes(Bitmap.CompressFormat.PNG, 100).takeIf { it.size <= BACKUP_BYTES }?.let { return it }
        while (true) {
            val webp = bytes(Bitmap.CompressFormat.WEBP, 85)
            if (webp.size <= BACKUP_BYTES || maxOf(b.width, b.height) <= 64) return webp.takeIf { it.size <= BACKUP_BYTES }
            b = Bitmap.createScaledBitmap(b, maxOf(1, b.width * 3 / 4), maxOf(1, b.height * 3 / 4), true)
        }
    }
}
