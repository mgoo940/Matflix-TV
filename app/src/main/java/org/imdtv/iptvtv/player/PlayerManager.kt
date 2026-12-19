package org.imdtv.iptvtv.player

import org.imdtv.iptvtv.data.source.uiText
import org.imdtv.iptvtv.R
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import org.imdtv.iptvtv.data.security.Login
import org.imdtv.iptvtv.data.source.Drm
import org.imdtv.iptvtv.data.source.DrmException
import org.imdtv.iptvtv.data.source.DrmScheme
import org.imdtv.iptvtv.data.source.DrmSpec
import org.imdtv.iptvtv.data.source.drmSpec
import org.imdtv.iptvtv.data.source.isStalkerLink
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import org.imdtv.iptvtv.data.security.withLogin
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.imdtv.iptvtv.data.settings.AudioDecoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** #52 Audio sync: the audio clock reported [delayMs] ahead, so video keeps that far in front of the sound. */
internal fun delayedPositionUs(positionUs: Long, delayMs: Int): Long =
    if (positionUs == androidx.media3.exoplayer.audio.AudioSink.CURRENT_POSITION_NOT_SET) positionUs else positionUs + delayMs * 1000L

/** #53 Buffer before playing, in seconds: (start, after a stall) in ms; null (0) = Media3's defaults, as before. */
internal fun bufferMs(seconds: Int): Pair<Int, Int>? = if (seconds <= 0) null else
    maxOf(seconds * 1000, androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS) to
        maxOf(seconds * 1000, androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)

/** #50: closed captions assumed in a live .ts that declares none: CEA-608 CC1 first (picked on a tie), then CEA-708 service 1. */
@OptIn(UnstableApi::class)
private val LIVE_CAPTIONS = listOf(
    Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.APPLICATION_CEA608).setAccessibilityChannel(1).build(),
    Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.APPLICATION_CEA708).setAccessibilityChannel(1)
        .setInitializationData(androidx.media3.common.util.CodecSpecificDataUtil.buildCea708InitializationData(false)).build(),
)

/**
 * Plex/Jellyfin read-ahead (#32): a quarter of the RAM free now, 16–256 MiB, leaving 256 MiB of the heap for Media3's own
 * buffer (~125 MiB of video) and the app (~60 MiB with a 4K movie open; 192 left only ~15 MiB free on the Chromecast). ART keeps direct buffers on the Java heap: ~200 MiB on a 256 MB heap crashed 4K
 * movies ~40 s in (OOM, 26 Nov).
 */
internal fun readAheadFor(availRam: Long, maxHeap: Long): Long = minOf(availRam / 4, maxHeap - (256L shl 20)).coerceIn(16L shl 20, 256L shl 20)

/**
 * The app's single ExoPlayer, or one Multiview tile's ([tile]: its label in the debug log, e.g. "2 BBC One"). Create and
 * use on the main thread. A tile's player stands alone: small buffers, no reload while it is only loading, and a
 * decoder failure moves it to the software video decoder rather than taking a hardware one back from another tile.
 */
@OptIn(UnstableApi::class)
class PlayerManager(private val context: Context, val tile: String? = null) {
    /** Multiview, debug builds: what each tile's player does and why (logcat tag IptvTile). */
    private fun tileLog(event: String) { if (tile != null && org.imdtv.iptvtv.BuildConfig.DEBUG) Log.d(TILE_TAG, "[$tile] $event") }
    /** A tile whose hardware video decoder failed: software decoders first from then on (never back to hardware). */
    private var softwareVideo = false
    /** The mode [player] was built with. A change waits until the player is idle (spec §4.4). */
    var audioDecoder: AudioDecoder = AudioDecoder.SOFTWARE
        private set
    private var wantedDecoder = audioDecoder
    /** #53 Buffer before playing (s, 0 = default): like the decoder, a change rebuilds the player at the next stream. */
    private var bufferSeconds = 0
    private var wantedBufferSeconds = 0
    /** #52 Audio sync (ms); read by the audio sink on the playback thread when a stream starts or seeks. */
    @Volatile var audioDelayMs = 0
    /** The live channel's own audio sync (Player menu), overriding [audioDelayMs] for the stream passed to [play]. */
    @Volatile private var channelDelayMs: Int? = null
    private val effectiveDelayMs get() = channelDelayMs ?: audioDelayMs

    /** Rebuilt when the audio decoder changes: read it at use time, don't keep a reference. */
    var player: ExoPlayer = build(audioDecoder, bufferSeconds)
        private set

    private fun build(d: AudioDecoder, bufferS: Int): ExoPlayer = ExoPlayer.Builder(
        context,
        // SOFTWARE (PREFER): the FFmpeg audio renderer handles AC3/E-AC3/DTS that many TV boxes can't decode.
        // HARDWARE (ON): the platform decoders or passthrough to the TV/receiver first; FFmpeg only for audio the box can't
        // play (with OFF, Dolby channels were silent or failed on boxes/TVs without Dolby; Reddit, 2026-11-19).
        // Video stays on the hardware decoders either way: the FFmpeg artifact also ships a software video renderer.
        object : DefaultRenderersFactory(context) {
            override fun buildVideoRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean, eventHandler: Handler, eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
            ) { out += StreamAspectVideoRenderer(context, codecAdapterFactory, mediaCodecSelector, allowedVideoJoiningTimeMs,
                enableDecoderFallback, eventHandler, eventListener) }
            // Subtitle delay (Settings › Subtitles, and the movie controls' Subtitles menu for one title).
            override fun buildTextRenderers(context: Context, output: androidx.media3.exoplayer.text.TextOutput, outputLooper: Looper,
                                            extensionRendererMode: Int, out: ArrayList<Renderer>) {
                val own = ArrayList<Renderer>()
                super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, own)
                own.forEach { out += DelayedTextRenderer(it) { subtitleDelayMs.toLong() } }
            }
            // One delay per stream (taken at flush, i.e. start or seek): changed mid-stream, the renderer won't let the clock go back.
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean) =
                super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)?.let { sink ->
                    object : androidx.media3.exoplayer.audio.ForwardingAudioSink(sink) {
                        private var delay = effectiveDelayMs
                        override fun flush() { delay = effectiveDelayMs; super.flush() }
                        override fun getCurrentPositionUs(sourceEnded: Boolean) = delayedPositionUs(super.getCurrentPositionUs(sourceEnded), delay)
                    }
                }
        }.setExtensionRendererMode(
            if (d == AudioDecoder.SOFTWARE) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
            else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON,
        ).apply {
            // A tile: another decoder when the first can't open (the box's hardware ones may all be taken by the other tiles).
            if (tile != null) setEnableDecoderFallback(true)
            if (softwareVideo) setMediaCodecSelector(SOFTWARE_FIRST)
        },
    ).apply {
        // A tile: bounded buffers (four tiles with the full-screen player's ~36 MB, 50 s each pressed a small box's memory).
        if (tile != null) setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(TILE_MIN_BUFFER_MS, TILE_MAX_BUFFER_MS, TILE_START_MS, TILE_REBUFFER_MS)
            .setTargetBufferBytes(TILE_BUFFER_BYTES).setPrioritizeTimeOverSizeThresholds(false).build())
        else bufferMs(bufferS)?.let { (start, stall) ->
            setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(
                maxOf(androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, start), maxOf(androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_MAX_BUFFER_MS, start), start, stall).build())
        }
    }.build()

    fun setAudioDecoder(d: AudioDecoder) { wantedDecoder = d; rebuildIfIdle() }
    fun setBufferSeconds(s: Int) { wantedBufferSeconds = s; rebuildIfIdle() }

    private fun rebuildIfIdle() {
        if (player.playbackState != Player.STATE_IDLE || wantedDecoder == audioDecoder && wantedBufferSeconds == bufferSeconds) return
        // Idle with a stream (a failed one waiting to retry): the new player must load it again, or it stays empty.
        val u = url
        if (u != null) { this.url = null; reload(u, userAgent, login, vod, drm, null) } else applyDecoder()
    }

    /** Swaps in a player built for [wantedDecoder], keeping the listener and the attached view. [force]: rebuild anyway (a tile to software video). */
    private fun applyDecoder(force: Boolean = false) {
        if (!force && wantedDecoder == audioDecoder && wantedBufferSeconds == bufferSeconds) return
        val old = player
        old.removeListener(listener)
        player = build(wantedDecoder, wantedBufferSeconds).also { it.addListener(listener); it.addAnalyticsListener(diagnostics); it.setVideoFrameMetadataListener(fpsMeter); applySubtitles(it) }
        audioDecoder = wantedDecoder
        bufferSeconds = wantedBufferSeconds
        view?.let { PlayerView.switchTargetView(player, null, it) }
        old.release()
        Log.i(TAG, "audio decoder $audioDecoder, buffer ${bufferSeconds}s")
    }

    private var subtitlesOn = false
    private var subtitleAuto = SubAuto.NEVER
    private var liveSubtitlesOn = false
    private var subtitleLanguage = java.util.Locale.getDefault().language
    /** "Only for foreign-language audio": decided once per title, when its tracks are known (a later pick by hand stays). */
    private var foreignDecided = false

    /** Subtitle delay now (ms; + = later), read on the playback thread; each title starts from [defaultSubtitleDelayMs]. */
    @Volatile var subtitleDelayMs = 0
        private set
    /** Settings › Subtitles › Delay. */
    var defaultSubtitleDelayMs = 0
        set(v) { if (subtitleDelayMs == field) subtitleDelayMs = v; field = v }
    /** The movie controls' Subtitles menu: this title only. Applies at once (a seek to here re-reads the subtitles). */
    fun setTitleSubtitleDelay(ms: Int) {
        subtitleDelayMs = ms.coerceIn(-10_000, 10_000)
        if (player.isCurrentMediaItemSeekable) player.seekTo(player.currentPosition)
    }

    /** Settings › Appearance › Subtitles: how they look, in every player. Applies at once. */
    var subtitleLook = SubtitleLook()
        set(v) { field = v; view?.subtitleView?.applyLook(v, subtitlesLifted) }
    /** The player's controls show: subtitles sit above them. */
    var subtitlesLifted = false
        set(v) { if (v != field) { field = v; view?.subtitleView?.applyLook(subtitleLook, v) } }

    /** Playback › Preferred audio language (movies and series); null = the file's own default track. Applies now and after. */
    var audioLanguage: String? = "en"
        set(v) { field = v; applySubtitles(player) }

    /** The Subtitles setting; [language] null = the TV's language. Applies now and to every title played after. */
    fun setSubtitles(auto: SubAuto, language: String?, liveOn: Boolean = false) {
        subtitleAuto = auto
        subtitlesOn = auto != SubAuto.NEVER
        foreignDecided = false
        liveSubtitlesOn = liveOn
        subtitleLanguage = language ?: java.util.Locale.getDefault().language
        applySubtitles(player)
    }

    /** Movies and series follow the Subtitles setting, live channels "Subtitles › Live TV". */
    private fun applySubtitles(p: ExoPlayer) {
        // A dual-audio film whose file marks another track as default (Hindi + English) starts in the preferred language; live as it comes.
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setPreferredAudioLanguage(if (vod) audioLanguage else null).build()
        p.trackSelectionParameters = if (vod) subtitleParams(p.trackSelectionParameters, subtitlesOn, subtitleLanguage)
            else if (liveSubtitlesOn) liveSubtitleParams(p.trackSelectionParameters, subtitleLanguage)
            else liveOffParams(p.trackSelectionParameters)
    }
    /** "Only for foreign-language audio": subtitles stay on when the audio playing isn't in the subtitle language, else go off. */
    private fun foreignSubtitles(tracks: Tracks) {
        if (!vod || subtitleAuto != SubAuto.FOREIGN || foreignDecided) return
        val audio = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return
        foreignDecided = true
        val lang = (0 until audio.length).firstOrNull { audio.isTrackSelected(it) }?.let { audio.getTrackFormat(it).language }
            ?.let { androidx.media3.common.util.Util.normalizeLanguageCode(it) } ?: return
        if (lang == "und") return
        val same = lang.substringBefore('-') == subtitleLanguage.substringBefore('-')
        if (same) player.trackSelectionParameters = subtitleParams(player.trackSelectionParameters, false, subtitleLanguage)
    }

    /** The stream loaded now is a movie/episode (else live). */
    private var vod = false

    private val _errors = MutableSharedFlow<PlaybackException>(extraBufferCapacity = 1)
    val errors: SharedFlow<PlaybackException> = _errors

    private val handler = Handler(Looper.getMainLooper())
    private var url: String? = null
        set(v) { field = v; _playingUrl.value = v }
    private val _playingUrl = MutableStateFlow<String?>(null)
    /** The stream loaded now; null once stopped (including while the app is in the background). */
    val playingUrl: StateFlow<String?> = _playingUrl

    private val _buffering = MutableStateFlow(false)
    /** Loading (a new stream starting or a rebuffer): full screen shows a spinner instead of a bare black screen. */
    val buffering: StateFlow<Boolean> = _buffering

    private val _formats = MutableStateFlow(StreamFormats.UNKNOWN)
    /** The selected video/audio formats of the stream playing now; all-null after [play] of a new URL and [stop]. */
    val formats: StateFlow<StreamFormats> = _formats

    private fun readFormats() {
        fun selected(type: Int): Format? = player.currentTracks.groups.firstOrNull { it.type == type && it.isSelected }
            ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
        val v = selected(C.TRACK_TYPE_VIDEO)
        val a = selected(C.TRACK_TYPE_AUDIO)
        val size = player.videoSize.height.takeIf { it > 0 && v != null } // the old stream's size lingers until the new one decodes
        val f = StreamFormats(
            height = size ?: v?.height?.takeIf { it != Format.NO_VALUE },
            frameRate = v?.frameRate?.takeIf { it > 0f },
            audioChannels = a?.channelCount?.takeIf { it != Format.NO_VALUE },
            measuredFrameRate = measuredFps.takeIf { v != null },
        )
        // Every track the stream offers and whether this box can decode it: shows why a stream starts audio-only.
        if (f != _formats.value) Log.i(TAG, "formats $f ${a?.sampleMimeType} stream par ${v?.pixelWidthHeightRatio} ${tail(url)} tracks " +
            player.currentTracks.groups.filter { it.type != C.TRACK_TYPE_TEXT }.joinToString { g -> g.getTrackFormat(0).let {
                "${it.sampleMimeType}/${it.codecs}${if (g.isTrackSupported(0)) "" else "(unsupported)"}${if (g.isSelected) "*" else ""}" } } +
            " text " + player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.joinToString { g ->
                g.getTrackFormat(0).let { "${it.sampleMimeType}/${it.language}${if (g.isSelected) "*" else ""}" } })
        _formats.value = f
    }
    private var userAgent: String? = null
    private var retries = 0
    // A portal link is usually good for one connection: a retry asks the portal again.
    private val retry = Runnable { if (shift != null || url?.let(::isStalkerLink) == true) start() else player.prepare() } // preparing again would replay the buffer

    /** Turns a saved `stalker://` link into a playable one (set by the app container); may throw with a message for the user. */
    var resolveLink: suspend (String) -> String = { it }
    private val scope = kotlinx.coroutines.MainScope()
    private var resolving: kotlinx.coroutines.Job? = null
    private var view: PlayerView? = null

    private val _ended = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1)
    /** A movie, episode or recording played to its end: its link. */
    val ended: kotlinx.coroutines.flow.SharedFlow<String> = _ended

    private val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                Log.i(TAG, "state ${arrayOf("?", "IDLE", "BUFFERING", "READY", "ENDED")[state]} ${tail(url)}")
                tileLog("state ${arrayOf("?", "IDLE", "BUFFERING", "READY", "ENDED")[state]}")
                if (state == Player.STATE_READY) retries = 0
                _buffering.value = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED && vod) url?.let { _ended.tryEmit(it) }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) = onPlayingChanged(isPlaying)

            override fun onTracksChanged(tracks: Tracks) {
                readFormats()
                foreignSubtitles(tracks)
                // #100 Rich: an HDHomeRun channel through Dispatcharr started with sound only. Media3 reads a TS stream's
                // programme table once, and the tuner's first one listed no video; reconnecting once gets the full one.
                if (!vod && !audioOnlyRetried && audioOnly(tracks)) {
                    audioOnlyRetried = true
                    Log.w(TAG, "audio but no video track, reconnecting once ${tail(url)}")
                    handler.post { start() }
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0) Log.i(TAG, "video ${videoSize.width}x${videoSize.height} par ${videoSize.pixelWidthHeightRatio} ${tail(url)}")
                readFormats()
            }

            override fun onPlayerError(error: PlaybackException) = streamError(error)

            // Live pause on a Dispatcharr server: the recording's playlist is known, so the place the pause left can be found.
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) { serverSeekPending() }

            override fun onRenderedFirstFrame() {
                if (attachedAt > 0) Log.i(TAG, "first frame ${android.os.SystemClock.elapsedRealtime() - attachedAt} ms after attach")
                attachedAt = 0
            }
        }
    private var attachedAt = 0L
    private var audioOnlyRetried = false

    @androidx.annotation.VisibleForTesting
    internal fun streamError(error: PlaybackException) {
        Log.w(TAG, "error ${error.errorCodeName} ${tail(url)} (retry ${minOf(retries + 1, MAX_RETRIES)}/$MAX_RETRIES)", error)
        tileLog("error ${error.errorCodeName}: ${error.cause}")
        // A tile's decoder failed (none free, or the box's own limit): software video from now on, this tile only.
        // Retrying on hardware took a decoder back from another tile, which then failed and retried in turn.
        if (tile != null && !softwareVideo && error.errorCode in DECODER_ERRORS && url != null) {
            softwareVideo = true
            tileLog("decoder failed: software video decoder for this tile")
            applyDecoder(force = true)
            return start()
        }
        (shift as? ServerShift)?.let { s -> if (serverError(s, error)) return }
        fallback?.let { f -> fallback = null; Log.i(TAG, "trying the other link form"); return play(f, userAgent, login, vod, drm, guarded = false) }
        if (!scheduleRetry()) { if (failover?.invoke(url) != true) _errors.tryEmit(error) }
    }

    /** An add-on title's next-best source (Auto-play best source): given the link that failed for good; true = it took over. */
    var failover: ((failedUrl: String?) -> Boolean)? = null

    /** Queues the next retry (1s, 2s, 4s); false once they are used up. */
    private fun scheduleRetry(): Boolean {
        if (retries >= MAX_RETRIES) { retries = 0; return false }
        tileLog("retry ${retries + 1}/$MAX_RETRIES in ${1000L shl retries} ms")
        handler.postDelayed(retry, 1000L shl retries++)
        return true
    }

    init { player.addListener(listener) }

    // Silent hiccups (users' "jumps back a second", 2026-11-18): a dropped connection that Media3 retries by itself.
    private val diagnostics = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
        override fun onLoadError(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, l: androidx.media3.exoplayer.source.LoadEventInfo,
            m: androidx.media3.exoplayer.source.MediaLoadData, e: java.io.IOException, wasCanceled: Boolean) =
            Log.w(TAG, "load error (retried by the player) ${tail(url)}: $e").let { }
        override fun onAudioUnderrun(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
            Log.w(TAG, "audio underrun ${elapsedSinceLastFeedMs} ms since last feed ${tail(url)}").let { }
        override fun onDroppedVideoFrames(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) =
            Log.w(TAG, "dropped $droppedFrames video frames ${tail(url)}").let { }
        override fun onAudioDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String,
            initializedTimestampMs: Long, initializationDurationMs: Long) {
            audioDecoderName = decoderName
            Log.i(TAG, "audio decoder $decoderName ($audioDecoder setting)")
        }
        override fun onVideoDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String,
            initializedTimestampMs: Long, initializationDurationMs: Long) { videoDecoderName = decoderName }
    }
    init { player.addAnalyticsListener(diagnostics) }
    private var audioDecoderName: String? = null
    private var videoDecoderName: String? = null

    /** #139 Stats for geeks (the live player's menu): shown over full screen until the app closes or it's turned off. */
    val showStats = MutableStateFlow(false)

    /** #139: what the stats panel shows, read every second. Technical terms, so English like other players' panels. */
    fun stats(): List<String> {
        val p = player
        val v = p.videoFormat
        val a = p.audioFormat
        fun mime(f: Format) = f.sampleMimeType?.substringAfter('/').orEmpty() + (f.codecs?.let { " ($it)" } ?: "")
        fun mbit(bps: Long) = "%.1f Mbit/s".format(java.util.Locale.ROOT, bps / 1_000_000.0)
        return listOfNotNull(
            v?.let { "Video ${it.width}x${it.height} ${mime(it)}" + (it.frameRate.takeIf { r -> r > 0 } ?: measuredFps)?.let { r -> " %.2f fps".format(java.util.Locale.ROOT, r) }.orEmpty() },
            v?.bitrate?.takeIf { it > 0 }?.let { "Video bitrate ${mbit(it.toLong())}" },
            videoDecoderName?.takeIf { v != null }?.let { "Video decoder $it" },
            p.videoDecoderCounters?.takeIf { v != null }?.let { "Frames shown ${it.renderedOutputBufferCount}, dropped ${it.droppedBufferCount}" },
            a?.let { "Audio ${mime(it)} ${it.channelCount} ch ${it.sampleRate} Hz" },
            audioDecoderName?.takeIf { a != null }?.let { "Audio decoder $it" },
            "Buffer %.1f s".format(java.util.Locale.ROOT, p.totalBufferedDuration / 1000.0),
            "Connection ${mbit(androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(context).bitrateEstimate)}",
        )
    }

    // #100: live .ts rarely states its frame rate; the median gap between the first frames' timestamps gives it.
    // 48 frames usually; ms-rounded stamps wait for 120 (2 s at 60 fps), so the rate isn't switched twice.
    private val frameTimes = LongArray(120)
    @Volatile private var frameCount = 0
    @Volatile private var measuredFps: Float? = null
    private val fpsMeter = androidx.media3.exoplayer.video.VideoFrameMetadataListener { pts, _, _, _ ->
        val n = frameCount
        if (n >= frameTimes.size) return@VideoFrameMetadataListener
        frameTimes[n] = pts; frameCount = n + 1
        val seen = frameTimes.copyOf(n + 1)
        if (n + 1 == 48 && !roughStamps(seen) || n + 1 == frameTimes.size && measuredFps == null)
            frameRateFrom(seen)?.let { fps -> handler.post { measuredFps = fps; readFormats() } }
    }
    private fun resetFormats() { frameCount = 0; measuredFps = null; _formats.value = StreamFormats.UNKNOWN }
    init { player.setVideoFrameMetadataListener(fpsMeter) }

    /** [login] fills the Xtream placeholders in [url] (saved links hold no login); [url] itself stays the key for comparisons. */
    /** [startMs]: a movie/episode starts there (resume), applied when the stream loads, also after the guard or a portal link. */
    /** [fallbackUrl]: played instead when [url] fails (catch-up's second link form), without the usual retries first. */
    /** [parallel]: a Plex/Jellyfin/Emby file, fetched over several connections (ParallelDataSource); never an IPTV provider. */
    /** [lengthMs]: catch-up's programme length; the item is cut there (a server's .ts can claim ~25 h, and the bar showed it). */
    fun play(url: String, userAgent: String?, login: Login? = null, vod: Boolean = false, drm: Drm? = null, startMs: Long = 0,
             fallbackUrl: String? = null, parallel: Boolean = false, lengthMs: Long = 0,
             subtitles: List<org.imdtv.iptvtv.data.source.SideSubtitle> = emptyList(), channelAudioDelayMs: Int? = null,
             /** A Dispatcharr channel: where live pause can be kept when Save live pause to is Dispatcharr. */ serverPause: ServerPauseTarget? = null) {
        serverTarget = serverPause
        sideSubs = subtitles
        channelDelayMs = channelAudioDelayMs
        fallback = fallbackUrl
        clipMs = lengthMs
        this.parallel = parallel
        play(url, userAgent, login, vod, drm, guarded = true, startMs)
    }
    private var fallback: String? = null
    /** #47: a media server's external subtitle files for the title passed to [play]. */
    private var sideSubs: List<org.imdtv.iptvtv.data.source.SideSubtitle> = emptyList()
    private var clipMs = 0L
    private var parallel = false
    private val readAheadBytes: Long get() {
        val m = android.app.ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(m)
        return readAheadFor(m.availMem, Runtime.getRuntime().maxMemory())
    }

    /** The playing channel's audio sync changed in the Player menu: applies now (the sink takes it when flushed). */
    fun setChannelAudioDelay(ms: Int?) {
        channelDelayMs = ms
        if (player.isCurrentMediaItemSeekable) player.seekTo(player.currentPosition) else start()
    }

        /** Asked before a provider stream starts (a recording may hold the login's only connection); true = not now. It
     *  gets a retry that plays without asking again. */
    var guard: ((retry: () -> Unit) -> Boolean)? = null

    private fun play(url: String, userAgent: String?, login: Login?, vod: Boolean, drm: Drm?, guarded: Boolean, startMs: Long = 0) {
        if (url == this.url && player.playbackState != Player.STATE_IDLE && !shiftChanged) { player.playWhenReady = true; return }
        shiftChanged = false
        if (guarded && guard?.invoke { play(url, userAgent, login, vod, drm, guarded = false, startMs) } == true) return
        startAt = startMs
        _liveHeld.value = false
        handler.removeCallbacks(retry)
        retries = 0
        shiftBroken = false
        audioOnlyRetried = false
        applyDecoder() // a new stream: a pending decoder change takes effect now, before playWhenReady is set on it
        player.playWhenReady = true
        player.setPlaybackSpeed(1f) // a movie's speed (its controls' Settings) isn't the next title's
        subtitleDelayMs = defaultSubtitleDelayMs // the controls' delay was for that title only
        foreignDecided = false
        this.vod = vod
        applySubtitles(player) // a new title follows the setting again, not the last title's subtitles-button choice
        this.url = url
        this.userAgent = userAgent
        this.login = login
        this.drm = drm
        resetFormats()
        tileLog("play (new stream)")
        Log.i(TAG, "play ${tail(url)}${if (vod) " (vod)" else ""}${drm?.let { " drm=${it.type}" }.orEmpty()}" +
            if (vod && sideSubs.isNotEmpty()) " + ${sideSubs.size} subtitle files ${sideSubs.joinToString { "${it.language}/${it.mime}" }}" else "")
        start()
        stall.reset()
        handler.removeCallbacks(watchdog)
        if (!vod) handler.postDelayed(watchdog, WATCH_MS)
    }

    // A tile waits longer: several streams share the box's bandwidth and CPU, so a tile freezes a moment when another starts.
    private val stall = if (tile != null) StallClock(TILE_START_STALL_MS, TILE_STALL_MS) else StallClock(START_STALL_MS, STALL_MS)
    // A live stream can freeze with no error (picture and sound stop); loading it again is what fixed it by hand.
    private val watchdog = object : Runnable {
        override fun run() {
            if (url == null || vod) return
            handler.postDelayed(this, WATCH_MS)
            // Paused for as long as is kept: goes on from there, before the picture's place is dropped.
            (shift as? ServerShift)?.let { s ->
                s.keepGoing()
                // Paused for the longest pause: goes on from the recording.
                if (!player.playWhenReady && (shiftState()?.first ?: 0) >= timeshiftMinutes * 60_000L - 5_000) shiftPause(false)
            }
            if (shift !is ServerShift && shift != null && !player.playWhenReady) shiftState()?.let { (behind, most) -> if (behind >= most - 5_000 && most > 60_000) { if (shift is Timeshift) shiftTo(0); player.playWhenReady = true } }
            // IDLE = a retry is pending; not playing = paused on purpose.
            if (player.playbackState == Player.STATE_IDLE || !player.playWhenReady) return stall.reset()
            // A tile still loading isn't frozen: reloading it only made the others wait more (a dead one ends in a read timeout).
            if (tile != null && player.playbackState == Player.STATE_BUFFERING) return stall.reset()
            if (stall.update(player.currentPosition, android.os.SystemClock.elapsedRealtime())) {
                Log.w(TAG, "stalled in ${arrayOf("?", "IDLE", "BUFFERING", "READY", "ENDED")[player.playbackState]}, reloading ${tail(url)}")
                tileLog("frozen ${(if (tile != null) TILE_STALL_MS else STALL_MS) / 1000}s while READY: reloading (watchdog)")
                stall.reset() // the reconnect gets the start limit, or a slow provider would be reloaded in a loop
                (shift as? ServerShift)?.takeIf { it.onRecording }?.let { s -> s.wantBehind = shiftState()?.first; loadRecording(s) } ?: start()
            }
        }
    }

    /** Loads the current [url]; a portal link is resolved first, and dropped if another stream was asked for meanwhile. */
    private fun start() {
        val url = url ?: return
        resolving?.cancel()
        if (!isStalkerLink(url)) return load(url)
        closeShift()
        player.stop() // the last stream mustn't keep playing (or hold the connection) while the portal answers
        resolving = scope.launch {
            val real = try { resolveLink(url) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                Log.w(TAG, "link not resolved ${tail(url)}: $e")
                // In a retry the portal may be down with the stream: keep retrying (asking it again) like any lost stream.
                if (this@PlayerManager.url == url && (retries == 0 || !scheduleRetry()))
                    fail(e.message ?: context.getString(R.string.live_err_no_stream_link), e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
                return@launch
            }
            if (this@PlayerManager.url == url) load(real)
        }
    }

    /** [address]: the saved link, or what a portal link resolved to. */
    private fun load(address: String) {
        // Headers on the link (M3U #EXTVLCOPT or Kodi "url|User-Agent=…") win over the playlist's user agent.
        val req = org.imdtv.iptvtv.data.source.streamRequest(address, userAgent, login)
        // Some providers send live streams in bursts ~10 s apart: Media3's 8 s default dropped the connection in each gap.
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(READ_TIMEOUT_MS)
        req.headers["User-Agent"]?.let { http.setUserAgent(it) }
        (req.headers - "User-Agent").takeIf { it.isNotEmpty() }?.let { http.setDefaultRequestProperties(it) }
        val spec = try { drm?.let(::drmSpec) } catch (e: DrmException) {
            return fail((e.uiText(context) ?: e.message!!), e, PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED)
        }
        // A live .ts stream reconnects by itself when the provider ends or stalls the connection (LiveTsDataSource).
        val liveTs = !vod && spec == null && android.net.Uri.parse(req.url).lastPathSegment?.endsWith(".ts", ignoreCase = true) == true
        closeShift()
        // Stalker portals' usual link (live.php?…&extension=ts) is one too, for live pause only.
        val shiftTs = liveTs || !vod && spec == null && android.net.Uri.parse(req.url).let { it.isHierarchical && it.getQueryParameter("extension").equals("ts", ignoreCase = true) }
        // Live pause (#79) keeps HLS channels too, through a playlist of its own.
        val liveHls = !vod && spec == null && androidx.media3.common.util.Util.inferContentType(android.net.Uri.parse(req.url)) == C.CONTENT_TYPE_HLS
        // Save live pause to: Dispatcharr. Its own channels pause on the server; others keep live pause on this box (said once).
        val toServer = shiftPlace == ShiftPlace.Server && (shiftTs || liveHls) && timeshiftMinutes > 0 && tile == null
        val onServer = serverTarget?.takeIf { toServer }?.let { t -> serverPause?.let { ServerShift(t, it, scope, timeshiftMinutes) } }
        if (toServer && onServer == null && !serverNoted) { serverNoted = true; _shiftNotes.tryEmit(ShiftNote.NotServerChannel) }
        if (onServer != null) shift = onServer
        val keepBytes = if ((shiftTs || liveHls) && timeshiftMinutes > 0 && !shiftBroken && onServer == null) shiftRoom() else 0L
        if ((shiftTs || liveHls) && timeshiftMinutes > 0 && keepBytes == 0L && !shiftBroken) Log.i(TAG, "live pause: not enough free storage")
        val upstream = when {
            keepBytes > 0 && liveHls -> {
                val meter = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(context)
                http.setTransferListener(meter)
                lateinit var hls: HlsShift
                hls = HlsShift(newShiftFiles(), http, android.net.Uri.parse(req.url), timeshiftMinutes * 60_000L, keepBytes,
                    { meter.bitrateEstimate }, { handler.post { if (shift === hls) { Log.i(TAG, "live pause: not on this stream"); start() } } })
                shift = hls.start()
                androidx.media3.datasource.DataSource.Factory { hls.source() }
            }
            keepBytes > 0 -> {
                val ts = Timeshift(newShiftFiles(), LiveTsDataSource(http.createDataSource(), retries = 8),
                    androidx.media3.datasource.DataSpec(android.net.Uri.parse(req.url)), timeshiftMinutes * 60_000L, keepBytes).start()
                shift = ts
                shiftBase = null
                androidx.media3.datasource.DataSource.Factory { TimeshiftDataSource(ts, shiftFrom) }
            }
            liveTs -> androidx.media3.datasource.DataSource.Factory { LiveTsDataSource(http.createDataSource()) }
            // A file on a network share playlist (#27), read with that playlist's login.
            req.url.startsWith("smb://") -> { val l = login
                androidx.media3.datasource.DataSource.Factory { org.imdtv.iptvtv.recording.SmbDataSource { org.imdtv.iptvtv.recording.SmbSettings("", "", "", l?.username.orEmpty(), l?.password.orEmpty()) } } }
            parallel && vod && spec == null && req.url.startsWith("http") -> androidx.media3.datasource.DataSource.Factory { ParallelDataSource(http, aheadBytes = readAheadBytes) }
            else -> http
        }
        // #50: a live .ts whose PMT declares no captions (IPTV restreams drop it) got no caption track; HLS already gets CC1.
        val factory = if (vod) DefaultMediaSourceFactory(DefaultDataSource.Factory(context, upstream))
            else DefaultMediaSourceFactory(DefaultDataSource.Factory(context, upstream),
                androidx.media3.extractor.DefaultExtractorsFactory().setTsSubtitleFormats(LIVE_CAPTIONS))
        spec?.let { factory.setDrmSessionManagerProvider(drmSessions(it, http)) }
        // A stream format with no module in the app (e.g. Smooth Streaming) throws here: report it, don't crash.
        val source = try {
            factory.createMediaSource(mediaItem(if (shift is HlsShift) "${HlsShift.ROOT}/index.m3u8" else req.url, spec))
        } catch (e: IllegalStateException) {
            Log.w(TAG, "unsupported stream format ${tail(url)}", e)
            return fail(context.getString(R.string.live_err_unsupported_format), e, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
        }
        if (shift is Timeshift) shiftSource = { factory.createMediaSource(mediaItem(req.url, spec)) }
        val at = startAt; startAt = 0 // once: a later reload of this stream (retry) is not a resume
        if (at > 0) player.setMediaSource(source, at) else player.setMediaSource(source)
        player.prepare()
    }
    private var startAt = 0L

    /** #79 Live pause: minutes of the live channel kept on disk, 0 = off. Applies from the next stream. */
    var timeshiftMinutes = 0
        // Switched on or off with a channel playing: going back to that channel starts it again, with or without live pause (user, 2 Dec).
        set(v) { if (v != field && url != null && !vod) shiftChanged = true; field = v }
    private var shiftChanged = false
    private val shiftDir = java.io.File(context.cacheDir, "timeshift")
    private var shift: LiveBuffer? = null
        set(v) { field = v; _shifting.value = v != null }
    private val _shifting = MutableStateFlow(false)
    /** The channel playing can be paused and rewound. */
    val shifting: StateFlow<Boolean> = _shifting
    /** Storage failed while saving this stream: it plays without a buffer until another one is asked for. */
    private var shiftBroken = false
    private var shiftFrom = 0L // the byte the player's source starts at, and when that arrived
    private var shiftBase: Long? = null
    private var shiftSource: (() -> androidx.media3.exoplayer.source.MediaSource)? = null

    /** Settings › Playback › Live pause › Save to (#131). Applies from the next stream. */
    var shiftPlace: ShiftPlace = ShiftPlace.Internal

    /** Live pause on a Dispatcharr server: the server's side (set by the app container), and this stream's channel there. */
    var serverPause: ServerPauseApi? = null
    private var serverTarget: ServerPauseTarget? = null
    private var serverNoted = false
    private val _shiftNotes = kotlinx.coroutines.flow.MutableSharedFlow<ShiftNote>(extraBufferCapacity = 2)
    /** Things live pause tells the viewer: kept on this box instead, or the server's pause failed (back to live?). */
    val shiftNotes: kotlinx.coroutines.flow.SharedFlow<ShiftNote> = _shiftNotes
    private fun localShiftDir() = (shiftPlace as? ShiftPlace.Folder)?.let { java.io.File(it.dir, "timeshift") } ?: shiftDir

    /** The last channel's files are still being deleted after a zap: they count as free. */
    private fun shiftRoom(): Long {
        // shortcut: a share's free space isn't asked (a network call, and this runs on the main thread); the minutes are the limit
        // and a full share stops live pause like full storage does. Ask it from the saving thread if shares fill up.
        if (shiftPlace is ShiftPlace.Smb) return 1L shl 40
        val dir = localShiftDir()
        val free = generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: 0L
        return shiftRoom(free + dir.walkBottomUp().sumOf { it.takeIf(java.io.File::isFile)?.length() ?: 0L })
    }

    private fun newShiftFiles(): ShiftFiles = when (val p = shiftPlace) {
        is ShiftPlace.Smb -> SmbShiftFiles(p.settings, p.box, "${System.nanoTime()}")
        else -> LocalShiftFiles(java.io.File(localShiftDir(), "${System.nanoTime()}"))
    }

    private fun closeShift() {
        stopScan()
        shift?.let { if (it.broken) { Log.w(TAG, "live pause: can't be kept, playing without it"); shiftBroken = true }; it.close() }
        shift = null; shiftSource = null; shiftBase = null; shiftFrom = 0
    }

    /** When what is on screen arrived. */
    private fun shiftPlayhead(): Long? = (shiftBase ?: (shift as? Timeshift)?.began)?.plus(player.currentPosition)

    /** How far behind live the picture is, and how far back it can go (both ms behind now); null = no live pause here. */
    fun shiftState(now: Long = System.currentTimeMillis()): Pair<Long, Long>? {
        (shift as? ServerShift)?.let { s ->
            if (!s.onRecording) return s.pausedAt?.let { (now - it).coerceAtLeast(0).let { b -> b to b } } ?: (0L to 0L)
            val w = hlsWindow() ?: return s.wantBehind?.let { it to it }
            // The recording's end is a segment (4 s) or so behind live; it can't be rewound past the longest pause.
            val most = minOf(w.durationMs + SERVER_EDGE_MS, timeshiftMinutes * 60_000L)
            return (w.durationMs + SERVER_EDGE_MS - player.currentPosition).coerceAtLeast(0) to most
        }
        (shift as? HlsShift)?.let { s ->
            val w = hlsWindow() ?: return null
            // The player's normal place is three segments from the end, and the end is up to one old.
            val most = w.durationMs + (now - s.edgeAt) - 4 * s.targetMs
            return (most - player.currentPosition).coerceAtLeast(0) to most.coerceAtLeast(0)
        }
        val at = shiftPlayhead() ?: return null
        return (now - at).coerceAtLeast(0) to (now - ((shift as? Timeshift)?.oldest ?: return null))
    }

    fun shiftPause(on: Boolean) {
        if (shift == null) return
        stopScan()
        (shift as? ServerShift)?.let { s ->
            view?.keepScreenOn = true
            when {
                s.onRecording -> player.playWhenReady = !on
                on -> { player.playWhenReady = false; if (s.pausedAt == null) s.pausedAt = System.currentTimeMillis(); askRecording(s) }
                s.pausedAt != null -> toRecording(s, System.currentTimeMillis() - s.pausedAt!!)
                else -> player.playWhenReady = true
            }
            return
        }
        player.playWhenReady = !on
        view?.keepScreenOn = true // the screensaver would stop the app, and the buffer with it
    }

    /** Moves the picture by [ms] (- = back), within what is kept; forward at most to live. */
    fun shiftBy(ms: Long) {
        stopScan()
        moveBy(ms)
    }
    private fun moveBy(ms: Long) {
        (shift as? ServerShift)?.let { s ->
            if (s.onRecording) return hlsSeek(player.currentPosition + ms)
            val behind = (shiftState()?.first ?: 0L) - ms
            // Held on the live picture: back goes into the recording; forward to live is just live.
            return if (s.pausedAt != null && behind > LIVE_MS) toRecording(s, behind) else shiftToLive()
        }
        if (shift is HlsShift) return hlsSeek(player.currentPosition + ms)
        shiftPlayhead()?.let { shiftTo(it + ms) } }
    fun shiftToLive() {
        stopScan()
        // From a server's recording: the live stream again (its pause recording goes with the old ServerShift).
        (shift as? ServerShift)?.let { s -> if (s.onRecording || s.pausedAt != null) { player.playWhenReady = true; return start() } }
        if (shift is HlsShift) hlsSeek(Long.MAX_VALUE) else shiftTo(Long.MAX_VALUE); player.playWhenReady = true
    }

    /**
     * Moves the picture to [behindMs] behind live (the seek bar's OK or let-go), within what is kept: one jump whatever the
     * distance, so holding a key doesn't reload the stream at every step.
     */
    fun shiftSeekBehind(behindMs: Long) {
        val (behind, most) = shiftState() ?: return
        val to = behindMs.coerceIn(0, most)
        if (to <= LIVE_MS) return shiftToLive()
        stopScan()
        moveBy(behind - to)
        player.playWhenReady = true
    }

    /** Asks the server for the pause's recording; a failure is offered as "back to live". */
    private fun askRecording(s: ServerShift) {
        val r = s.recording()
        scope.launch {
            try { r.await() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                Log.w(TAG, "live pause: the server didn't record: ${e.javaClass.simpleName}")
                if (shift === s) serverFailed(e)
            }
        }
    }

    /** Plays the pause's recording from [behind] ms behind live (once the server has it). */
    private fun toRecording(s: ServerShift, behind: Long) {
        val r = s.recording()
        s.wantBehind = behind
        scope.launch {
            try { r.await() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { if (shift === s) serverFailed(e); return@launch }
            if (shift !== s) return@launch
            s.onRecording = true
            s.reloads = 0
            loadRecording(s)
        }
    }

    /** The recording's growing playlist, with the API key; where to start is set once the playlist is read ([serverSeekPending]). */
    private fun loadRecording(s: ServerShift) {
        val r = s.rec ?: return
        handler.removeCallbacks(retry)
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(15_000).setReadTimeoutMs(READ_TIMEOUT_MS)
            .setDefaultRequestProperties(mapOf("X-API-Key" to s.target.key))
        val item = MediaItem.Builder().setUri(org.imdtv.iptvtv.data.source.DispatcharrDvr.hlsUrl(s.target.base, r.id))
            .setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8).build()
        Log.i(TAG, "live pause: from the server's recording, ${(s.wantBehind ?: 0) / 1000} s behind ${tail(url)}")
        player.setMediaSource(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http)).createMediaSource(item))
        player.prepare()
        stall.reset()
    }

    private fun serverSeekPending() {
        val s = shift as? ServerShift ?: return
        val behind = s.wantBehind ?: return
        if (!s.onRecording) return
        val w = hlsWindow() ?: return
        s.wantBehind = null
        player.seekTo((w.durationMs + SERVER_EDGE_MS - behind).coerceIn(0, w.durationMs))
        player.playWhenReady = true
    }

    /** True when the error was the server pause's own and is handled: its first segments not there yet, or the pause given up. */
    private fun serverError(s: ServerShift, error: PlaybackException): Boolean {
        // Held on the live picture: the live stream may let go while paused; the recording takes over on Play.
        if (!s.onRecording) return s.pausedAt != null
        val young = System.currentTimeMillis() - s.askedAt < 60_000
        if (young && s.reloads++ < 15) {
            if (s.wantBehind == null) s.wantBehind = shiftState()?.first
            handler.postDelayed({ if (shift === s) loadRecording(s) }, 2_000)
            return true
        }
        val ended = s.rec?.let { System.currentTimeMillis() >= it.end } == true
        Log.w(TAG, "live pause: the server's recording failed (${error.errorCodeName})")
        if (ended) { _shiftNotes.tryEmit(ShiftNote.ServerEnded); shiftToLive() } else serverFailed(error)
        return true
    }

    private fun serverFailed(e: Exception) {
        player.playWhenReady = false
        _shiftNotes.tryEmit(ShiftNote.ServerFailed(serverProblem(e)))
    }

    private fun serverProblem(e: Throwable?): String = when (val c = e?.let { generateSequence(it) { x -> x.cause }.firstOrNull { x -> x is org.imdtv.iptvtv.data.source.DispatcharrException || x is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException } }) {
        is org.imdtv.iptvtv.data.source.DispatcharrException -> context.getString(c.resId, *c.args.toTypedArray())
        is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException -> context.getString(when (c.responseCode) {
            401 -> R.string.vod_rec_srv_bad_key; 403 -> R.string.vod_rec_srv_not_allowed; else -> R.string.shift_srv_stopped })
        else -> context.getString(R.string.shift_srv_offline)
    }

    private val _scan = MutableStateFlow(0)
    /** Rewind (-) or fast-forward (+) speed, 0 = none (user, 2 Dec: instead of 30 s jumps). */
    val scan: StateFlow<Int> = _scan

    /** A press of rewind ([dir] -1) or fast-forward (+1): 2x, then 3x, 4x. */
    fun shiftScan(dir: Int) = setScan(nextScan(_scan.value, dir))

    /** Held: [speed] (signed) until let go, then plays on from there. */
    /** #140: rewinding live reached the oldest moment kept ([behindMs] behind live; 0 = no live pause): the guide's catch-up takes over. */
    var onRewindPastStart: ((behindMs: Long) -> Unit)? = null

    fun setScan(speed: Int) {
        if (shift == null) { if (speed < 0 && !vod) onRewindPastStart?.invoke(0); return }
        (shift as? ServerShift)?.takeIf { !it.onRecording }?.let { s ->
            // Not on the recording yet: rewind starts it (from where the pause held); nothing kept = catch-up as without live pause.
            if (speed < 0) { if (s.pausedAt != null) toRecording(s, System.currentTimeMillis() - s.pausedAt!!) else if (!vod) onRewindPastStart?.invoke(0) }
            else if (speed > 0) shiftToLive()
            return
        }
        handler.removeCallbacks(scanTick)
        _scan.value = speed
        // Forward plays faster; back can't be played, so it steps back each tick while paused.
        player.setPlaybackSpeed(if (speed > 0) speed.toFloat() else 1f)
        player.playWhenReady = speed >= 0
        // Each step aims from here: one from where the last landed would add up the cut points it lands on (5x for 2x).
        scanAt = if (speed < 0) (if (windowed()) player.currentPosition else shiftPlayhead()) else null
        if (speed != 0) handler.postDelayed(scanTick, SCAN_TICK_MS)
    }

    private var scanAt: Long? = null

    private fun stopScan() {
        if (_scan.value == 0) return
        handler.removeCallbacks(scanTick); _scan.value = 0; player.setPlaybackSpeed(1f)
    }

    private val scanTick = object : Runnable {
        override fun run() {
            val speed = _scan.value
            val (behind, most) = shiftState() ?: return setScan(0)
            // At live, or at the oldest kept: plays on normally from there.
            if (speed < 0 && behind >= most - 5_000) { setScan(0); onRewindPastStart?.invoke(behind); return }
            if (speed > 0 && behind <= LIVE_MS + SCAN_TICK_MS * speed) return setScan(0)
            if (speed < 0) scanAt?.let { at -> (at + speed * SCAN_TICK_MS).also { scanAt = it; if (windowed()) hlsSeek(it) else shiftTo(it) } }
            handler.postDelayed(this, SCAN_TICK_MS)
        }
    }

    /** The live window the player has of an HLS channel: everything kept. */
    private fun hlsWindow(): androidx.media3.common.Timeline.Window? =
        player.currentTimeline.takeIf { !it.isEmpty }?.getWindow(0, androidx.media3.common.Timeline.Window())?.takeIf { it.isLive && it.durationMs != C.TIME_UNSET }

    /** The picture moves by seeking in the player's live window (HLS kept here, or a server's recording). */
    private fun windowed() = shift is HlsShift || (shift as? ServerShift)?.onRecording == true

    private fun hlsSeek(to: Long) {
        val w = hlsWindow() ?: return
        // Not the very oldest segment: it may be dropped before it is read. A server's recording: not past the longest pause.
        val oldest = (shift as? HlsShift)?.targetMs ?: (w.durationMs - timeshiftMinutes * 60_000L).coerceAtLeast(0)
        if (to >= w.defaultPositionMs) player.seekToDefaultPosition() else player.seekTo(to.coerceAtLeast(minOf(oldest, w.defaultPositionMs)))
        stall.reset()
        Log.i(TAG, "live pause: ${(shiftState()?.first ?: 0) / 1000} s behind ${tail(url)}")
    }

    private fun shiftTo(time: Long) {
        val s = shift as? Timeshift ?: return
        val live = System.currentTimeMillis() - LIVE_MS // enough data to start at once
        val (offset, at) = s.at(time.coerceAtMost(live)) ?: return
        shiftFrom = offset; shiftBase = at
        Log.i(TAG, "live pause: ${(System.currentTimeMillis() - at) / 1000} s behind ${tail(url)}")
        player.setMediaSource((shiftSource ?: return)())
        player.prepare()
        stall.reset()
    }

    /** Ends the start of the current stream with [message] shown to the user (see [StreamProblem]). */
    private fun fail(message: String, cause: Throwable?, code: Int) {
        val failed = url
        url = null
        closeShift()
        player.stop(); player.clearMediaItems()
        if (failover?.invoke(failed) != true) _errors.tryEmit(PlaybackException(message, StreamProblem(message, cause), code))
    }

    private fun mediaItem(uri: String, spec: DrmSpec?): MediaItem = MediaItem.Builder().setUri(uri).apply {
        if (vod && sideSubs.isNotEmpty()) setSubtitleConfigurations(sideSubs.map {
            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(withLogin(it.url, login))).setMimeType(it.mime)
                .setLanguage(it.language).setLabel(it.label).build()
        })
        if (clipMs > 0) setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(clipMs).build())
        spec ?: return@apply
        setDrmConfiguration(MediaItem.DrmConfiguration.Builder(if (spec.scheme == DrmScheme.WIDEVINE) C.WIDEVINE_UUID else C.CLEARKEY_UUID).apply {
            // The playlist's licence server wins over one named in the manifest, as in Kodi.
            spec.licenseUrl?.let { setLicenseUri(it); setForceDefaultLicenseUri(true) }
            setLicenseRequestHeaders(spec.headers)
        }.build())
    }.build()

    /** ClearKey keys from the playlist are answered locally; a licence server is asked with the stream's headers. */
    private fun drmSessions(spec: DrmSpec, http: DefaultHttpDataSource.Factory): DrmSessionManagerProvider =
        spec.keysJson?.let { keys ->
            DrmSessionManagerProvider {
                DefaultDrmSessionManager.Builder().setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                    .build(LocalMediaDrmCallback(keys.toByteArray()))
            }
        } ?: DefaultDrmSessionManagerProvider().apply { setDrmHttpDataSourceFactory(http) }

    /** Network-share login for smb:// recordings (set by the app container). */
    var smbSettings: () -> org.imdtv.iptvtv.recording.SmbSettings = { org.imdtv.iptvtv.recording.SmbSettings("", "", "", "", "") }

    /** A recording (file path or smb://) from [startMs]; no guard: it uses no provider connection. */
    /** [headers]: a Dispatcharr server recording's API key (kept for a reload of the same address). */
    fun playRecording(location: String, startMs: Long, headers: Map<String, String> = emptyMap()) {
        fallback = null; clipMs = 0; channelDelayMs = null
        serverTarget = null
        subtitleDelayMs = defaultSubtitleDelayMs; foreignDecided = false
        handler.removeCallbacks(retry)
        resolving?.cancel()
        retries = 0
        applyDecoder()
        player.playWhenReady = true
        this.vod = true
        applySubtitles(player)
        this.url = location
        this.userAgent = null
        this.login = null
        this.drm = null
        this.recordingHeaders = headers
        closeShift()
        resetFormats()
        val smb = location.startsWith("smb://")
        val web = location.startsWith("http://") || location.startsWith("https://")
        val factory: androidx.media3.datasource.DataSource.Factory = when {
            smb -> androidx.media3.datasource.DataSource.Factory { org.imdtv.iptvtv.recording.SmbDataSource(smbSettings) }
            web -> androidx.media3.datasource.DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true).setDefaultRequestProperties(headers)
            else -> DefaultDataSource.Factory(context)
        }
        val uri = if (smb || web) android.net.Uri.parse(location) else android.net.Uri.fromFile(java.io.File(location))
        player.setMediaSource(androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(uri)))
        player.prepare()
        if (startMs > 0) player.seekTo(startMs)
    }

    private var recordingHeaders: Map<String, String> = emptyMap()

    private fun reload(u: String, userAgent: String?, login: Login?, vod: Boolean, drm: Drm?, positionMs: Long?) {
        if (org.imdtv.iptvtv.recording.isRecordingLocation(u)) playRecording(u, positionMs ?: 0, recordingHeaders)
        else play(u, userAgent, login, vod, drm, startMs = positionMs ?: 0)
    }

    /** Moves the player to [view] without re-preparing, so playback continues uninterrupted. */
    fun attach(view: PlayerView) {
        Log.i(TAG, "attach ${view.hashCode()} (was ${this.view?.hashCode()}, window ${view.isAttachedToWindow})")
        tileLog("surface attached")
        if (this.view === view) return
        // Compose sizes the view while drawing, after the pre-draw where a SurfaceView makes its surface: on a still screen no next
        // frame came, and full screen stayed black until a key (2 Dec). A size change asks for that frame.
        view.videoSurfaceView?.addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) v.post(v::invalidate) }
        attachedAt = android.os.SystemClock.elapsedRealtime()
        PlayerView.switchTargetView(player, this.view, view)
        this.view?.keepScreenOn = false
        this.view = view
        view.subtitleView?.applyLook(subtitleLook, subtitlesLifted)
        view.keepScreenOn = player.isPlaying
    }

    fun detach(view: PlayerView) {
        Log.i(TAG, "detach ${view.hashCode()} (current ${this.view?.hashCode()})")
        tileLog("surface detached")
        if (this.view !== view) return
        view.player = null
        view.keepScreenOn = false
        this.view = null
    }

    /** Stops the TV screensaver (which would also stop playback via onStop) only while video plays. */
    fun onPlayingChanged(isPlaying: Boolean) { view?.keepScreenOn = isPlaying || shift != null && !player.playWhenReady }

    /** The stream playing now, or the one [toForeground] will resume. */
    val currentUrl: String? get() = url ?: resume?.url

    private data class Resume(val url: String, val userAgent: String?, val login: Login?, val positionMs: Long?, val vod: Boolean, val drm: Drm?)
    private var login: Login? = null
    private var drm: Drm? = null
    private var resume: Resume? = null

    /** Releases the provider connection (accounts allow only 1–2) when the app leaves the screen. */
    fun toBackground() {
        val u = url ?: return
        val vod = player.isCurrentMediaItemSeekable && player.duration != C.TIME_UNSET
        resume = Resume(u, userAgent, login, if (vod) player.currentPosition else null, this.vod, drm)
        stop()
    }

    /** Live restarts at the live edge; VOD continues where it was. */
    fun toForeground() {
        val r = resume ?: return
        resume = null
        reload(r.url, r.userAgent, r.login, r.vod, r.drm, r.positionMs)
    }

    /**
     * Live pause. There's no timeshift buffer (IPTV streams here are plain live TS/HLS, and the app keeps none), so
     * pausing live lets go of the stream (and the provider's connection); the last frame stays on screen. [rejoinLive]
     * starts it again at the live edge.
     */
    private val _liveHeld = MutableStateFlow(false)
    val liveHeld: StateFlow<Boolean> = _liveHeld

    fun holdLive() {
        if (url == null || vod) return
        handler.removeCallbacks(retry)
        player.pause()
        player.stop()
        _liveHeld.value = true
    }

    fun rejoinLive() {
        if (!_liveHeld.value) return
        _liveHeld.value = false
        player.playWhenReady = true
        start()
    }

    /** Called before every stop (Back, the app leaving the screen, a tab change) while the stream is still loaded. */
    var beforeStop: () -> Unit = {}

    /** #65: a Multi-Watch tile's player goes with its tile. */
    fun release() { tileLog("release"); stop(); scope.cancel(); player.release() }

    /** Multiview: the tile you hear (1) or a muted one (0). Volume only: the stream isn't touched. */
    fun setVolume(v: Float) { if (player.volume != v) { tileLog("volume $v"); player.volume = v } }

    /** #65: the stream [toBackground] saved isn't wanted back (Multi-Watch closed by picking another channel). */
    fun forgetResume() { resume = null }

    fun stop() {
        if (url != null) tileLog("stop")
        _liveHeld.value = false
        fallback = null; clipMs = 0
        beforeStop()
        closeShift()
        handler.removeCallbacks(retry)
        handler.removeCallbacks(watchdog)
        resolving?.cancel()
        retries = 0
        url = null
        resetFormats()
        player.stop()
        player.clearMediaItems()
        applyDecoder()
    }

    private companion object {
        const val MAX_RETRIES = 3
        /** Longer than the gaps of providers that send in bursts, short enough that a dead stream is retried within the buffer. */
        const val READ_TIMEOUT_MS = 20_000
        const val LIVE_MS = 4_000L
        /** A Dispatcharr recording's playlist ends about a segment (4 s) and a reload behind what is live. */
        const val SERVER_EDGE_MS = 6_000L
        const val SCAN_TICK_MS = 500L
        const val WATCH_MS = 2_000L
        /** A stream that played and froze; longer than a normal live rebuffer. */
        const val STALL_MS = 5_000L
        /** A stream that never started: longer than a slow provider's connect. */
        const val START_STALL_MS = 12_000L
        const val TAG = "IptvPlayer"
        const val TILE_TAG = "IptvTile"
        /** Multiview tile buffers: 5–15 s, starting after 1.5 s (3 s after a stall), at most 8 MiB. */
        const val TILE_MIN_BUFFER_MS = 5_000
        const val TILE_MAX_BUFFER_MS = 15_000
        const val TILE_START_MS = 1_500
        const val TILE_REBUFFER_MS = 3_000
        const val TILE_BUFFER_BYTES = 8 shl 20
        /** A tile frozen while READY this long is reloaded (never while it's loading); one that never started, longer. */
        const val TILE_STALL_MS = 15_000L
        const val TILE_START_STALL_MS = 30_000L
        /** Decoder failures (init, query, decoding, format beyond it, unsupported, resources reclaimed). */
        val DECODER_ERRORS = 4001..4006
        /** Software decoders first (a tile whose hardware one failed). */
        val SOFTWARE_FIRST = androidx.media3.exoplayer.mediacodec.MediaCodecSelector { mime, secure, tunneling ->
            androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedBy { if (it.softwareOnly) 0 else 1 }
        }
        /** Last path segment only: Xtream URLs carry the username and password. */
        fun tail(url: String?) = url?.substringBefore('|')?.substringAfterLast('/') // headers may hold tokens too
    }
}

/**
 * Subtitle track selection for the Subtitles setting: on → only a track in [language]; off → none. Either way a track
 * the file flags default is not picked by itself (it may be any language), forced tracks still are, and the last
 * title's subtitles-button choice is dropped.
 */
fun subtitleParams(base: TrackSelectionParameters, on: Boolean, language: String): TrackSelectionParameters =
    base.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        .setSelectUndeterminedTextLanguage(false)
        .setPreferredTextLanguage(if (on) language else null)
        .build()

/** Live with "Subtitles on live TV": the subtitle language, also taking tracks with no language (live CEA-608 is often "und"). */
fun liveSubtitleParams(base: TrackSelectionParameters, language: String): TrackSelectionParameters =
    subtitleParams(base, true, language).buildUpon().setSelectUndeterminedTextLanguage(true).build()

/** Live with "Subtitles on live TV" off: no text track at all. Media3's defaults still picked TV-language, forced and
 *  caption-setting tracks (users saw subtitles with the setting off, 2026-11-18). */
fun liveOffParams(base: TrackSelectionParameters): TrackSelectionParameters =
    base.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()

/** True once the playback position hasn't moved for [startMs] (before it first moves) or [playingMs] (after); then it
 *  starts counting again. */
class StallClock(private val startMs: Long, private val playingMs: Long) {
    private var pos = Long.MIN_VALUE
    private var since = 0L
    private var played = false
    fun reset() { pos = Long.MIN_VALUE; played = false }
    fun update(positionMs: Long, nowMs: Long): Boolean {
        if (positionMs != pos) { played = pos != Long.MIN_VALUE; pos = positionMs; since = nowMs; return false }
        if (nowMs - since < if (played) playingMs else startMs) return false
        since = nowMs
        return true
    }
}

/** A start failure with a message meant for the user (bad DRM data, a portal link that couldn't be fetched). */
class StreamProblem(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The text the player shows for [e]. */
fun playErrorText(context: Context, e: PlaybackException): String = (e.cause as? StreamProblem)?.message ?: when (e.errorCode) {
    in 6000..6999 -> context.getString(R.string.live_err_drm, e.errorCodeName)
    else -> e.errorCodeName
}

/**
 * Media3's video renderer with the stream's pixel aspect ratio kept. On Android 11+ Media3 takes the decoder's
 * sar-width/sar-height over the stream's; decoders on some boxes (Thomson 140, Kickpi KP1, issue #1) report 1:1 for
 * anamorphic SD, so 16:9 SD at 720x576 showed as ~5:4 with bars.
 */
@OptIn(UnstableApi::class)
private class StreamAspectVideoRenderer(
    context: Context, adapters: androidx.media3.exoplayer.mediacodec.MediaCodecAdapter.Factory, selector: MediaCodecSelector,
    joiningMs: Long, fallback: Boolean, handler: Handler, listener: VideoRendererEventListener,
) : androidx.media3.exoplayer.video.MediaCodecVideoRenderer(context, adapters, selector, joiningMs, fallback, handler, listener,
    DefaultRenderersFactory.MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY) {
    override fun onOutputFormatChanged(format: Format, mediaFormat: android.media.MediaFormat?) {
        if (mediaFormat != null && android.os.Build.VERSION.SDK_INT >= 29 && decoderSarIsSquare(mediaFormat) && format.pixelWidthHeightRatio != 1f) {
            mediaFormat.removeKey(SAR_W); mediaFormat.removeKey(SAR_H)
        }
        super.onOutputFormatChanged(format, mediaFormat)
    }
    // NVIDIA Shield, channel to channel: the decoder kept from a 1080p channel refused the SD one's size ("Wrong cropped rect (0, 0, 1920, 1080)
    // vs. frame (1024, 576)") and showed green and stale pictures (#76): a new size gets a new decoder.
    override fun canReuseCodec(codecInfo: androidx.media3.exoplayer.mediacodec.MediaCodecInfo, oldFormat: Format, newFormat: Format): androidx.media3.exoplayer.DecoderReuseEvaluation =
        if (codecInfo.name.startsWith("OMX.Nvidia") && (oldFormat.width != newFormat.width || oldFormat.height != newFormat.height))
            androidx.media3.exoplayer.DecoderReuseEvaluation(codecInfo.name, oldFormat, newFormat, androidx.media3.exoplayer.DecoderReuseEvaluation.REUSE_RESULT_NO,
                androidx.media3.exoplayer.DecoderReuseEvaluation.DISCARD_REASON_WORKAROUND)
        else super.canReuseCodec(codecInfo, oldFormat, newFormat)
    private fun decoderSarIsSquare(m: android.media.MediaFormat) =
        m.containsKey(SAR_W) && m.containsKey(SAR_H) && m.getInteger(SAR_W) == m.getInteger(SAR_H)
    private companion object { const val SAR_W = "sar-width"; const val SAR_H = "sar-height" }
}

/** A subtitle file to load beside a stream (Stremio subtitle add-ons): its URL and language code (ISO 639-1/-2, or any text). */
data class ExternalSubtitle(val url: String, val language: String) {
    /** The format from the file name; SubRip when it doesn't say (subtitle add-ons mostly serve .srt without one). */
    fun mimeType(): String {
        val path = android.net.Uri.parse(url).lastPathSegment.orEmpty().lowercase()
        return when {
            path.endsWith(".vtt") -> androidx.media3.common.MimeTypes.TEXT_VTT
            path.endsWith(".ass") || path.endsWith(".ssa") -> androidx.media3.common.MimeTypes.TEXT_SSA
            path.endsWith(".ttml") || path.endsWith(".dfxp") || path.endsWith(".xml") -> androidx.media3.common.MimeTypes.APPLICATION_TTML
            else -> androidx.media3.common.MimeTypes.APPLICATION_SUBRIP
        }
    }

    /** As a side subtitle for [PlayerManager.play]: the language's own name ("English") as its label, or what the add-on sent. */
    fun side() = org.imdtv.iptvtv.data.source.SideSubtitle(url, mimeType(), language,
        java.util.Locale(language).displayLanguage.takeIf { it.isNotBlank() && it != language } ?: language)
}

/** Live pause (#79): half the [free] space (250 MB always left: an 8 GB Chromecast has 500–640 MB), 0 when that is too little to be worth it. */
internal fun shiftRoom(free: Long): Long = minOf(free / 2, free - (250L shl 20)).takeIf { it >= 128L shl 20 } ?: 0L

/** The next rewind/fast-forward speed after a press towards [dir]: 2x, 3x, 4x (then stays); the other way starts at 2x. */
internal fun nextScan(speed: Int, dir: Int): Int = if (speed * dir > 0) minOf(kotlin.math.abs(speed) + 1, 4) * dir else 2 * dir

/** Where live pause keeps its files (#131): the app's cache, a USB drive's app folder, or the Recording network share. */
sealed interface ShiftPlace {
    data object Internal : ShiftPlace
    /** Live pause on a Dispatcharr server (its own channels only; the rest on this box, [Internal]). */
    data object Server : ShiftPlace
    data class Folder(val dir: java.io.File) : ShiftPlace
    /** [box]: this box's own folder there, so two boxes on one share never delete each other's files. */
    data class Smb(val settings: org.imdtv.iptvtv.recording.SmbSettings, val box: String) : ShiftPlace
}

/** What live pause tells the viewer (see [PlayerManager.shiftNotes]). */
sealed interface ShiftNote {
    /** Save live pause to is Dispatcharr, but this channel isn't one of its: kept on this box (said once). */
    data object NotServerChannel : ShiftNote
    /** The server couldn't keep the pause ([text] says why): the picture is held, back to live is offered. */
    data class ServerFailed(val text: String) : ShiftNote
    /** The pause recording ended (its longest length): back at live. */
    data object ServerEnded : ShiftNote
}

/** A stream with sound and no picture track (a radio channel, or a TS stream whose first programme table left video out). */
internal fun audioOnly(tracks: Tracks) =
    tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO } && tracks.groups.none { it.type == C.TRACK_TYPE_VIDEO }
