package org.imdtv.iptvtv.ui

import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.imdtv.iptvtv.R
import kotlin.math.roundToInt

/** The logo's animation when the app opens from cold. A key or a tap skips it. */
class Opening(play: Boolean) {
    enum class Phase { PLAYING, COVERING, GONE }
    var phase by mutableStateOf(if (play) Phase.PLAYING else Phase.GONE)
    val playing get() = phase == Phase.PLAYING
    fun end() { if (playing) phase = Phase.COVERING }
    /** Not this time: the screens start at once. */
    fun skip() { if (playing) phase = Phase.GONE }
}

/** Only where the app doesn't open straight onto the last channel: a first run, or Last channel on start off (user, 2 Dec). */
internal fun opensWithLogo(start: List<Screen>) = start.lastOrNull() !is Screen.Player

/**
 * As setContent, after the opening logo. [content] isn't built while the logo moves (building it makes a box stutter, and
 * it starts the live preview): it is built under the finished logo, which then fades.
 */
fun ComponentActivity.setContentAfterLogo(opening: Opening, content: @Composable () -> Unit) = setContent {
    Box(Modifier.fillMaxSize()) {
        if (!opening.playing) content()
        if (opening.phase != Opening.Phase.GONE) OpeningLogo(opening)
    }
}

/** Where everything is [ms] into the animation; lengths are in the logo's own 160x136 units. */
internal data class OpeningFrame(val box: Float, val stand: Float, val standY: Float, val tv: Float, val tvX: Float, val imdX: Float, val sweepX: Float, val sweep: Float)

internal const val OPENING_MS = 2_550
private val out = CubicBezierEasing(.2f, .75f, .2f, 1f)
// The stand moves far less than TV: with TV's own easing it looked finished long before it.
private val standOut = CubicBezierEasing(.35f, .2f, .5f, 1f)
private val inOut = CubicBezierEasing(.42f, 0f, .58f, 1f)

internal fun openingFrame(ms: Float): OpeningFrame {
    fun part(start: Int, length: Int, e: Easing) = e.transform(((ms - start) / length).coerceIn(0f, 1f))
    val stand = part(1_000, 750, standOut)
    val sweep = ((ms - 1_650) / 900).coerceIn(0f, 1f)
    return OpeningFrame(
        box = part(0, 550, out), stand = stand, standY = (stand - 1) * 8.16f,
        tv = part(1_000, 90, LinearEasing), tvX = (part(1_000, 750, out) - 1) * 57f,
        imdX = (part(400, 750, out) - 1) * 88f,
        sweepX = -72f + 264f * inOut.transform(sweep),
        sweep = minOf(sweep / .15f, (1 - sweep) / .2f, 1f),
    )
}

@Composable
private fun OpeningLogo(opening: Opening) {
    val context = LocalContext.current
    var logo by remember { mutableStateOf<ImageBitmap?>(null) }
    val progress = remember { Animatable(0f) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        logo = withContext(Dispatchers.IO) {
            BitmapFactory.decodeResource(context.resources, R.drawable.ic_launcher_matflix_foreground, BitmapFactory.Options().apply { inScaled = false })?.asImageBitmap()
        }
        // Never keep anyone out of the app over a picture.
        if (logo != null) progress.animateTo(1f, tween(1_500, easing = out))
        opening.end()
    }
    LaunchedEffect(opening.phase) {
        if (opening.phase != Opening.Phase.COVERING) return@LaunchedEffect
        progress.snapTo(1f)
        withFrameNanos { }; withFrameNanos { } // the screens' first, slow frames
        fade.animateTo(0f, tween(250))
        opening.phase = Opening.Phase.GONE
    }
    Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }) {
        drawRect(Color(0xFF01041D))
        logo?.let { img ->
            val p = progress.value
            val alpha = (p / 0.45f).coerceIn(0f, 1f)
            val scale = 0.88f + 0.12f * p
            val side = minOf(size.width * 0.38f, size.height * 0.56f) * scale
            val dst = IntSize(side.roundToInt(), side.roundToInt())
            val left = ((size.width - dst.width) / 2f).roundToInt()
            val top = ((size.height - dst.height) / 2f).roundToInt()
            drawImage(img, dstOffset = IntOffset(left, top), dstSize = dst, alpha = alpha, filterQuality = FilterQuality.High)
        }
    }
}

/** One logo unit in pixels: 30% of the width (was 44%, too big, and upscaled the 800 px layers on a 1080p box; user 2 Dec). */
internal fun openingUnit(size: Size) = minOf(size.width * .3f / 160, size.height * .5f / 136)

/** [layers]: box, stand, TV, IMD, each the whole 160x136 logo. */
internal fun DrawScope.drawOpening(layers: List<ImageBitmap>, f: OpeningFrame) {
    val u = openingUnit(size)
    val left = (size.width - 160 * u) / 2
    val top = (size.height - 136 * u) / 2
    val dst = IntSize((160 * u).roundToInt(), (136 * u).roundToInt())
    fun layer(i: Int, alpha: Float, x: Float = 0f, y: Float = 0f) = withTransform({ translate(left + x * u, top + y * u) }) {
        drawImage(layers[i], dstOffset = IntOffset.Zero, dstSize = dst, alpha = alpha, filterQuality = FilterQuality.High) // shrunk, not upscaled: smooth edges
    }
    layer(0, f.box)
    layer(1, f.stand, y = f.standY)
    layer(2, f.tv, x = f.tvX)
    clipRect(left = left + 4.8f * u) { layer(3, 1f, x = f.imdX) } // comes out from the inside of the box's left edge
    if (f.sweep <= 0f) return
    fun glass(x: Float, y: Float, w: Float, h: Float, r: Float) =
        RoundRect(left + x * u, top + y * u, left + (x + w) * u, top + (y + h) * u, CornerRadius(r * u))
    // One streak through the screen and the stand, never outside them.
    clipPath(Path().apply { addRoundRect(glass(4f, 11.5f, 152f, 100f, 22f)); addRoundRect(glass(56f, 116.5f, 48f, 8f, 3.9f)) }) {
        withTransform({ translate(left + (f.sweepX + 20.8f) * u, top + 68 * u) }) {
            drawContext.canvas.skew(-.325f, 0f) // tan 18°
            val w = 41.6f * u
            val clear = Color.White.copy(alpha = 0f)
            drawRect(Brush.horizontalGradient(listOf(clear, Color.White.copy(alpha = .42f), clear), -w / 2, w / 2),
                topLeft = Offset(-w / 2, -96 * u), size = Size(w, 192 * u), alpha = f.sweep)
        }
    }
}
