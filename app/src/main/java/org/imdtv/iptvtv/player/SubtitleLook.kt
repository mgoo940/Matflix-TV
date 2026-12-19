package org.imdtv.iptvtv.player

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import org.imdtv.iptvtv.R

/** Settings › Appearance › Subtitles › Text colour. */
enum class SubColor(val argb: Int) {
    WHITE(0xFFFFFFFF.toInt()), YELLOW(0xFFFFE94D.toInt()), CYAN(0xFF5CE1F0.toInt()), GREEN(0xFF7CF29A.toInt()), ORANGE(0xFFFFAF45.toInt()), PINK(0xFFFF9EC7.toInt())
}

/** Edge style: readable over a bright picture without a box. */
enum class SubEdge { NONE, OUTLINE, SHADOW, RAISED }

/** Font: the TV's own, or one bundled with the app (Latin, regular and bold; OFL). */
enum class SubFont(val regular: Int?, val bold: Int?, val label: String) {
    DEFAULT(null, null, ""), POPPINS(R.font.sub_poppins_regular, R.font.sub_poppins_bold, "Poppins"),
    ROBOTO(R.font.sub_roboto_regular, R.font.sub_roboto_bold, "Roboto"), ROBOTO_MONO(R.font.sub_roboto_mono_regular, R.font.sub_roboto_mono_bold, "Roboto Mono"),
    MONTSERRAT(R.font.sub_montserrat_regular, R.font.sub_montserrat_bold, "Montserrat"), OPEN_SANS(R.font.sub_open_sans_regular, R.font.sub_open_sans_bold, "Open Sans"),
    LATO(R.font.sub_lato_regular, R.font.sub_lato_bold, "Lato"),
}

/** Turn on subtitles automatically (movies and series). */
enum class SubAuto { NEVER, FOREIGN, ALWAYS }

/**
 * How subtitles look in every player (and the settings' preview): [sizePct] of the usual size, [color], a box behind the text
 * at [bgPct] opacity (0 = none), [edge], [positionPct] of the picture's height from the bottom, [bold], [font]; [fileStyle] keeps
 * a styled file's own look (ASS/SSA colours, fonts and sizes) instead.
 */
data class SubtitleLook(
    val sizePct: Int = 100, val color: SubColor = SubColor.WHITE, val bgPct: Int = 60, val edge: SubEdge = SubEdge.OUTLINE,
    val positionPct: Int = 8, val bold: Boolean = false, val font: SubFont = SubFont.DEFAULT, val fileStyle: Boolean = false,
)

private val typefaces = HashMap<Pair<SubFont, Boolean>, Typeface>()

/** The font's typeface (cached: fonts load once). */
fun subtitleTypeface(context: Context, font: SubFont, bold: Boolean): Typeface = typefaces.getOrPut(font to bold) {
    val res = if (bold) font.bold else font.regular
    val base = res?.let { runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, it) }.getOrNull() } ?: Typeface.DEFAULT
    if (bold && res == null) Typeface.create(base, Typeface.BOLD) else base
}

/** The share of the view's height subtitles sit above the bottom: the setting, or above the controls while they show. */
fun subtitleBottom(look: SubtitleLook, lifted: Boolean): Float = if (lifted) maxOf(.34f, look.positionPct / 100f) else (look.positionPct / 100f).coerceIn(.02f, .40f)

/** Applies [look] to a player's subtitle view; [lifted]: the player's controls show, so the text sits above them. */
@OptIn(UnstableApi::class)
fun SubtitleView.applyLook(look: SubtitleLook, lifted: Boolean = false) {
    val edgeType = when (look.edge) {
        SubEdge.NONE -> CaptionStyleCompat.EDGE_TYPE_NONE; SubEdge.OUTLINE -> CaptionStyleCompat.EDGE_TYPE_OUTLINE
        SubEdge.SHADOW -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW; SubEdge.RAISED -> CaptionStyleCompat.EDGE_TYPE_RAISED
    }
    val bg = Color.argb((look.bgPct.coerceIn(0, 100) * 255 + 50) / 100, 0, 0, 0)
    setStyle(CaptionStyleCompat(look.color.argb, bg, Color.TRANSPARENT, edgeType, Color.BLACK, subtitleTypeface(context, look.font, look.bold)))
    setApplyEmbeddedStyles(look.fileStyle)
    setApplyEmbeddedFontSizes(look.fileStyle)
    // A share of the view's height, so 720p and 1080p look alike (Media3's default is 5.33%).
    setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * look.sizePct.coerceIn(50, 200) / 100f)
    setBottomPaddingFraction(subtitleBottom(look, lifted))
}

/** "0.0s", "+1.5s", "-0.3s". */
fun delayLabel(ms: Int): String = if (ms == 0) "0.0s" else "%+.1fs".format(java.util.Locale.ROOT, ms / 1000f)

/**
 * The text renderer with Subtitle delay: it is told a position [delayMs] earlier (later subtitles) or later (earlier ones),
 * so the shift works both ways and on every kind of subtitle (files, add-on and online ones, embedded, captions).
 */
@OptIn(UnstableApi::class)
class DelayedTextRenderer(private val r: Renderer, private val delayMs: () -> Long) : Renderer by r {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) = r.render(shift(positionUs), elapsedRealtimeUs)
    override fun resetPosition(positionUs: Long) = r.resetPosition(shift(positionUs))
    private fun shift(us: Long) = (us - delayMs() * 1000).coerceAtLeast(0)
}

/** Used by tests: the text size Media3 would use at [sizePct] for a view [heightPx] tall, in px. */
internal fun subtitleTextPx(sizePct: Int, heightPx: Int): Float = heightPx * SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * sizePct / 100f


/** [applyLook] for callers outside this package's extension imports (the settings' preview). */
object SubtitleLookApply {
    fun SubtitleView.apply(look: SubtitleLook) = applyLook(look)
}
