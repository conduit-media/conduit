package media.conduit.mobile

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.AttributeSet
import android.util.Log
import `is`.xyz.mpv.BaseMPVView
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import `is`.xyz.mpv.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import media.conduit.mobile.account.SubtitleItem
import media.conduit.mobile.foundation.SubtitleStyle
import kotlin.math.ceil

internal data class MpvPlaybackSnapshot(
    val loading: Boolean,
    val buffering: Boolean,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val videoWidth: Int,
    val videoHeight: Int,
    val ended: Boolean,
    val firstFrameRendered: Boolean,
    val error: String?,
    val trackRevision: Int,
    val playbackSpeed: Float,
    val bufferedPositionMs: Long = 0,
    val streamDetails: PlaybackStreamDetails? = null,
    val waitingForData: Boolean = false,
    val chapters: List<PlayerChapter> = emptyList(),
)

internal data class MpvTrack(
    val id: Int,
    val type: String,
    val label: String,
    val language: String?,
    val selectionKey: String?,
    val selected: Boolean,
    val forced: Boolean,
    val image: Boolean = false,
)

private data class MpvLoadRequest(
    val generation: Long,
    val url: String,
    val requestHeaders: Map<String, String>,
    val subtitles: List<SubtitleItem>,
    val startPositionMs: Long,
    val playWhenReady: Boolean,
    val preferredAudioLanguage: String,
    val preferredSubtitleLanguage: String,
    val playbackSpeed: Float,
    val subtitlesEnabled: Boolean,
    val audioTrack: Int?,
)

private const val EmbeddedSubtitleSelectionPrefix = "embedded:"

/** mpv's `sub-pos` for the default style: slightly above the bottom edge. */
private const val MpvDefaultSubtitlePosition = 95

/**
 * Small conduit-owned wrapper around the pinned mpv-android AAR. The view owns
 * the libmpv handle and exposes only the operations needed by the Compose
 * player and Android PiP boundary.
 */
internal class ConduitMpvView(
    context: Context,
    attrs: AttributeSet? = null,
    private val playbackTuning: PlaybackTuning = PlaybackTuning(),
) : BaseMPVView(context, attrs) {
    init {
        keepScreenOn = true
    }

    @Volatile private var loaded = false
    @Volatile private var fileLoadStarted = false
    @Volatile private var ended = false
    @Volatile private var errorMessage: String? = null
    @Volatile private var trackRevision = 0
    @Volatile private var currentUrl: String? = null
    @Volatile private var currentHeaders: Map<String, String> = emptyMap()
    @Volatile private var currentSubtitles: List<SubtitleItem> = emptyList()
    @Volatile private var currentPreferredAudio = SystemLanguagePreference
    @Volatile private var currentPreferredSubtitle = "en"
    @Volatile private var currentSecondarySubtitle: String? = null
    @Volatile private var currentForcedSubtitlesOnly = false
    @Volatile private var subtitlesResolved = false
    @Volatile private var currentPlaybackSpeed = 1f
    @Volatile private var currentStartPositionMs = 0L
    val sourceMonitor = MpvSourceMonitor()
    /** The load the snapshot belongs to. */
    @Volatile var snapshotLoadId: String? = null
        private set
    @Volatile private var currentPlayWhenReady = true
    @Volatile private var currentSelectedSubtitleId: String? = null
    @Volatile private var currentSelectedSubtitleLanguage: String? = null
    @Volatile private var currentSelectedSubtitleLabel: String? = null
    @Volatile private var currentSubtitlesEnabled = true
    @Volatile private var preferredSubtitleApplied = false
    @Volatile private var trackCacheRefreshRequested = true
    @Volatile private var initialVideoOutputReady = false
    @Volatile private var pendingExternalSubtitles: List<SubtitleItem> = emptyList()
    @Volatile private var loadedExternalSubtitleKeys: Set<String> = emptySet()
    @Volatile private var externalSubtitleLoadQueued = false
    /** The one that loads now, and those that were picked before their turn. Guarded by [nativeLock]. */
    private var loadingExternalSubtitleKey: String? = null
    private var pickedExternalSubtitleKeys: Set<String> = emptySet()
    @Volatile private var loadGeneration = 0L
    @Volatile private var activeLoadGeneration = 0L
    @Volatile private var lastLoadSignature: String? = null
    private var lastResizeMode: Int? = null
    private var lastSubtitleStyle: SubtitleStyle? = null
    private var lastSubtitlePosition = MpvDefaultSubtitlePosition
    private var defaultSubtitleOutlineSize: Double? = null
    private val nativeLock = Any()
    private val nativeDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val nativeScope = CoroutineScope(SupervisorJob() + nativeDispatcher)
    private val subtitleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var destroyed = false
    private var surfaceReady = false
    private var pendingLoadRequest: MpvLoadRequest? = null
    private var snapshotRefreshQueued = false
    @Volatile private var cachedTracks: Map<String, List<MpvTrack>> = emptyMap()
    @Volatile private var cachedChapters: List<PlayerChapter> = emptyList()
    @Volatile private var cachedSnapshot = MpvPlaybackSnapshot(
        loading = true,
        buffering = false,
        playing = false,
        positionMs = 0L,
        durationMs = 0L,
        videoWidth = 0,
        videoHeight = 0,
        ended = false,
        firstFrameRendered = false,
        error = null,
        trackRevision = 0,
        playbackSpeed = 1f,
    )

    override fun initOptions() {
        setVo("gpu")
        mpv.setOptionString("gpu-context", "android")
        mpv.setOptionString("profile", "fast")
        // Direct MediaCodec rendering intermittently loses the SurfaceView's
        // native window on Android. Copying decoded frames keeps the GPU VO
        // path intact and lets mpv fall back to software decoding quickly.
        mpv.setOptionString("hwdec", if (playbackTuning.hardwareDecoding) "auto-copy" else "no")
        mpv.setOptionString("hwdec-software-fallback", "yes")
        mpv.setOptionString("af", mpvAudioFilter(playbackTuning.nightMode))
        // Match the iOS subtitle treatment: centered text, slightly above the
        // bottom edge, at iOS's 54 scaled-pixel size. Media3's text size is
        // tuned to render the same. These are global options so they also apply
        // when external subtitles are added after the first video frame.
        // applySubtitleStyle layers the user's size and position on top.
        mpv.setOptionString("sub-pos", MpvDefaultSubtitlePosition.toString())
        mpv.setOptionString("sub-align-x", "center")
        mpv.setOptionString("sub-align-y", "bottom")
        mpv.setOptionString("sub-font-size", "54")
        mpv.setOptionString("msg-level", "all=warn")
        mpv.setOptionString("tls-verify", "yes")
        mpv.setOptionString("tls-ca-file", "${context.filesDir.path}/cacert.pem")
        val cacheBytes = libmpvCacheBytes()
        mpv.setOptionString("demuxer-max-bytes", cacheBytes.toString())
        mpv.setOptionString("demuxer-max-back-bytes", cacheBytes.toString())
        // After the defaults above, so a custom read-ahead replaces them.
        playbackTuning.mpvBufferOptions(mpvReadAheadBytes(context.deviceMemoryBytes(), backBytes = cacheBytes, minBytes = cacheBytes))
            .forEach { (name, value) -> mpv.setOptionString(name, value) }
        mpv.setPropertyBoolean("keep-open", true)
        mpv.setPropertyBoolean("input-default-bindings", true)
        mpv.setPropertyBoolean("audio-fallback-to-null", true)
    }

    override fun postInitOptions() = Unit

    override fun observeProperties() {
        listOf(
            "pause" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "paused-for-cache" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "core-idle" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "eof-reached" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "seeking" to MPV.mpvFormat.MPV_FORMAT_FLAG,
            "cache-buffering-state" to MPV.mpvFormat.MPV_FORMAT_INT64,
            "duration" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "time-pos" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "speed" to MPV.mpvFormat.MPV_FORMAT_DOUBLE,
            "track-list" to MPV.mpvFormat.MPV_FORMAT_NODE,
        ).forEach { (property, format) -> mpv.observeProperty(property, format) }
    }

    fun installObservers(onChanged: () -> Unit) {
        if (!mpv.isInitialized) return
        mpv.addObserver(object : MPV.EventObserver {
            override fun eventProperty(property: String) {
                if (property == "track-list") {
                    trackRevision++
                    trackCacheRefreshRequested = true
                }
                onChanged()
            }

            override fun eventProperty(property: String, value: Long) = onChanged()

            override fun eventProperty(property: String, value: Boolean) {
                if (property == "eof-reached") ended = value
                onChanged()
            }

            override fun eventProperty(property: String, value: String) = onChanged()

            override fun eventProperty(property: String, value: Double) = onChanged()

            override fun eventProperty(property: String, value: MPVNode) {
                if (property == "track-list") {
                    trackRevision++
                    trackCacheRefreshRequested = true
                }
                onChanged()
            }

            override fun event(eventId: Int, data: MPVNode) {
                when (eventId) {
                    MPV.mpvEvent.MPV_EVENT_START_FILE -> {
                        Log.d("ConduitMpv", "event start-file")
                        fileLoadStarted = true
                        loaded = false
                        cachedChapters = emptyList()
                        initialVideoOutputReady = false
                        ended = false
                        errorMessage = null
                    }
                    MPV.mpvEvent.MPV_EVENT_FILE_LOADED -> {
                        Log.d("ConduitMpv", "event file-loaded")
                        loaded = true
                        errorMessage = null
                        trackCacheRefreshRequested = true
                    }
                    MPV.mpvEvent.MPV_EVENT_VIDEO_RECONFIG,
                    MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART,
                    -> {
                        Log.d(
                            "ConduitMpv",
                            "event ${if (eventId == MPV.mpvEvent.MPV_EVENT_VIDEO_RECONFIG) "video-reconfig" else "playback-restart"}",
                        )
                        // mpv also redraws its empty window after a failed load, which must keep its error.
                        if (fileLoadStarted) {
                            loaded = true
                            errorMessage = null
                            trackCacheRefreshRequested = true
                        }
                    }
                    MPV.mpvEvent.MPV_EVENT_END_FILE -> {
                        val reason = data.nodeString("reason")
                        Log.d("ConduitMpv", "event end-file reason=$reason error=${data.nodeString("error")}")
                        fileLoadStarted = false
                        loaded = false
                        if (reason == "error" || reason == "unknown") {
                            errorMessage = sanitizePlaybackError(
                                data.nodeString("error") ?: "libmpv could not play this stream",
                            )
                        }
                    }
                }
                onChanged()
            }
        })
    }

    fun loadSource(
        loadId: String,
        url: String,
        requestHeaders: Map<String, String>,
        subtitles: List<SubtitleItem>,
        startPositionMs: Long,
        playWhenReady: Boolean,
        preferredAudioLanguage: String,
        preferredSubtitleLanguage: String,
        playbackSpeed: Float = currentPlaybackSpeed,
        selectedSubtitleId: String? = currentSelectedSubtitleId,
        selectedSubtitleLanguage: String? = currentSelectedSubtitleLanguage,
        selectedSubtitleLabel: String? = currentSelectedSubtitleLabel,
        subtitlesEnabled: Boolean = currentSubtitlesEnabled,
        secondarySubtitleLanguage: String? = currentSecondarySubtitle,
        subtitlesResolved: Boolean = this.subtitlesResolved,
        forcedSubtitlesOnly: Boolean = currentForcedSubtitlesOnly,
        /** Counted from 0, or null to choose by language. */
        audioTrack: Int? = null,
    ) {
        if (!mpv.isInitialized) {
            errorMessage = "libmpv could not be initialized on this device."
            snapshotLoadId = loadId
            return
        }
        currentUrl = url
        currentHeaders = requestHeaders
        currentSubtitles = subtitles
        loadedExternalSubtitleKeys = emptySet()
        currentPreferredAudio = preferredAudioLanguage
        currentPreferredSubtitle = preferredSubtitleLanguage
        currentSecondarySubtitle = secondarySubtitleLanguage
        currentForcedSubtitlesOnly = forcedSubtitlesOnly
        this.subtitlesResolved = subtitlesResolved
        currentPlaybackSpeed = playbackSpeed.coerceIn(0.25f, 4f)
        currentStartPositionMs = startPositionMs.coerceAtLeast(0L)
        currentPlayWhenReady = playWhenReady
        currentSelectedSubtitleId = selectedSubtitleId
        currentSelectedSubtitleLanguage = selectedSubtitleLanguage
        currentSelectedSubtitleLabel = selectedSubtitleLabel
        currentSubtitlesEnabled = subtitlesEnabled
        preferredSubtitleApplied = false
        val loadSignature = listOf(
            loadId,
            url,
            requestHeaders,
            subtitles,
            startPositionMs.coerceAtLeast(0L),
            playWhenReady,
            preferredAudioLanguage,
            preferredSubtitleLanguage,
            currentPlaybackSpeed,
            selectedSubtitleId,
            selectedSubtitleLanguage,
            selectedSubtitleLabel,
            subtitlesEnabled,
        ).toString()
        if (loadSignature == lastLoadSignature) {
            Log.d("ConduitMpv", "coalesced duplicate load request")
            return
        }
        lastLoadSignature = loadSignature
        // Under the lock, so a refresh in progress cannot put the previous video's state back.
        synchronized(nativeLock) {
            sourceMonitor.reset(currentStartPositionMs)
            loaded = false
            fileLoadStarted = false
            initialVideoOutputReady = false
            ended = false
            errorMessage = null
            cachedTracks = emptyMap()
            cachedSnapshot = cachedSnapshot.copy(
                loading = true,
                buffering = false,
                playing = false,
                positionMs = 0L,
                durationMs = 0L,
                videoWidth = 0,
                videoHeight = 0,
                ended = false,
                firstFrameRendered = false,
                error = null,
                playbackSpeed = currentPlaybackSpeed,
                chapters = emptyList(),
            )
            snapshotLoadId = loadId
        }
        trackCacheRefreshRequested = true
        Log.d(
            "ConduitMpv",
            "load requested surfaceReady=$surfaceReady subtitles=${subtitles.size} playWhenReady=$playWhenReady startMs=$currentStartPositionMs",
        )
        synchronized(nativeLock) {
            if (destroyed || !mpv.isInitialized) return
            loadGeneration += 1
            pendingLoadRequest = MpvLoadRequest(
                generation = loadGeneration,
                url = url,
                requestHeaders = requestHeaders,
                subtitles = subtitles,
                startPositionMs = currentStartPositionMs,
                playWhenReady = playWhenReady,
                preferredAudioLanguage = preferredAudioLanguage,
                preferredSubtitleLanguage = preferredSubtitleLanguage,
                playbackSpeed = currentPlaybackSpeed,
                subtitlesEnabled = subtitlesEnabled,
                audioTrack = audioTrack,
            )
        }
        enqueueNative { loadPendingSourceNative() }
    }

    fun updateSubtitlePreferences(primary: String, secondary: String?, resolved: Boolean, forcedOnly: Boolean) {
        currentPreferredSubtitle = primary
        currentSecondarySubtitle = secondary
        currentForcedSubtitlesOnly = forcedOnly
        subtitlesResolved = resolved
        trackCacheRefreshRequested = true
    }

    fun updateExternalSubtitles(subtitles: List<SubtitleItem>) {
        val changed = subtitles != currentSubtitles
        currentSubtitles = subtitles
        pendingExternalSubtitles = subtitles.filter { subtitleSelectionKey(it) !in loadedExternalSubtitleKeys }
        trackCacheRefreshRequested = true
        // An open menu lists them at once, before they are loaded.
        if (changed) enqueueNative { trackRevision += 1 }
        if (initialVideoOutputReady) {
            enqueueNative { queueExternalSubtitlesNative(activeLoadGeneration) }
        }
    }

    fun retry(
        loadId: String,
        selectedSubtitleId: String? = currentSelectedSubtitleId,
        selectedSubtitleLanguage: String? = currentSelectedSubtitleLanguage,
        selectedSubtitleLabel: String? = currentSelectedSubtitleLabel,
        subtitlesEnabled: Boolean = currentSubtitlesEnabled,
    ) {
        currentSelectedSubtitleId = selectedSubtitleId
        currentSelectedSubtitleLanguage = selectedSubtitleLanguage
        currentSelectedSubtitleLabel = selectedSubtitleLabel
        currentSubtitlesEnabled = subtitlesEnabled
        lastLoadSignature = null
        currentUrl?.let {
            loadSource(
                loadId = loadId,
                url = it,
                requestHeaders = currentHeaders,
                subtitles = currentSubtitles,
                startPositionMs = resumePositionMs(),
                playWhenReady = currentPlayWhenReady,
                preferredAudioLanguage = currentPreferredAudio,
                preferredSubtitleLanguage = currentPreferredSubtitle,
                playbackSpeed = playbackSpeed(),
                selectedSubtitleId = selectedSubtitleId,
                selectedSubtitleLanguage = selectedSubtitleLanguage,
                selectedSubtitleLabel = selectedSubtitleLabel,
                subtitlesEnabled = subtitlesEnabled,
                audioTrack = audioTrack(),
            )
        }
    }

    fun resumePositionMs(): Long = fallbackPositionMs(snapshot().positionMs, currentStartPositionMs)

    fun playWhenReady(): Boolean = currentPlayWhenReady

    fun setPaused(paused: Boolean) {
        currentPlayWhenReady = !paused
        if (cachedSnapshot.firstFrameRendered) {
            cachedSnapshot = cachedSnapshot.copy(playing = !paused, buffering = false)
        }
        if (!paused && !initialVideoOutputReady) {
            Log.d("ConduitMpv", "defer pause=false until initial video output")
            return
        }
        Log.d("ConduitMpv", "queue pause=$paused")
        enqueueNative {
            Log.d("ConduitMpv", "apply pause=$paused")
            setPausedNative(paused)
        }
    }

    fun seekTo(positionMs: Long) {
        sourceMonitor.seekTo(positionMs)
        enqueueNative {
            mpv.command("seek", (positionMs.coerceAtLeast(0) / 1000.0).toString(), "absolute")
        }
    }

    fun seekBy(offsetMs: Long) {
        sourceMonitor.seekBy(offsetMs)
        enqueueNative { mpv.command("seek", (offsetMs / 1000.0).toString(), "relative") }
    }

    fun setPlaybackSpeed(speed: Float) {
        currentPlaybackSpeed = speed.coerceIn(0.25f, 4f)
        cachedSnapshot = cachedSnapshot.copy(playbackSpeed = currentPlaybackSpeed)
        Log.d("ConduitMpv", "queue speed=$currentPlaybackSpeed")
        enqueueNative {
            Log.d("ConduitMpv", "apply speed=$currentPlaybackSpeed")
            setPlaybackSpeedNative(currentPlaybackSpeed)
        }
    }

    fun playbackSpeed(): Float = currentPlaybackSpeed

    fun applyResizeMode(mode: Int) {
        if (lastResizeMode == mode) return
        lastResizeMode = mode
        val panscan = when (mode) {
            ANDROID_RESIZE_MODE_ZOOM -> 0.5
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> 1.0
            else -> 0.0
        }
        enqueueNative {
            mpv.setPropertyDouble("panscan", panscan)
            mpv.setPropertyString("video-aspect-override", "no")
        }
    }

    fun setNightMode(on: Boolean) {
        enqueueNative { mpv.setPropertyString("af", mpvAudioFilter(on)) }
    }

    /** mpv keeps `sub-delay` across loads, so this only runs when the delay changes. */
    fun setSubtitleDelay(delayMs: Long) {
        enqueueNative { mpv.setPropertyDouble("sub-delay", delayMs / 1000.0) }
    }

    /** Applies subtitle preferences and any temporary clearance for the mobile controls. */
    fun applySubtitleStyle(style: SubtitleStyle, controlsClearance: Float) {
        val requiredOffset = ceil(controlsClearance * 100f).toInt()
        val position = minOf(MpvDefaultSubtitlePosition - style.offsetPercent, 100 - requiredOffset).coerceAtLeast(0)
        val styleChanged = lastSubtitleStyle != style
        if (!styleChanged && lastSubtitlePosition == position) return
        lastSubtitleStyle = style
        lastSubtitlePosition = position
        enqueueNative {
            if (styleChanged) {
                val outlineSize = defaultSubtitleOutlineSize
                    ?: (mpv.getPropertyDouble("sub-outline-size") ?: 3.0).also { defaultSubtitleOutlineSize = it }
                mpv.setPropertyDouble("sub-scale", style.scale.toDouble())
                mpv.setPropertyDouble("sub-outline-size", if (style.outline) outlineSize else 0.0)
            }
            mpv.setPropertyInt("sub-pos", position)
        }
    }

    fun tracks(type: String): List<MpvTrack> {
        // A file that was added twice is still one row.
        val loadedTracks = cachedTracks[type].orEmpty().distinctBy { it.selectionKey ?: it.id }
        if (type != "sub") return loadedTracks

        val loadedKeys = loadedTracks.mapNotNull(MpvTrack::selectionKey).toSet()
        val hasSelectedLoadedTrack = loadedTracks.any(MpvTrack::selected)
        val defaultExternalIndex = preferredExternalSubtitleIndex()
        val pendingTracks = currentSubtitles.mapIndexedNotNull { index, subtitle ->
            val key = subtitleSelectionKey(subtitle)
            if (key in loadedKeys) return@mapIndexedNotNull null
            MpvTrack(
                id = -1 - index,
                type = "sub",
                label = subtitle.addonName?.takeIf(String::isNotBlank)
                    ?: subtitle.url.substringAfterLast('/').substringBefore('?').ifBlank { "Add-on subtitle" },
                language = subtitle.lang,
                selectionKey = key,
                selected = currentSubtitlesEnabled && !hasSelectedLoadedTrack &&
                    (key == currentSelectedSubtitleId || (currentSelectedSubtitleId == null && index == defaultExternalIndex)),
                forced = false,
            )
        }
        return loadedTracks + pendingTracks
    }

    private fun refreshTrackCacheNative() {
        val tracks = mpv.getPropertyNode("track-list")
            ?.asArray()
            ?.mapNotNull { node ->
                val type = node.nodeString("type") ?: return@mapNotNull null
                val id = node.nodeInt("id") ?: return@mapNotNull null
                val externalFilename = node.nodeString("external-filename")
                val label = node.nodeString("title")
                    ?: externalFilename?.substringAfterLast('/')
                    ?: node.nodeString("codec")
                    ?: "Track $id"
                val language = node.nodeString("lang") ?: trackLanguageCode(null, label)
                val forced = node.nodeBoolean("forced") ?: false
                MpvTrack(
                    id = id,
                    type = type,
                    label = label,
                    language = language,
                    selectionKey = externalFilename
                        ?.let { filename ->
                            currentSubtitles.firstOrNull { subtitle ->
                                subtitle.url == filename ||
                                    subtitle.url.substringBefore('#') == filename.substringBefore('#')
                            }
                        }
                        ?.let(::subtitleSelectionKey)
                        ?: if (node.nodeBoolean("external") == true) "external:$id" else embeddedSubtitleSelectionKey(
                            id = id,
                            sourceId = node.nodeInt("src-id"),
                            language = language,
                            label = label,
                            codec = node.nodeString("codec"),
                            forced = forced,
                        ),
                    selected = node.nodeBoolean("selected") ?: false,
                    forced = forced,
                    image = isImageSubtitle(node.nodeString("codec")),
                )
            }
            .orEmpty()
        val nextTracks = tracks.groupBy(MpvTrack::type)
        if (nextTracks != cachedTracks) {
            trackRevision += 1
            Log.d(
                "ConduitMpv",
                "track cache audio=${nextTracks["audio"].orEmpty().size} subtitles=${nextTracks["sub"].orEmpty().size}",
            )
        }
        cachedTracks = nextTracks
        cachedChapters = parseMpvChapters(mpv.getPropertyString("chapter-list"))
        trackCacheRefreshRequested = false
    }

    fun selectAudio(trackId: Int?) {
        enqueueNative {
            if (trackId == null) mpv.setPropertyString("aid", "no") else mpv.setPropertyInt("aid", trackId)
        }
    }

    fun selectSubtitle(trackId: Int?, selectionKey: String?, subtitlesEnabled: Boolean) {
        preferredSubtitleApplied = true
        currentSelectedSubtitleId = selectionKey
        currentSelectedSubtitleLanguage = null
        currentSelectedSubtitleLabel = null
        currentSubtitlesEnabled = subtitlesEnabled
        enqueueNative {
            if (trackId == null) {
                mpv.setPropertyString("sid", "no")
            } else if (trackId < 0 && selectionKey != null) {
                // It may have arrived since the menu was drawn, or be on its way. Then it is selected on arrival.
                refreshTrackCacheNative()
                val arrived = cachedTracks["sub"].orEmpty().any { it.selectionKey == selectionKey }
                if (arrived || loadingExternalSubtitleKey == selectionKey) return@enqueueNative
                // The others can wait.
                pickedExternalSubtitleKeys = pickedExternalSubtitleKeys + selectionKey
                currentSubtitles.firstOrNull { subtitleSelectionKey(it) == selectionKey }?.let { subtitle ->
                    loadedExternalSubtitleKeys = loadedExternalSubtitleKeys + selectionKey
                    mpv.command(
                        "sub-add",
                        subtitle.url,
                        "auto",
                        subtitle.addonName.orEmpty(),
                        subtitle.lang.orEmpty(),
                    )
                    trackCacheRefreshRequested = true
                }
            } else {
                selectSingleSubtitleNative(trackId)
            }
        }
    }

    private fun selectSingleSubtitleNative(trackId: Int) {
        mpv.setPropertyString("secondary-sid", "no")
        mpv.setPropertyString("sid", "no")
        mpv.setPropertyInt("sid", trackId)
    }

    private fun applyPendingSubtitleSelectionNative() {
        if (!currentSubtitlesEnabled) {
            if (cachedTracks["sub"].orEmpty().any { it.selected }) {
                runCatching { mpv.setPropertyString("sid", "no") }
            }
            return
        }
        if (currentSelectedSubtitleId == null &&
            currentSelectedSubtitleLanguage == null &&
            currentSelectedSubtitleLabel == null
        ) return
        val subtitleTracks = cachedTracks["sub"].orEmpty()
        val selectedTrack = currentSelectedSubtitleId
            ?.let { selectionKey -> subtitleTracks.firstOrNull { it.selectionKey == selectionKey } }
            ?: subtitleTracks.firstOrNull { track ->
                currentSelectedSubtitleLabel != null && track.label == currentSelectedSubtitleLabel
            }
            ?: subtitleTracks.firstOrNull { track ->
                sameLanguage(track.language, currentSelectedSubtitleLanguage)
            }
            ?: return
        if (!selectedTrack.selected || subtitleTracks.count(MpvTrack::selected) != 1) {
            runCatching { selectSingleSubtitleNative(selectedTrack.id) }
        }
    }

    fun audioTrack(): Int? = cachedTracks["audio"].orEmpty().map(MpvTrack::selected).playingTrack()

    private fun automaticSubtitleDecision(): SubtitleDecision<String> {
        val tracks = cachedTracks["sub"].orEmpty()
        val candidates = tracks.mapNotNull { track ->
            track.selectionKey?.let { key -> SubtitleCandidate(key, track.language, track.label,
                embedded = key.startsWith(EmbeddedSubtitleSelectionPrefix), forced = track.forced) }
        } + currentSubtitles.filter {
            externalSubtitleLoadQueued || subtitleSelectionKey(it) !in loadedExternalSubtitleKeys
        }.map { SubtitleCandidate(subtitleSelectionKey(it), it.lang, it.addonName, embedded = false) }
        // They load in the order that add-ons answered, which must not decide.
        val order = currentSubtitles.map(::subtitleSelectionKey)
        return preferredSubtitle(candidates.sortedBy { order.indexOf(it.track) }, currentPreferredSubtitle, currentSecondarySubtitle,
            java.util.Locale.getDefault().language, embeddedReady = loaded, addonsReady = subtitlesResolved,
            forcedOnly = currentForcedSubtitlesOnly)
    }

    private fun applyPreferredSubtitleSelectionNative() {
        if (!currentSubtitlesEnabled || preferredSubtitleApplied) return
        if (currentSelectedSubtitleId != null || currentSelectedSubtitleLanguage != null || currentSelectedSubtitleLabel != null) return
        when (val decision = automaticSubtitleDecision()) {
            SubtitleDecision.Wait -> Unit
            SubtitleDecision.Off -> {
                mpv.setPropertyString("sid", "no")
                preferredSubtitleApplied = true
            }
            is SubtitleDecision.Select -> {
                val track = cachedTracks["sub"].orEmpty().firstOrNull { it.selectionKey == decision.track } ?: return
                selectSingleSubtitleNative(track.id)
                preferredSubtitleApplied = true
            }
        }
    }

    private fun loadPendingSourceNative() {
        if (!surfaceReady) {
            Log.d("ConduitMpv", "load deferred: surface not ready")
            return
        }
        val request = pendingLoadRequest ?: run {
            Log.d("ConduitMpv", "surface ready with no pending load")
            return
        }
        Log.d(
            "ConduitMpv",
            "loadfile generation=${request.generation} subtitles=${request.subtitles.size} startMs=${request.startPositionMs}",
        )
        pendingLoadRequest = null
        activeLoadGeneration = request.generation
        pendingExternalSubtitles = request.subtitles
        // Any that were added since went to the previous video.
        loadedExternalSubtitleKeys = emptySet()
        externalSubtitleLoadQueued = false
        loadingExternalSubtitleKey = null
        pickedExternalSubtitleKeys = emptySet()
        fileLoadStarted = false
        initialVideoOutputReady = false
        applyRequestHeaders(request.requestHeaders)
        setPreferredAudioLanguage(request.preferredAudioLanguage)
        setPlaybackSpeedNative(request.playbackSpeed)
        // Keep both audio and video paused until the first video output is
        // available. Without this, mpv can start audio while MediaCodec is
        // still retrying video initialization.
        setPausedNative(true)
        // mpv >= 0.38 added a playlist index argument before per-file options.
        // The options must remain one comma-separated argument, matching the
        // iOS bridge. Passing each option as its own argument can prevent the
        // load command from starting at all.
        val fileOptions = buildList {
            add("pause=yes")
            if (request.startPositionMs > 0) add("start=${request.startPositionMs / 1000.0}")
            request.audioTrack?.let { add("aid=${it + 1}") }
            // Versions that a media server converts have pieces of 6 seconds. A seek otherwise lands
            // at the start of the next one.
            if ("/v1/media-auto/" in request.url) add("hr-seek-demuxer-offset=6")
        }.joinToString(",")
        mpv.command("loadfile", request.url, "replace", "-1", fileOptions)
        // Keep mpv's automatic subtitle selection from racing the explicit
        // embedded-first choice made after track-list becomes available.
        mpv.setPropertyString("sid", "no")
        trackCacheRefreshRequested = true
        applyPendingSubtitleSelectionNative()
    }

    /** Reads the position from mpv now, for timing finer than the refreshed snapshot. */
    suspend fun currentPositionMs(): Long = withContext(nativeDispatcher) {
        synchronized(nativeLock) {
            if (destroyed || !mpv.isInitialized) cachedSnapshot.positionMs
            else mpv.getPropertyDouble("time-pos").toMillis()
        }
    }

    /** Returns the last background-refreshed state without touching JNI. */
    fun snapshot(): MpvPlaybackSnapshot = cachedSnapshot

    /** Schedules a non-blocking state refresh and returns the latest cached snapshot. */
    fun refreshSnapshot(includeStreamDetails: Boolean = false): MpvPlaybackSnapshot {
        val shouldQueueRefresh = synchronized(nativeLock) {
            if (destroyed || !mpv.isInitialized || snapshotRefreshQueued) {
                false
            } else {
                snapshotRefreshQueued = true
                true
            }
        }
        if (shouldQueueRefresh) {
            nativeScope.launch {
                synchronized(nativeLock) {
                    try {
                        if (destroyed || !mpv.isInitialized) return@synchronized
                        refreshSnapshotNative(includeStreamDetails)
                    } finally {
                        snapshotRefreshQueued = false
                    }
                }
            }
        }
        return cachedSnapshot
    }

    private fun refreshSnapshotNative(includeStreamDetails: Boolean) {
        val snapshot = runCatching {
            if (trackCacheRefreshRequested) refreshTrackCacheNative()
            applyPendingSubtitleSelectionNative()
            applyPreferredSubtitleSelectionNative()

            val paused = mpv.getPropertyBoolean("pause") ?: true
            val pausedForCache = mpv.getPropertyBoolean("paused-for-cache") ?: false
            val idle = mpv.getPropertyBoolean("core-idle") ?: false
            val seeking = mpv.getPropertyBoolean("seeking") ?: false
            val cacheState = mpv.getPropertyInt("cache-buffering-state")
            val durationMs = mpv.getPropertyDouble("duration").toMillis()
            val positionMs = mpv.getPropertyDouble("time-pos").toMillis()
            val speed = mpv.getPropertyDouble("speed")?.toFloat()?.takeIf { it.isFinite() } ?: currentPlaybackSpeed
            currentPlaybackSpeed = speed
            // Without a surface the video track is off, so keep the last known size.
            val width = mpv.getPropertyInt("video-out-params/dw")
                ?: mpv.getPropertyInt("video-params/dw")
                ?: cachedSnapshot.videoWidth
            val height = mpv.getPropertyInt("video-out-params/dh")
                ?: mpv.getPropertyInt("video-params/dh")
                ?: cachedSnapshot.videoHeight
            // Dimensions can be available while the decoder is still preparing
            // its first frame. Match the iOS bridge's stronger output check so
            // audio cannot resume against a still-black video surface.
            val hasInitialVideoOutput = !mpv.getPropertyString("video-frame-info/picture-type").isNullOrBlank() ||
                !mpv.getPropertyString("video-out-params/pixelformat").isNullOrBlank()
            val rendered = loaded && (initialVideoOutputReady || (width > 0 && height > 0 && hasInitialVideoOutput))
            if (rendered && !initialVideoOutputReady) {
                initialVideoOutputReady = true
                if (currentPlayWhenReady) {
                    Log.d("ConduitMpv", "initial video output ready; resuming playback")
                    setPausedNative(false)
                }
                queueExternalSubtitlesNative(activeLoadGeneration)
            }
            val buffering = loaded && !rendered && (pausedForCache || cacheState?.let { it in 0 until 100 } == true)
            MpvPlaybackSnapshot(
                loading = !loaded || (!rendered && !ended && errorMessage == null),
                buffering = buffering || (loaded && seeking),
                playing = loaded && rendered && !paused && !pausedForCache && !idle && !ended,
                positionMs = positionMs,
                durationMs = durationMs,
                videoWidth = width,
                videoHeight = height,
                ended = ended || (mpv.getPropertyBoolean("eof-reached") ?: false),
                firstFrameRendered = rendered,
                error = errorMessage,
                trackRevision = trackRevision,
                playbackSpeed = speed,
                bufferedPositionMs = mpv.getPropertyDouble("demuxer-cache-time").toMillis(),
                waitingForData = loaded && rendered && !paused && !ended && (pausedForCache || seeking),
                streamDetails = if (includeStreamDetails && loaded) {
                    val audio = cachedTracks["audio"]?.firstOrNull(MpvTrack::selected)
                    val subtitle = cachedTracks["sub"]?.firstOrNull(MpvTrack::selected)
                    PlaybackStreamDetails(
                        videoCodec = mpv.getPropertyString("video-codec"),
                        frameRate = mpv.getPropertyDouble("container-fps"),
                        videoBitrate = mpv.getPropertyDouble("video-bitrate")?.toLong(),
                        audio = audio?.let { playbackTrackName(it.label, it.language) },
                        audioCodec = mpv.getPropertyString("audio-codec-name"),
                        audioChannels = mpv.getPropertyInt("audio-params/channel-count"),
                        subtitle = subtitle?.let { playbackTrackName(it.label, it.language) },
                    )
                } else null,
                chapters = if (loaded) cachedChapters else emptyList(),
            )
        }.getOrElse {
            cachedSnapshot.copy(
                error = errorMessage ?: "libmpv could not be initialized on this device.",
                trackRevision = trackRevision,
                playbackSpeed = currentPlaybackSpeed,
            )
        }
        cachedSnapshot = snapshot
    }

    private fun queueExternalSubtitlesNative(generation: Long) {
        val subtitles = pendingExternalSubtitles.filter {
            subtitleSelectionKey(it) !in loadedExternalSubtitleKeys
        }
        if (subtitles.isEmpty() || externalSubtitleLoadQueued) return
        externalSubtitleLoadQueued = true
        pendingExternalSubtitles = emptyList()
        loadedExternalSubtitleKeys = loadedExternalSubtitleKeys + subtitles.map(::subtitleSelectionKey)
        Log.d("ConduitMpv", "external subtitle load started count=${subtitles.size}")
        subtitleScope.launch {
            subtitles.forEach { subtitle ->
                val key = subtitleSelectionKey(subtitle)
                val picked = synchronized(nativeLock) {
                    if (destroyed || generation != activeLoadGeneration) return@launch
                    loadingExternalSubtitleKey = key
                    key in pickedExternalSubtitleKeys
                }
                if (picked) return@forEach
                runCatching {
                    mpv.command(
                        "sub-add",
                        subtitle.url,
                        // Track selection happens on the serialized native queue after loading.
                        "auto",
                        subtitle.addonName.orEmpty(),
                        subtitle.lang.orEmpty(),
                    )
                }
            }
            synchronized(nativeLock) {
                if (generation == activeLoadGeneration) {
                    trackCacheRefreshRequested = true
                    externalSubtitleLoadQueued = false
                    loadingExternalSubtitleKey = null
                    Log.d("ConduitMpv", "external subtitle load finished count=${subtitles.size}")
                    if (pendingExternalSubtitles.isNotEmpty()) {
                        queueExternalSubtitlesNative(generation)
                    }
                }
            }
        }
    }

    private fun preferredExternalSubtitleIndex(): Int? {
        if (!currentSubtitlesEnabled || currentSubtitles.isEmpty()) return null
        val key = currentSelectedSubtitleId ?: if (currentSelectedSubtitleLanguage == null && currentSelectedSubtitleLabel == null) {
            (automaticSubtitleDecision() as? SubtitleDecision.Select)?.track
        } else null
        return currentSubtitles.indexOfFirst { subtitleSelectionKey(it) == key }.takeIf { it >= 0 }
    }

    private fun setPausedNative(paused: Boolean) {
        runCatching { mpv.setPropertyBoolean("pause", paused) }
    }

    private fun setPlaybackSpeedNative(speed: Float) {
        runCatching { mpv.setPropertyDouble("speed", speed.toDouble()) }
    }

    private fun enqueueNative(block: () -> Unit) {
        nativeScope.launch {
            synchronized(nativeLock) {
                if (!destroyed && mpv.isInitialized) runCatching(block)
            }
        }
    }

    /** Called on the main thread, so it must not wait for [nativeLock]: libmpv calls can block for a long time. */
    fun destroySafely() {
        if (destroyed) return
        destroyed = true
        subtitleScope.cancel()
        nativeScope.launch {
            synchronized(nativeLock) {
                runCatching { destroy() }
            }
            nativeScope.cancel()
        }
    }

    override fun surfaceCreated(holder: android.view.SurfaceHolder) {
        nativeScope.launch {
            synchronized(nativeLock) {
                if (!destroyed) {
                    surfaceReady = false
                    runCatching {
                        super.surfaceCreated(holder)
                        mpv.setPropertyString("vid", "auto")
                        Log.d("ConduitMpv", "libmpv surface attached")
                    }.onFailure {
                        surfaceReady = false
                        Log.e("ConduitMpv", "Failed to attach libmpv surface", it)
                    }
                }
            }
        }
    }

    override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
        nativeScope.launch {
            synchronized(nativeLock) {
                if (!destroyed) {
                    runCatching {
                        super.surfaceChanged(holder, format, width, height)
                        surfaceReady = width > 0 && height > 0
                        if (surfaceReady) {
                            Log.d("ConduitMpv", "libmpv surface ready: ${width}x$height")
                            loadPendingSourceNative()
                        }
                    }.onFailure {
                        surfaceReady = false
                        Log.e("ConduitMpv", "Failed to configure libmpv surface", it)
                    }
                }
            }
        }
    }

    override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
        nativeScope.launch {
            synchronized(nativeLock) {
                // Runs while closing too, so the surface is released before destroy().
                if (mpv.isInitialized) {
                    surfaceReady = false
                    runCatching {
                        // The super call changes `vo`. With a video track selected, mpv then opens a new
                        // MediaCodec decoder mid-stream. FFmpeg polls it in a loop that never ends if the
                        // decoder stalls, which hangs mpv's core and every later call, including destroy().
                        mpv.setPropertyString("vid", "no")
                        super.surfaceDestroyed(holder)
                        Log.d("ConduitMpv", "libmpv surface detached")
                    }.onFailure {
                        Log.e("ConduitMpv", "Failed to detach libmpv surface", it)
                    }
                }
            }
        }
    }

    private fun setPreferredAudioLanguage(audio: String) {
        devicePreferredLanguageCode(audio)?.let { mpv.setPropertyString("alang", it) }
    }

    private fun applyRequestHeaders(headers: Map<String, String>) {
        val userAgent = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        if (!userAgent.isNullOrBlank()) mpv.setPropertyString("user-agent", userAgent)
        val serialized = headers
            .filterKeys { !it.equals("User-Agent", ignoreCase = true) }
            .map { (key, value) -> "${key}: ${value.replace("\\", "\\\\").replace(",", "\\,")}" }
            .joinToString(",")
        mpv.setPropertyString("http-header-fields", serialized)
    }

    companion object {
        fun create(context: Context, playbackTuning: PlaybackTuning = PlaybackTuning()): ConduitMpvView = ConduitMpvView(context, playbackTuning = playbackTuning).apply {
            runCatching {
                Utils.copyAssets(context)
                initialize(context.filesDir.path, context.cacheDir.path)
                // The library sets idle=once, which shuts mpv down when a source fails to open.
                mpv.setPropertyString("idle", "yes")
            }.onFailure { Log.e("ConduitMpv", "Failed to initialize libmpv", it) }
        }
    }
}

private fun libmpvCacheBytes(): Long = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) 64L * 1024 * 1024 else 32L * 1024 * 1024

internal fun Context.deviceMemoryBytes(): Long =
    ActivityManager.MemoryInfo().also(getSystemService(ActivityManager::class.java)::getMemoryInfo).totalMem

private fun Double?.toMillis(): Long = this?.takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000.0).toLong() } ?: 0L

private fun MPVNode.nodeString(key: String): String? = runCatching { this[key]?.asString() }.getOrNull()?.takeIf { it.isNotBlank() }
private fun MPVNode.nodeInt(key: String): Int? = runCatching { this[key]?.asInt()?.toInt() }.getOrNull()
private fun MPVNode.nodeBoolean(key: String): Boolean? = runCatching { this[key]?.asBoolean() }.getOrNull()

private fun embeddedSubtitleSelectionKey(
    id: Int,
    sourceId: Int?,
    language: String?,
    label: String,
    codec: String?,
    forced: Boolean,
): String = listOf(
    EmbeddedSubtitleSelectionPrefix,
    sourceId ?: id,
    language.orEmpty(),
    label,
    codec.orEmpty(),
    forced,
).joinToString("|")

/** Not the id, because two add-ons can use the same one. */
internal fun subtitleSelectionKey(subtitle: SubtitleItem): String = subtitle.url
