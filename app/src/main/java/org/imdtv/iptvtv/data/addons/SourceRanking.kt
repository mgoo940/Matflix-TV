package org.imdtv.iptvtv.data.addons

/**
 * Settings › Addons › Sources, as the ranking needs them. [language]: an ISO 639-1 code ("en"), or [ANY_LANGUAGE];
 * [quality]: the preferred height (1080), or [BEST_QUALITY] (0). The rest is what this box can play.
 */
data class SourcePrefs(
    val language: String = "en", val quality: Int = 1080,
    val av1: Boolean = true, val dolbyVision: Boolean = true, val hevc: Boolean = true,
    /** A low-memory box: HEVC and very large remuxes are put lower. */ val slowBox: Boolean = false,
) {
    companion object { const val ANY_LANGUAGE = "any"; const val BEST_QUALITY = 0 }
}

/** One stream as ranked: its add-on (name and place in Settings › Addons) and what its text says. */
data class RankedStream(
    val stream: AddonStream, val addon: String, val addonIndex: Int,
    /** Languages it names (ISO 639-1); empty = unknown. */ val languages: Set<String>,
    /** Picture height it names (2160, 1080…); null = unknown. */ val height: Int?,
    val codec: Codec?, val dolbyVision: Boolean, val remux: Boolean, val sizeBytes: Long?,
) {
    enum class Codec { H264, HEVC, AV1 }
    /** "1080p", "4K", null. */
    val qualityLabel: String? get() = height?.let { if (it >= 2160) "4K" else "${it}p" }
    /** "EN", "EN+IT", null. */
    val languageLabel: String? get() = languages.takeIf { it.isNotEmpty() }?.sortedBy { if (it == "en") "" else it }?.take(2)?.joinToString("+") { it.uppercase() }
}

/**
 * Orders add-on streams for the source list and for Auto-play best source. One place, so both always agree:
 * 1. playable here (a link the player can open, in a format this box decodes) before the rest;
 * 2. the preferred language, then unknown, then clearly another language only;
 * 3. quality: at or below the preferred one, highest first, then unknown, then above it (closest first); Best = highest first;
 * 4. on a slow box HEVC and huge remuxes after the rest;
 * 5. the add-on order in Settings › Addons, then the add-on's own order.
 */
object SourceRanking {

    /** [title]: the movie's or show's name, left out when looking for language words ("The Italian Job" isn't Italian). */
    fun rank(groups: List<StreamGroup>, p: SourcePrefs, title: String = ""): List<RankedStream> =
        groups.flatMapIndexed { i, g -> g.streams.map { describe(it, g.addon, i, title) } }
            .sortedWith(compareBy<RankedStream>({ playTier(it, p) }, { languageTier(it, p) }, { qualityKey(it, p) }, { slowKey(it, p) }, { it.addonIndex }))

    /** What [s]'s name and description say about it. */
    fun describe(s: AddonStream, addon: String, addonIndex: Int, title: String = ""): RankedStream {
        val text = s.name + "\n" + s.description.orEmpty()
        return RankedStream(s, addon, addonIndex, languages(text, title), height(text), codec(text), DOLBY_VISION.containsMatchIn(text),
            REMUX.containsMatchIn(text), size(text))
    }

    /** 0 = plays here; 1 = needs a decoder this box lacks; 2 = can't be opened at all (torrent, YouTube, web page). */
    fun playTier(r: RankedStream, p: SourcePrefs): Int = when {
        r.stream.playUrl == null -> 2
        r.codec == RankedStream.Codec.AV1 && !p.av1 -> 1
        r.codec == RankedStream.Codec.HEVC && !p.hevc -> 1
        // Dolby Vision with no HDR10 layer named needs a DV decoder.
        r.dolbyVision && !p.dolbyVision && !HDR10.containsMatchIn(r.stream.name + " " + r.stream.description.orEmpty()) -> 1
        else -> 0
    }

    /** 0 = the preferred language (or any language wanted); 1 = unknown; 2 = clearly another language only. */
    fun languageTier(r: RankedStream, p: SourcePrefs): Int = when {
        p.language == SourcePrefs.ANY_LANGUAGE -> 0
        p.language in r.languages -> 0
        r.languages.isEmpty() -> 1
        else -> 2
    }

    /** Lower first: preferred-or-below highest first, unknown, then above the preferred closest first. Best: highest first. */
    fun qualityKey(r: RankedStream, p: SourcePrefs): Int {
        val h = r.height ?: return if (p.quality == SourcePrefs.BEST_QUALITY) 100_000 else 50_000
        if (p.quality == SourcePrefs.BEST_QUALITY) return 10_000 - h
        return if (h <= p.quality) 10_000 - h else 60_000 + h
    }

    private fun slowKey(r: RankedStream, p: SourcePrefs): Int = if (!p.slowBox) 0 else
        (if (r.codec == RankedStream.Codec.HEVC) 1 else 0) + (if (r.remux || (r.sizeBytes ?: 0) > HUGE_BYTES) 2 else 0)

    /** Plays at once with Auto-play best source: playable here, in the preferred language and exactly the preferred quality. */
    fun isIdeal(r: RankedStream, p: SourcePrefs): Boolean =
        playTier(r, p) == 0 && languageTier(r, p) == 0 && p.quality != SourcePrefs.BEST_QUALITY && r.height == p.quality

    /**
     * What Auto-play best source starts: an ideal stream as soon as one is there; otherwise, once every add-on has answered
     * (or hit the search limit), the best playable one. [Wait] meanwhile; [None]: nothing playable.
     */
    fun autoPick(groups: List<StreamGroup>, p: SourcePrefs, title: String = "", skip: Set<String> = emptySet()): AutoPick {
        val ranked = rank(groups, p, title).filter { it.stream.playUrl !in skip }
        ranked.firstOrNull()?.takeIf { isIdeal(it, p) }?.let { return AutoPick.Play(it.stream) }
        if (groups.any { it.state == StreamGroup.State.LOADING }) return AutoPick.Wait
        return ranked.firstOrNull { it.stream.playUrl != null }?.let { AutoPick.Play(it.stream) } ?: AutoPick.None
    }

    // --- What a stream's text says ---

    fun height(text: String): Int? {
        val t = text.uppercase()
        P_HEIGHT.find(t)?.let { m -> m.groupValues[1].toIntOrNull()?.let { return normal(it) } }
        return when {
            UHD.containsMatchIn(t) -> 2160
            QHD.containsMatchIn(t) -> 1440
            FHD.containsMatchIn(t) -> 1080
            HD.containsMatchIn(t) -> 720
            SD.containsMatchIn(t) -> 480
            else -> null
        }
    }
    private fun normal(h: Int) = when { h >= 2000 -> 2160; h >= 1400 -> 1440; h >= 1000 -> 1080; h >= 700 -> 720; else -> 480 }

    fun codec(text: String): RankedStream.Codec? = when {
        AV1.containsMatchIn(text) -> RankedStream.Codec.AV1
        HEVC.containsMatchIn(text) -> RankedStream.Codec.HEVC
        H264.containsMatchIn(text) -> RankedStream.Codec.H264
        else -> null
    }

    /** "💾 12.4 GB", "Size: 850 MB". */
    fun size(text: String): Long? = SIZE.find(text)?.let { m ->
        val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        (n * if (m.groupValues[2].uppercase().startsWith("G")) 1e9 else 1e6).toLong()
    }

    /** Every language [text] names: words ("ENG", "Italian", "VOSTFR") and flags (🇬🇧). "Multi" alone names none. */
    fun languages(text: String, title: String = ""): Set<String> {
        val found = HashSet<String>()
        var words = WORD_SPLIT.split(text.uppercase()).filter { it.isNotEmpty() }
        // The title's own words go ("The.Italian.Job.2003" names no language).
        val t = WORD_SPLIT.split(title.uppercase()).filter { it.isNotEmpty() }
        if (t.isNotEmpty()) words = without(words, t)
        for (w in words) WORDS[w]?.let { found += it }
        FLAG.findAll(text).forEach { m ->
            val cps = m.value.codePoints().toArray()
            val region = String(charArrayOf('A' + (cps[0] - 0x1F1E6), 'A' + (cps[1] - 0x1F1E6)))
            FLAGS[region]?.let { found += it }
        }
        return found
    }

    private fun without(words: List<String>, phrase: List<String>): List<String> {
        val out = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            if (i + phrase.size <= words.size && words.subList(i, i + phrase.size) == phrase) { i += phrase.size; continue }
            out += words[i]; i++
        }
        return out
    }

    private const val HUGE_BYTES = 25_000_000_000L
    private val P_HEIGHT = Regex("(?<![0-9])(4320|2160|1440|1080|720|576|540|480|360)[PI](?![A-Z0-9])")
    private val UHD = Regex("(?<![A-Z0-9])(4K|UHD)(?![A-Z0-9])")
    private val QHD = Regex("(?<![A-Z0-9])(2K|QHD)(?![A-Z0-9])")
    private val FHD = Regex("(?<![A-Z0-9])(FHD|FULLHD|FULL HD)(?![A-Z0-9])")
    private val HD = Regex("(?<![A-Z0-9])HD(?![A-Z0-9])")
    private val SD = Regex("(?<![A-Z0-9])(SD|DVD|DVDRIP)(?![A-Z0-9])")
    private val AV1 = Regex("(?i)(?<![a-z0-9])AV1(?![a-z0-9])")
    private val HEVC = Regex("(?i)(?<![a-z0-9])(HEVC|[HX]\\.?265)(?![a-z0-9])")
    private val H264 = Regex("(?i)(?<![a-z0-9])(AVC|[HX]\\.?264)(?![a-z0-9])")
    private val DOLBY_VISION = Regex("(?i)(?<![a-z0-9])(DV|DOVI|DOLBY ?VISION)(?![a-z0-9])")
    private val HDR10 = Regex("(?i)(?<![a-z0-9])HDR(10)?\\+?(?![a-z0-9])")
    private val REMUX = Regex("(?i)(?<![a-z0-9])REMUX(?![a-z0-9])")
    private val SIZE = Regex("(?i)([0-9]+(?:[.,][0-9]+)?)\\s?(GB|GIB|MB|MIB)(?![a-z])")
    private val WORD_SPLIT = Regex("[^\\p{L}0-9]+")
    private val FLAG = Regex("[\\x{1F1E6}-\\x{1F1FF}]{2}")

    /** Language words in stream names (upper case), and the language each means. */
    private val WORDS: Map<String, String> = buildMap {
        fun put(lang: String, vararg w: String) { for (x in w) this[x] = lang }
        put("en", "EN", "ENG", "ENGLISH")
        put("es", "SPA", "SPANISH", "ESPAÑOL", "ESPANOL", "CASTELLANO", "LATINO")
        put("fr", "FRE", "FRA", "FRENCH", "FRANÇAIS", "FRANCAIS", "VF", "VFF", "VFQ", "VOSTFR", "TRUEFRENCH")
        put("de", "GER", "DEU", "GERMAN", "DEUTSCH")
        put("it", "ITA", "ITALIAN", "ITALIANO")
        put("pt", "POR", "PORTUGUESE", "PORTUGUÊS", "PORTUGUES", "PTBR", "DUBLADO")
        put("nl", "DUT", "NLD", "DUTCH", "NEDERLANDS")
        put("pl", "POL", "POLISH", "POLSKI", "LEKTOR")
        put("ro", "ROM", "RUM", "RON", "ROMANIAN")
        put("el", "GRE", "GREEK")
        put("sq", "ALB", "SQI", "ALBANIAN")
        put("sv", "SWE", "SWEDISH", "SVENSKA")
        put("tr", "TUR", "TURKISH", "TÜRKÇE", "TURKCE")
        put("hi", "HIN", "HINDI")
        put("ta", "TAM", "TAMIL")
        put("te", "TEL", "TELUGU")
        put("ru", "RUS", "RUSSIAN")
        put("uk", "UKR", "UKRAINIAN")
        put("ar", "ARA", "ARABIC")
        put("ja", "JAP", "JPN", "JAPANESE")
        put("ko", "KOR", "KOREAN")
        put("zh", "CHI", "CHN", "CHINESE", "MANDARIN")
        put("hu", "HUN", "HUNGARIAN")
        put("cs", "CZE", "CES", "CZECH")
    }

    /** Flags (ISO 3166 region) as languages. */
    private val FLAGS = mapOf(
        "GB" to "en", "US" to "en", "AU" to "en", "CA" to "en", "IE" to "en", "NZ" to "en",
        "ES" to "es", "MX" to "es", "AR" to "es", "FR" to "fr", "DE" to "de", "AT" to "de", "IT" to "it", "PT" to "pt", "BR" to "pt",
        "NL" to "nl", "PL" to "pl", "RO" to "ro", "GR" to "el", "AL" to "sq", "SE" to "sv", "TR" to "tr", "IN" to "hi", "RU" to "ru",
        "UA" to "uk", "SA" to "ar", "JP" to "ja", "KR" to "ko", "CN" to "zh", "TW" to "zh", "HU" to "hu", "CZ" to "cs",
    )

    /** The Preferred language choices: English first, Any, then the app's own languages and other common ones. */
    val LANGUAGES = listOf("en", SourcePrefs.ANY_LANGUAGE, "es", "fr", "de", "it", "pt", "nl", "pl", "ro", "el", "sq", "sv", "tr", "hi", "ar", "ru")
}
