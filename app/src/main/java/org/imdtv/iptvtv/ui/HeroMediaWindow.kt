package org.imdtv.iptvtv.ui

import android.graphics.BitmapFactory
import androidx.compose.ui.layout.findRootCoordinates
import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.foundation.border
import kotlinx.coroutines.delay
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.db.ChannelEntity
import org.imdtv.iptvtv.data.logos.shownLogos
import org.imdtv.iptvtv.data.settings.LogoKind
import org.imdtv.iptvtv.player.PlayerManager
import org.imdtv.iptvtv.ui.theme.LocalTheme
import org.imdtv.iptvtv.ui.theme.themeBackground

/** The hero window's size at its largest (Home, the TV guide with a Large header): two thirds of the 960×540 screen, 16:9. */
val heroWindowWidth = 640.dp
val heroWindowHeight = 360.dp

/**
 * What the hero window shows when nothing plays: [image] (a programme's picture, a title's backdrop or poster), else
 * [channel]'s logo on a blurred copy of itself, else [name] over [title]. [key] tells one target from another.
 */
data class HeroArt(
    val key: String,
    val image: String?,
    val channel: ChannelEntity?,
    val name: String?,
    val title: String?,
    val fallbackImage: String? = null,
    val onPrimaryImageError: ((String) -> Unit)? = null,
    /** When true and no relevant image, channel logo, or title fallback is available, renders the Matflix TV branded placeholder. */
    val brandedPlaceholder: Boolean = false,
) {
    /** True when this target represents the branded idle placeholder with no media image, channel, or fallback text. */
    val isBrandedOnly: Boolean
        get() = brandedPlaceholder && image == null && fallbackImage == null && channel == null && name == null

    companion object {
        const val BRANDED_PLACEHOLDER_KEY = "hero/branded_placeholder"

        fun brandedPlaceholder() = HeroArt(
            key = BRANDED_PLACEHOLDER_KEY,
            image = null,
            channel = null,
            name = null,
            title = null,
            brandedPlaceholder = true,
        )
    }
}

/**
 * The large window at the top right of Home and the TV guide (one component, one look): [art] when nothing plays, the
 * live video of [player] when [video] is on, faded into the screen's background on the left and bottom, with an
 * optional [nowPlaying] label and the LIVE badge. The picture fades out over the video as it starts and back in when it
 * stops. [settleMs]: how long [art] must rest before it's shown (a fast scroll loads nothing); 0 = the caller waited.
 * The video is attached to the one player while shown and detached when the window goes (another screen attaches its own).
 */
@Composable
fun HeroMediaWindow(
    art: HeroArt?, logoSource: List<LogoKind>, player: PlayerManager, video: Boolean, modifier: Modifier = Modifier,
    width: Dp = heroWindowWidth, height: Dp = heroWindowHeight, settleMs: Long = 0, showArt: Boolean = true,
    nowPlaying: String? = null, liveBadge: Boolean = false,
    /** The background the window sits on, which its left and bottom edges fade into (no seam on either screen). */
    fadeInto: ScreenBackground = ScreenBackground.HOME,
) {
    Box(modifier.size(width, height)) {
        if (video) AndroidView(
            factory = { ctx -> PlayerView(ctx).apply {
                useController = false
                // SurfaceView (the default): the video is a hardware overlay, so it doesn't redraw the UI. Not clipped to
                // the box, so FIT: zoom would spill a 4:3 picture outside it.
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                player.attach(this)
            } },
            onRelease = { player.detach(it) },
            modifier = Modifier.fillMaxSize().testTag("heroVideo"),
        )
        // The picture: shown after [settleMs] of rest, cross-faded between targets, faded out over the video.
        var shown by remember { mutableStateOf(art) }
        LaunchedEffect(art?.key) { if (art?.key != shown?.key) { if (settleMs > 0) delay(settleMs); shown = art } }
        val artAlpha by animateFloatAsState(if (video) 0f else 1f, tween(400), label = "heroArt")
        val fadeOverlayAlpha by animateFloatAsState(
            targetValue = if (!video && fadeInto == ScreenBackground.HOME && shown?.isBrandedOnly == true) 0f else 1f,
            animationSpec = tween(350),
            label = "heroFadeOverlay",
        )
        if (showArt && artAlpha > 0f) Crossfade(shown, Modifier.fillMaxSize().graphicsLayer { alpha = artAlpha }, animationSpec = tween(350), label = "heroArtTarget") { a ->
            if (a != null) HeroArtView(a, logoSource)
        }
        if (fadeOverlayAlpha > 0f) HeroFade(Modifier.fillMaxSize().graphicsLayer { alpha = fadeOverlayAlpha }, fadeInto)
        if (liveBadge && video) Row(
            Modifier.align(Alignment.TopEnd).padding(top = 86.dp, end = screenStartPadding).clip(RoundedCornerShape(10.dp))
                .background(Color(0x59000000)).padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(5.dp).clip(CircleShape).background(Color(0xFFFF3B3B)))
            Text(stringResource(R.string.live_badge_live), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
        }
        if (nowPlaying != null && video) Text(stringResource(R.string.home_now_playing, nowPlaying), fontSize = 12.sp, color = Color.White, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.TopEnd).padding(top = if (liveBadge) 112.dp else 88.dp, end = screenStartPadding)
                .widthIn(max = 300.dp).clip(RoundedCornerShape(10.dp)).background(Color(0x8C000000)).padding(horizontal = 9.dp, vertical = 3.dp).testTag("heroNowPlaying"))
    }
}

/**
 * The window's left and bottom edges fading into the screen's background ([screenBackground]), the theme colour.
 */
@Composable
private fun HeroFade(modifier: Modifier, into: ScreenBackground) {
    val colors = LocalTheme.current.colors
    if (into == ScreenBackground.HOME) {
        val bg = colors.vodBg
        Box(modifier.background(Brush.horizontalGradient(0f to bg, .25f to bg.copy(alpha = .8f), .6f to bg.copy(alpha = .15f), 1f to Color.Transparent)))
        Box(modifier.background(Brush.verticalGradient(.45f to Color.Transparent, .8f to bg.copy(alpha = .7f), 1f to bg)))
        return
    }
    // The guide's gradient: the patch of it behind the window, faded in with Home's stops (so the two windows fade alike).
    var origin by remember { mutableStateOf(Offset.Zero) }
    var screen by remember { mutableStateOf(androidx.compose.ui.geometry.Size.Zero) }
    Box(modifier.onGloballyPositioned {
        origin = it.positionInRoot()
        val r = it.findRootCoordinates().size
        screen = androidx.compose.ui.geometry.Size(r.width.toFloat(), r.height.toFloat())
    }.drawWithCache {
        val bg = org.imdtv.iptvtv.ui.live.backgroundBitmap(colors, this, size, origin, screen)
        fun masked(mask: Brush) = ImageBitmap(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1)).also { img ->
            CanvasDrawScope().draw(this, layoutDirection, androidx.compose.ui.graphics.Canvas(img), size) {
                drawImage(bg)
                drawRect(mask, blendMode = BlendMode.DstIn)
            }
        }
        val black = Color.Black
        val left = masked(Brush.horizontalGradient(0f to black, .25f to black.copy(alpha = .8f), .6f to black.copy(alpha = .15f), 1f to Color.Transparent))
        val bottom = masked(Brush.verticalGradient(.45f to Color.Transparent, .8f to black.copy(alpha = .7f), 1f to black))
        onDrawBehind { drawImage(left); drawImage(bottom) }
    })
}

/** Where the art's own content sits: right of centre and a little high, the window's clearest part. */
private val ART_CENTRE = BiasAlignment(.3f, -.25f)

/** [art]: its picture over its logo (the logo shows while the picture loads and if it fails), else the logo, else the names. */
@Composable
fun HeroArtView(art: HeroArt, logoSource: List<LogoKind>) {
    val context = LocalContext.current
    var primaryFailed by remember(art.image) { mutableStateOf(false) }
    var fallbackFailed by remember(art.fallbackImage) { mutableStateOf(false) }
    val logos = remember(art.channel, logoSource) { art.channel?.let { shownLogos(it, logoSource) }.orEmpty() }
    val hasPrimary = art.image != null && !primaryFailed
    val hasFallback = art.fallbackImage != null && !fallbackFailed
    val showFallbackLayer = hasFallback && (!hasPrimary || art.fallbackImage != art.image)
    val showBranded = !hasPrimary && !hasFallback && logos.isEmpty() && art.name == null && art.brandedPlaceholder
    if (showBranded) {
        BrandedHeroPlaceholder(Modifier.fillMaxSize())
        return
    }
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(LocalTheme.current.colors.bg))) {
        when {
            hasPrimary || hasFallback -> {
                if (logos.isNotEmpty()) LogoArt(art.channel!!, logoSource, art.name, art.title)
                if (showFallbackLayer) {
                    AsyncImage(
                        model = ImageRequest.Builder(context).data(art.fallbackImage).crossfade(300).build(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().testTag("heroArtFallback"),
                        contentScale = ContentScale.Crop,
                        onError = { fallbackFailed = true },
                    )
                }
                if (hasPrimary) {
                    val primaryUrl = art.image!!
                    AsyncImage(
                        model = ImageRequest.Builder(context).data(primaryUrl).crossfade(300).build(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().testTag("heroArtPrimary"),
                        contentScale = ContentScale.Crop,
                        onError = {
                            primaryFailed = true
                            if (primaryUrl != art.fallbackImage) {
                                art.onPrimaryImageError?.invoke(primaryUrl)
                            }
                        },
                    )
                }
            }
            logos.isNotEmpty() -> LogoArt(art.channel!!, logoSource, art.name, art.title)
            art.name != null -> Names(art.name, art.title, Modifier.align(ART_CENTRE).fillMaxWidth(.6f), 22, 15)
        }
    }
}

/** Optical center of the unobstructed upper-right preview region (clear of left hero text, top bar, and bottom rows). */
private const val BRANDED_BIAS_X = 0.34f
private const val BRANDED_BIAS_Y = -0.18f

/**
 * Premium Matflix TV branded preview placeholder for Home when no channel or media is actively previewed:
 * displays the high-resolution Matflix TV logo centred in the preview area over a subtle blue ambient glow
 * that blends seamlessly into the Home background with no borders or extra text.
 */
@Composable
fun BrandedHeroPlaceholder(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val colors = LocalTheme.current.colors
    val logoBitmap = remember(context) {
        BitmapFactory.decodeResource(
            context.resources,
            R.drawable.logo,
            BitmapFactory.Options().apply { inScaled = false },
        )?.asImageBitmap()
    }
    val logoPainter = remember(logoBitmap) {
        logoBitmap?.let { BitmapPainter(it, filterQuality = FilterQuality.High) }
    }
    BoxWithConstraints(
        modifier
            .background(colors.vodBg)
            .testTag("heroBrandedPlaceholder"),
    ) {
        val logoSize = minOf(maxWidth * 0.32f, maxHeight * 0.54f)
        val logoPx = with(LocalDensity.current) { logoSize.toPx() }
        Canvas(Modifier.fillMaxSize()) {
            val centerX = size.width / 2f + BRANDED_BIAS_X * (size.width - logoPx) / 2f
            val centerY = size.height / 2f + BRANDED_BIAS_Y * (size.height - logoPx) / 2f
            val center = Offset(centerX, centerY)
            val outerRadius = maxOf(size.width * 0.44f, logoPx * 1.45f)
            val innerRadius = maxOf(size.height * 0.34f, logoPx * 0.85f)
            // Soft outer Celestial Glass blue halo that fades completely to transparent before the window edges.
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to Color(0xFF1D62E8).copy(alpha = 0.26f),
                    0.48f to Color(0xFF14389E).copy(alpha = 0.13f),
                    1.0f to Color.Transparent,
                    center = center,
                    radius = outerRadius,
                ),
                radius = outerRadius,
                center = center,
            )
            // Subtle inner cyan-blue ambient glow directly behind the Matflix TV mark.
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to Color(0xFF28B5FF).copy(alpha = 0.18f),
                    0.52f to Color(0xFF1A6AF0).copy(alpha = 0.07f),
                    1.0f to Color.Transparent,
                    center = center,
                    radius = innerRadius,
                ),
                radius = innerRadius,
                center = center,
            )
        }
        Image(
            painter = logoPainter ?: painterResource(R.drawable.logo),
            contentDescription = stringResource(R.string.app_name),
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .align(BiasAlignment(BRANDED_BIAS_X, BRANDED_BIAS_Y))
                .size(logoSize)
                .testTag("heroBrandedLogo"),
        )
    }
}

/** The channel logo on a blurred (Android 12+; dimmed only before) enlargement of itself; the names while it loads or if it can't. */
@Composable
private fun LogoArt(ch: ChannelEntity, logoSource: List<LogoKind>, name: String?, title: String?) {
    Box(Modifier.fillMaxSize()) {
        if (Build.VERSION.SDK_INT >= 31) ChannelLogo(ch, logoSource, Modifier.fillMaxSize().blur(40.dp).alpha(.35f), fallback = {})
        Box(Modifier.fillMaxSize().background(Color(0x66000000)))
        ChannelLogo(ch, logoSource, Modifier.align(ART_CENTRE).size(160.dp, 104.dp), fallback = { Names(name.orEmpty(), title, Modifier.fillMaxSize(), 16, 12) })
    }
}

/** No picture and no logo (or not yet): the name over the programme's title, centred. */
@Composable
private fun Names(name: String, title: String?, modifier: Modifier, nameSp: Int, titleSp: Int) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, fontSize = nameSp.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        title?.let { Text(it, fontSize = titleSp.sp, color = Color(0xCCFFFFFF), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) }
    }
}

/** Which screen background a hero window sits on (and fades into). */
enum class ScreenBackground { HOME, GUIDE }

/** Home's page background: the theme colour. */
fun Modifier.screenBackground(): Modifier = composed { themeBackground(LocalTheme.current.colors.vodBg) }

/**
 * The TV guide's page background, on purpose not Home's (easier on the eyes for the guide): the theme's gradient with a
 * soft glow at the top right, rasterised once per size (the Chromecast GPU is the bottleneck: then it's just blitted).
 */
fun Modifier.guideBackground(): Modifier = composed {
    val colors = LocalTheme.current.colors
    drawWithCache {
        val img = org.imdtv.iptvtv.ui.live.backgroundBitmap(colors, this, size, Offset.Zero, size)
        onDrawBehind { drawImage(img) }
    }
}

/**
 * The hero's text on the left (Home, Movies, Shows: one look): [leading] (a channel's logo), the title, [desc] (at most
 * [descLines] lines, then "…"), then the [meta] line with [badges] as outlined boxes (FHD, LIVE…).
 */
@Composable
fun HeroText(title: String, desc: String?, meta: String, badges: List<String>, titleScale: Float, descLines: Int, modifier: Modifier,
             titleTag: String = "heroTitle", leading: (@Composable () -> Unit)? = null) {
    Column(modifier) {
        leading?.invoke()
        Text(title, fontSize = 28.sp * titleScale, fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(titleTag))
        if (!desc.isNullOrBlank()) Text(desc, fontSize = 14.sp, lineHeight = 18.sp, color = Color.White.copy(alpha = .92f), maxLines = descLines,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (meta.isNotEmpty()) Text(meta, fontSize = 13.sp, color = LocalTheme.current.colors.muted)
            badges.forEach { b ->
                Text(b, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                    modifier = Modifier.border(1.dp, Color(0xB3FFFFFF), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
            }
        }
    }
}
