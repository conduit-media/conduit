package media.conduit.mobile

import media.conduit.mobile.foundation.LocalScreenReader

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Theaters
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.interop.UIKitViewController
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import media.conduit.mobile.account.DiagnosticLogStore
import media.conduit.mobile.account.SubtitleItem
import media.conduit.mobile.foundation.SubtitleStyle
import platform.Foundation.NSLocale
import platform.Foundation.currentLocale
import platform.Foundation.languageCode

private data class IosTrack(
    val id: Int,
    val label: String,
    val language: String,
    val localizedLanguage: String = "",
    val codec: String = "",
    val channels: String = "",
    val channelCount: Int = 0,
    val sampleRate: Int = 0,
    val bitrate: Long = 0,
    val external: Boolean = false,
    val url: String = "",
    val selected: Boolean,
)

@Composable
actual fun PlayerOrientationLock(active: Boolean) {
    val bridge = remember(active) {
        if (active) IosPlayerBridgeFactory.create() else null
    }
    DisposableEffect(bridge) {
        bridge?.setImmersivePlayback(true)
        onDispose {
            bridge?.setImmersivePlayback(false)
            bridge?.destroy()
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun NativePlayer(
    url: String?,
    active: Boolean,
    loadId: String,
    controlsEnabled: Boolean,
    compactControls: Boolean,
    live: Boolean,
    transportEnabled: Boolean,
    presentation: PlaybackPresentation,
    command: SequencedPlaybackCommand?,
    startPositionMs: Long,
    requestHeaders: Map<String, String>,
    subtitles: List<SubtitleItem>,
    subtitlesResolved: Boolean,
    contentLogo: String?,
    contentTitle: String?,
    contentSubtitle: String?,
    contentArtwork: String?,
    hasNextEpisode: Boolean,
    onNextEpisode: () -> Unit,
    hasEpisodes: Boolean,
    hasSources: Boolean,
    touchGestures: Boolean,
    holdToSpeed: Boolean,
    preferredAudioLanguage: String,
    preferredSubtitleLanguage: String,
    secondarySubtitleLanguage: String?,
    onTrackChoice: (TitlePlaybackChoices) -> Unit,
    forcedSubtitlesOnly: Boolean,
    subtitleDelayMs: Long,
    onSubtitleDelayChanged: (Long) -> Unit,
    subtitleStyle: SubtitleStyle,
    onSubtitleStyleChanged: (SubtitleStyle) -> Unit,
    androidPlaybackEngine: AndroidPlaybackEngine,
    playbackTuning: PlaybackTuning,
    // The pinned MPVKit has no filters for night mode, so iOS does not offer it.
    onNightModeChanged: (Boolean) -> Unit,
    onEpisodes: () -> Unit,
    onSources: () -> Unit,
    onStreamInfo: () -> Unit,
    streamInfoOpen: Boolean,
    onOpenExternally: (() -> Unit)?,
    onControlsVisibilityChanged: (Boolean) -> Unit,
    onOverlayVisibilityChanged: (Boolean) -> Unit,
    onTemporarySpeedChanged: (Boolean) -> Unit,
    onSpeedSelected: (Float) -> Unit,
    onSystemPipChanged: (Boolean) -> Unit,
    onSystemPipAvailabilityChanged: (Boolean) -> Unit,
    interactiveResize: Boolean,
    modifier: Modifier,
    onState: (PlaybackState) -> Unit,
) {
    val currentCallback by rememberUpdatedState(onState)
    val latestControlsCallback by rememberUpdatedState(onControlsVisibilityChanged)
    val readStreamDetails by rememberUpdatedState(streamInfoOpen)
    val latestTemporarySpeedCallback by rememberUpdatedState(onTemporarySpeedChanged)
    val latestPipCallback by rememberUpdatedState(onSystemPipChanged)
    val latestPipAvailabilityCallback by rememberUpdatedState(onSystemPipAvailabilityChanged)
    // The bridge is latched when this native player session is created.
    val bridge = remember { IosPlayerBridgeFactory.create() }
    val density = LocalDensity.current
    val windowSize = LocalWindowInfo.current.containerSize
    val isIpad = with(density) {
        windowSize.width.toDp() >= 600.dp || windowSize.height.toDp() >= 600.dp
    }

    if (bridge == null) {
        LaunchedEffect(Unit) {
            currentCallback(
                PlaybackState(
                    loading = false,
                error = "The selected iOS player is not registered in this build.",
                engine = NativePlaybackEngine.MPVKit,
                ),
            )
        }
        Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
            Text(
                "iOS playback is unavailable in this build.",
                color = Color.White.copy(alpha = .72f),
                modifier = Modifier.padding(24.dp),
            )
        }
        return
    }

    val screenReader = LocalScreenReader.current
    val sourceMonitor = remember(bridge) { MpvSourceMonitor() }
    val seekTo: (Long) -> Unit = { position ->
        sourceMonitor.seekTo(position)
        bridge.seekTo(position)
    }
    var controlsVisible by remember(bridge, loadId) { mutableStateOf(true) }
    var optionsExpanded by remember(loadId) { mutableStateOf(false) }
    LaunchedEffect(controlsVisible) { if (!controlsVisible) optionsExpanded = false }
    val seekFeedback = remember(bridge, loadId) { DoubleTapSeekFeedback() }
    var dragging by remember(bridge, loadId) { mutableStateOf(false) }
    var draggedPosition by remember(bridge, loadId) { mutableLongStateOf(0L) }
    var positionMs by remember(bridge, loadId) { mutableLongStateOf(0L) }
    var bufferedPositionMs by remember(bridge, loadId) { mutableLongStateOf(0L) }
    var durationMs by remember(bridge, loadId) { mutableLongStateOf(0L) }
    var playing by remember(bridge, loadId) { mutableStateOf(false) }
    var buffering by remember(bridge, loadId) { mutableStateOf(false) }
    var playbackSpeed by remember(bridge, loadId) { mutableFloatStateOf(1f) }
    var resizeMode by remember(bridge, loadId) { mutableIntStateOf(0) }
    var showRemainingTime by remember(bridge, loadId) { mutableStateOf(false) }
    var chapters by remember(bridge, loadId) { mutableStateOf<List<PlayerChapter>>(emptyList()) }
    var chaptersOpen by remember(bridge, loadId) { mutableStateOf(false) }
    var trackPanel by remember(bridge, loadId) { mutableStateOf<Int?>(null) }
    var syncByEarOpen by remember(bridge, loadId) { mutableStateOf(false) }
    LaunchedEffect(trackPanel, chaptersOpen) { onOverlayVisibilityChanged(trackPanel != null || chaptersOpen) }
    var speedMenuOpen by remember(bridge, loadId) { mutableStateOf(false) }
    var playbackReady by remember(bridge, loadId) { mutableStateOf(false) }
    var audioTracks by remember(bridge, loadId) { mutableStateOf<List<IosTrack>>(emptyList()) }
    var subtitleTracks by remember(bridge, loadId) { mutableStateOf<List<IosTrack>>(emptyList()) }
    var lastDiagnosticPlaybackState by remember(bridge, loadId) { mutableStateOf<String?>(null) }

    val encodedHeaders = remember(requestHeaders) {
        Json.encodeToString<Map<String, String>>(requestHeaders)
    }
    val encodedSubtitles = remember(subtitles) {
        Json.encodeToString(subtitles)
    }

    LaunchedEffect(bridge, windowSize) {
        if (windowSize.width > 1 && windowSize.height > 1) {
            bridge.syncVideoSurfaceLayout(
                width = with(density) { windowSize.width.toDp().value.toDouble() },
                height = with(density) { windowSize.height.toDp().value.toDouble() },
            )
        }
    }

    val burnInMenu = LocalBurnInMenu.current
    LaunchedEffect(bridge, loadId, url, encodedHeaders, startPositionMs) {
        showRemainingTime = false
        resizeMode = 0
        playbackReady = false
        url?.takeIf(String::isNotBlank)?.let {
            // Set preferences before mpv opens the asset so its initial
            // stream choice matches the app settings, not the first stream.
            bridge.setPreferredAudioLanguage(iosPreferredLanguageCode(preferredAudioLanguage))
            bridge.setAudioMixingEnabled(playbackTuning.mixAudioWithOtherApps)
            bridge.setSubtitlePreferences(preferredSubtitleLanguage, secondarySubtitleLanguage, subtitlesResolved, forcedSubtitlesOnly)
            bridge.setSubtitleDelay(subtitleDelayMs)
            sourceMonitor.reset(startPositionMs)
            bridge.loadFile(
                url = it,
                loadId = loadId,
                initialPositionMs = startPositionMs.coerceAtLeast(0),
                readAheadSeconds = playbackTuning.boundedReadAheadSeconds ?: 0,
                hardwareDecoding = playbackTuning.hardwareDecoding,
                headersJson = encodedHeaders,
                subtitlesJson = encodedSubtitles,
                audioTrack = burnInMenu?.audio ?: -1,
                pickedSubtitle = burnInMenu?.picked?.key,
            )
            if (active) bridge.play() else bridge.pause()
        }
    }

    LaunchedEffect(bridge, playbackTuning.mixAudioWithOtherApps) {
        bridge.setAudioMixingEnabled(playbackTuning.mixAudioWithOtherApps)
    }

    LaunchedEffect(bridge, encodedSubtitles, preferredSubtitleLanguage, secondarySubtitleLanguage, subtitlesResolved, forcedSubtitlesOnly) {
        bridge.updateExternalSubtitles(encodedSubtitles)
        bridge.setSubtitlePreferences(preferredSubtitleLanguage, secondarySubtitleLanguage, subtitlesResolved, forcedSubtitlesOnly)
    }

    LaunchedEffect(bridge, subtitleDelayMs) {
        bridge.setSubtitleDelay(subtitleDelayMs)
    }

    LaunchedEffect(bridge, active) {
        if (active) {
            bridge.play()
        } else {
            bridge.pause()
            bridge.stopPictureInPicture()
        }
    }

    LaunchedEffect(bridge, contentTitle, contentSubtitle, contentArtwork) {
        val title = contentTitle?.trim().orEmpty()
        if (title.isEmpty()) {
            bridge.clearNowPlayingMetadata()
        } else {
            bridge.updateNowPlayingMetadata(title, contentSubtitle, contentArtwork)
        }
    }

    LaunchedEffect(bridge, transportEnabled) { bridge.setTransportEnabled(transportEnabled) }

    LaunchedEffect(bridge, command?.sequence) {
        when (val next = command?.command) {
            is PlaybackCommand.PartyState -> {
                next.seekMs?.let(seekTo)
                bridge.setPlaybackSpeed(next.rate)
                if (next.playing) bridge.play() else bridge.pause()
            }
            PlaybackCommand.Play -> bridge.play()
            PlaybackCommand.Pause -> bridge.pause()
            is PlaybackCommand.SeekTo -> seekTo(next.positionMs.coerceAtLeast(0))
            PlaybackCommand.EnterSystemPip -> bridge.startPictureInPicture()
            PlaybackCommand.RetryVideoOutput -> bridge.retryVideoOutput()
            null -> Unit
        }
    }

    LaunchedEffect(bridge, resizeMode) {
        bridge.setResizeMode(resizeMode)
    }

    LaunchedEffect(bridge, preferredAudioLanguage) {
        bridge.setPreferredAudioLanguage(iosPreferredLanguageCode(preferredAudioLanguage))
    }

    val showChrome = controlsEnabled && playbackReady && presentation != PlaybackPresentation.Mini
    var playerHeight by remember { mutableIntStateOf(0) }
    var bottomControlsHeight by remember { mutableIntStateOf(0) }
    val controlsTopPadding = 14.dp
    val subtitleGap = with(density) {
        (if (compactControls) CompactSubtitleClearanceAdjustment - controlsTopPadding else 8.dp).roundToPx()
    }
    val targetSubtitleClearance = if (
        showChrome && presentation == PlaybackPresentation.FullScreen && playerHeight > 0 && bottomControlsHeight > 0
    ) {
        (bottomControlsHeight + subtitleGap).toFloat() / playerHeight
    } else {
        0f
    }
    val subtitleClearance by animateFloatAsState(
        targetSubtitleClearance, animationSpec = fadeSpec(), label = "Subtitle clearance",
    )
    LaunchedEffect(bridge, subtitleStyle, subtitleClearance) {
        bridge.setSubtitleStyle(
            subtitleStyle.sizePercent, subtitleStyle.offsetPercent, subtitleStyle.outline, subtitleClearance.toDouble(),
        )
    }

    LaunchedEffect(controlsVisible) {
        latestControlsCallback(controlsVisible)
    }

    LaunchedEffect(bridge, loadId, presentation) {
        val callback = onState
        while (isActive) {
            if (bridge.getLoadId() != loadId) {
                delay(50)
                continue
            }
            val next = sourceMonitor.check(PlaybackState(
                loading = bridge.getIsLoading(),
                buffering = bridge.getIsBuffering(),
                playing = bridge.getIsPlaying(),
                rate = bridge.getPlaybackSpeed().toDouble(),
                positionMs = bridge.getPositionMs().coerceAtLeast(0),
                durationMs = bridge.getDurationMs().coerceAtLeast(0),
                bufferedPositionMs = bridge.getBufferedPositionMs(),
                // The bridge only reports buffering while it should be playing.
                waitingForData = bridge.getIsBuffering(),
                videoWidth = bridge.getVideoWidth(),
                videoHeight = bridge.getVideoHeight(),
                streamDetails = if (readStreamDetails && !bridge.getIsLoading()) bridge.streamDetails() else null,
                chapters = if (live || bridge.getIsLoading()) emptyList() else parseMpvChapters(bridge.getChaptersJson()),
                audioTrack = bridge.readAudioTracks().map(IosTrack::selected).playingTrack(),
                ended = bridge.getIsEnded(),
                error = bridge.getErrorMessage().ifBlank { null },
                engine = NativePlaybackEngine.MPVKit,
                pipReady = !bridge.getIsLoading() &&
                    bridge.getDurationMs() > 0 &&
                    bridge.getVideoWidth() > 0 &&
                    bridge.getVideoHeight() > 0 &&
                    bridge.getErrorMessage().isBlank(),
            ))
            callback(next)
            val diagnosticState = "loading=${next.loading} buffering=${next.buffering} playing=${next.playing} " +
                "positionMs=${next.positionMs} durationMs=${next.durationMs} video=${next.videoWidth}x${next.videoHeight} " +
                "ended=${next.ended} error=${next.error != null}"
            if (diagnosticState != lastDiagnosticPlaybackState) {
                lastDiagnosticPlaybackState = diagnosticState
                DiagnosticLogStore.debug("playback/state", diagnosticState)
            }
            if (!dragging) positionMs = next.positionMs
            durationMs = next.durationMs
            chapters = next.chapters
            bufferedPositionMs = next.bufferedPositionMs
            playbackReady = playbackReady || (
                !next.loading &&
                    !next.buffering &&
                    next.videoWidth > 0 &&
                    next.videoHeight > 0 &&
                    (next.durationMs > 0 || next.playing)
            )
            playing = next.playing
            buffering = next.buffering
            playbackSpeed = bridge.getPlaybackSpeed()
            latestPipAvailabilityCallback(bridge.isPictureInPictureSupported())
            latestPipCallback(bridge.isPictureInPictureActive())
            delay(500)
        }
    }


    LaunchedEffect(bridge, trackPanel) {
        if (trackPanel == null) return@LaunchedEffect
        audioTracks = bridge.readAudioTracks()
        subtitleTracks = bridge.readSubtitleTracks()
        while (isActive) {
            audioTracks = bridge.readAudioTracks()
            subtitleTracks = bridge.readSubtitleTracks()
            delay(500)
        }
    }

    LaunchedEffect(bridge, presentation) {
        // Full-screen playback owns system chrome for the whole session. Keeping
        // it hidden while controls are shown avoids a status-bar flash whenever
        // the user taps to reveal the player overlay.
        bridge.setImmersivePlayback(
            presentation == PlaybackPresentation.FullScreen ||
                presentation == PlaybackPresentation.SystemPip,
        )
    }

    LaunchedEffect(screenReader) { if (screenReader) controlsVisible = true }
    LaunchedEffect(presentation) {
        controlsVisible = presentation != PlaybackPresentation.Mini
    }

    val playerPanelOpen = LocalAppPlayerPanelOpen.current || trackPanel != null || chaptersOpen
    LaunchedEffect(controlsVisible, playing, playerPanelOpen, speedMenuOpen, optionsExpanded, compactControls && dragging, presentation, screenReader) {
        if (!playerPanelOpen && !screenReader && presentation == PlaybackPresentation.FullScreen && controlsVisible && playing && !speedMenuOpen && !optionsExpanded && (!compactControls || !dragging)) {
            delay(4_000)
            controlsVisible = false
        }
    }

    DisposableEffect(bridge) {
        onDispose {
            bridge.setImmersivePlayback(false)
            bridge.destroy()
        }
    }

    LaunchedEffect(bridge, interactiveResize) {
        bridge.setInteractiveResize(interactiveResize)
    }

    val doubleTapSlopPx = with(density) { 48.dp.toPx() }
    Box(
        modifier
            .background(Color.Black)
            .pointerInput(bridge, resizeMode) {
                detectTransformGestures { _, _, zoom, _ ->
                    val next = when {
                        zoom > 1.04f -> if (isIpad) 1 else 2
                        zoom < .96f -> 0
                        else -> resizeMode
                    }
                    if (next != resizeMode) resizeMode = next
                }
            }
            .pointerInput(bridge, touchGestures, holdToSpeed, playbackReady, doubleTapSlopPx) {
                detectMovementTolerantPlayerGestures(
                    touchGestures = touchGestures,
                    holdToSpeed = holdToSpeed,
                    holdToSpeedReady = playbackReady,
                    doubleTapSlopPx = doubleTapSlopPx,
                    currentSpeed = bridge::getPlaybackSpeed,
                    setSpeed = bridge::setPlaybackSpeed,
                    onTemporarySpeedChanged = latestTemporarySpeedCallback,
                    onTap = {
                        DiagnosticLogStore.debug("playback/touch", "player surface tap controlsVisible=$controlsVisible")
                        controlsVisible = !controlsVisible
                    },
                    onDoubleTap = { offset ->
                        val forwardTap = offset.x >= size.width / 2f
                        seekFeedback.record(forwardTap)
                        sourceMonitor.seekBy(if (forwardTap) 10_000 else -10_000)
                        bridge.seekBy(if (forwardTap) 10_000 else -10_000)
                    },
                )
            },
    ) {
        UIKitViewController(
            factory = { bridge.createPlayerViewController() },
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { size ->
                    playerHeight = size.height
                    if (size.width > 1 && size.height > 1) {
                        bridge.syncVideoSurfaceLayout(
                            width = with(density) { size.width.toDp().value.toDouble() },
                            height = with(density) { size.height.toDp().value.toDouble() },
                        )
                    }
                },
            onResize = { viewController, rect ->
                viewController.view.setFrame(rect)
                rect.useContents {
                    if (size.width > 1 && size.height > 1) {
                        bridge.syncVideoSurfaceLayout(
                            width = size.width,
                            height = size.height,
                        )
                    }
                }
            },
            interactive = false,
        )

        if (showChrome) FadingChrome(controlsVisible && !playerPanelOpen, Modifier.fillMaxSize(), FadeMillis) {
            // Keep clearance until the bottom controls finish fading out.
            DisposableEffect(Unit) {
                onDispose { bottomControlsHeight = 0 }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = if (compactControls) .22f else .42f)),
            ) {
                Box(Modifier.fillMaxSize()) {
                    if (shouldShowCenterPlaybackControl(dragging, buffering, presentation == PlaybackPresentation.SystemPip)) {
                        FilledIconButton(
                            onClick = {
                                if (!transportEnabled) return@FilledIconButton
                                if (playing) {
                                    bridge.pause()
                                    playing = false
                                } else {
                                    bridge.play()
                                    playing = true
                                }
                                controlsVisible = true
                            },
                            modifier = Modifier.align(Alignment.Center).size(64.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = Color.White,
                                contentColor = Color.Black,
                            ),
                        ) {
                            Icon(
                                if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                if (playing) "Pause" else "Play",
                                modifier = Modifier.size(38.dp),
                            )
                        }
                    }
                    if (hasNextEpisode && !dragging) {
                        FilledIconButton(
                            onClick = { onNextEpisode(); controlsVisible = true },
                            modifier = Modifier.align(Alignment.Center).offset(x = 70.dp).size(52.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.Black.copy(alpha = .72f), contentColor = Color.White),
                        ) {
                            Icon(Icons.Rounded.SkipNext, "Next episode", modifier = Modifier.size(30.dp))
                        }
                    }
                }

                val compactInsets = compactPlayerLandscapeInsets(compactControls)
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .onSizeChanged { bottomControlsHeight = it.height }
                        .padding(horizontal = compactInsets?.horizontal ?: 18.dp)
                        .padding(top = controlsTopPadding, bottom = compactInsets?.bottom ?: PLAYER_CONTROLS_BOTTOM_PADDING_DP.dp),
                ) {
                    if (!live) PlayerTimeline(
                        compact = compactControls,
                        bufferedPositionMs = bufferedPositionMs,
                        enabled = !compactControls || transportEnabled,
                        chapters = chapters,
                        seeking = dragging,
                        value = (if (dragging) draggedPosition else positionMs).toFloat(),
                        onValueChange = {
                            dragging = true
                            draggedPosition = it.toLong()
                        },
                        onValueChangeFinished = {
                            seekTo(draggedPosition)
                            positionMs = draggedPosition
                            dragging = false
                            controlsVisible = true
                        },
                        durationMs = durationMs,
                    )
                    val displayedPosition = if (dragging) draggedPosition else positionMs
                    val elapsed = formatPlayerTime(displayedPosition)
                    val end = if (showRemainingTime) {
                        "-${formatPlayerTime((durationMs - displayedPosition).coerceAtLeast(0))}"
                    } else {
                        formatPlayerTime(durationMs)
                    }
                    val toggleTime = {
                        showRemainingTime = !showRemainingTime
                        controlsVisible = true
                    }
                    if (!compactControls) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        IosPlayerTimePill(if (live) "● Live" else elapsed)
                        if (!live) IosPlayerTimePill(
                            value = end,
                            onClick = toggleTime,
                            contentDescription = if (showRemainingTime) {
                                "Time remaining. Tap to show end time."
                            } else {
                                "End time. Tap to show time remaining."
                            },
                        )
                    }
                    run {
                        val haptics = LocalHapticFeedback.current
                        val speeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f)
                        val showLabel = !compactControls
                        val selectPlaybackSpeed: (Float) -> Unit = { speed ->
                            if (transportEnabled) {
                                bridge.setPlaybackSpeed(speed)
                                playbackSpeed = speed
                                onSpeedSelected(speed)
                            }
                        }
                        val speedControl: @Composable () -> Unit = {
                            Box {
                                IosPlayerBottomAction(
                                    Icons.Rounded.Speed,
                                    "${playbackSpeed.trimSpeed()}×",
                                    showLabel = showLabel,
                                    onLongClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        speedMenuOpen = true
                                        controlsVisible = true
                                    },
                                ) {
                                    val index = speeds.indexOfFirst { it == playbackSpeed }.takeIf { it >= 0 } ?: 2
                                    selectPlaybackSpeed(speeds[(index + 1) % speeds.size])
                                    controlsVisible = true
                                }
                                DropdownMenu(
                                    expanded = speedMenuOpen,
                                    onDismissRequest = { speedMenuOpen = false },
                                    modifier = Modifier.width(176.dp).background(Color(0xFF151518)),
                                    shape = RoundedCornerShape(16.dp),
                                    containerColor = Color(0xFF151518),
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = .16f)),
                                    shadowElevation = 12.dp,
                                ) {
                                    Text(
                                        "Playback speed",
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        color = Color.White.copy(alpha = .58f),
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                    speeds.forEach { speed ->
                                        val selected = speed == playbackSpeed
                                        DropdownMenuItem(
                                            modifier = Modifier.padding(horizontal = 6.dp).clip(RoundedCornerShape(10.dp)).background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = .13f) else Color.Transparent),
                                            text = { Text("${speed.trimSpeed()}×", color = if (selected) Color.White else Color.White.copy(alpha = .78f), fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
                                            trailingIcon = if (selected) {{ Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp)) }} else null,
                                            onClick = {
                                                selectPlaybackSpeed(speed)
                                                speedMenuOpen = false
                                                controlsVisible = true
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        val resizeControl: @Composable () -> Unit = {
                            IosPlayerBottomAction(
                                Icons.Rounded.AspectRatio,
                                iosResizeModeLabel(resizeMode),
                                showLabel = showLabel,
                            ) {
                                resizeMode = nextIosResizeMode(resizeMode)
                                controlsVisible = true
                            }
                        }
                        val audio: PlayerOption = {
                            IosPlayerBottomAction(Icons.Rounded.Headphones, "Audio", showLabel) {
                                audioTracks = bridge.readAudioTracks()
                                subtitleTracks = bridge.readSubtitleTracks()
                                trackPanel = 0
                                controlsVisible = true
                            }
                        }
                        val subtitlesOption: PlayerOption = {
                            IosPlayerBottomAction(
                                if (compactControls) Icons.Outlined.ClosedCaption else Icons.Rounded.Subtitles,
                                "Subtitles",
                                showLabel,
                            ) {
                                audioTracks = bridge.readAudioTracks()
                                subtitleTracks = bridge.readSubtitleTracks()
                                trackPanel = 1
                                controlsVisible = true
                            }
                        }
                        val sources: PlayerOption = {
                            IosPlayerBottomAction(if (compactControls) Icons.Rounded.SwapHoriz else Icons.Rounded.Tune, "Sources", showLabel, onClick = onSources)
                        }
                        val episodes: PlayerOption = {
                            IosPlayerBottomAction(if (compactControls) Icons.Rounded.VideoLibrary else Icons.Rounded.PlaylistPlay, "Episodes", showLabel, onClick = onEpisodes)
                        }
                        val chapterList: PlayerOption = {
                            IosPlayerBottomAction(Icons.Rounded.Theaters, "Chapters", showLabel) {
                                chaptersOpen = true
                                controlsVisible = true
                            }
                        }
                        val hasChapters = chapters.isNotEmpty() && transportEnabled
                        val actions = buildList {
                            if (compactControls) {
                                add(subtitlesOption)
                                add(audio)
                                if (hasSources) add(sources)
                                if (hasEpisodes) add(episodes)
                                add(speedControl)
                                if (isIpad) add(resizeControl)
                                add { IosPlayerBottomAction(Icons.Rounded.Info, "Playback info", false, onClick = onStreamInfo) }
                                if (onOpenExternally != null) {
                                    add { IosPlayerBottomAction(Icons.Rounded.OpenInNew, "Open in external player", false, onClick = onOpenExternally) }
                                }
                            } else {
                                add(speedControl)
                                if (isIpad) add(resizeControl)
                                add(audio)
                                add(subtitlesOption)
                                if (hasSources) add(sources)
                                if (hasEpisodes) add(episodes)
                            }
                        }
                        PlayerOptionsRow(
                            compact = compactControls,
                            expanded = optionsExpanded,
                            onExpandedChange = { optionsExpanded = it },
                            time = { if (live) IosPlayerTimePill("● Live") else CompactPlayerTime(elapsed, end, showRemainingTime, toggleTime) },
                            actions = actions,
                            hidden = if (hasChapters) listOf(chapterList) else emptyList(),
                        )
                    }
                }
            }
        }

        trackPanel?.let { panel ->
            PlayerPanel(if (panel == 1) "Subtitles" else "Audio tracks", onDismiss = { trackPanel = null }) {
                if (panel == 1) {
                    fun select(trackId: Int) {
                        bridge.selectSubtitleTrack(trackId)
                        val track = subtitleTracks.firstOrNull { it.id == trackId }
                        burnInMenu?.onOtherPicked?.invoke()
                        onTrackChoice(subtitleChoice(track != null, track?.language, track?.label))
                        subtitleTracks = subtitleTracks.map { it.copy(selected = it.id == trackId) }
                    }
                    PlayerSubtitlePanel(
                        playerTracks = subtitleTracks.map { track ->
                            PlayerTrack(
                                // An add-on subtitle gets another id once it is downloaded.
                                track.url.ifBlank { track.id.toString() }, track.languageKey, track.languageName, track.variantName,
                                selected = track.selected, external = track.external, image = isImageSubtitle(track.codec),
                            ) { select(track.id) }
                        },
                        preferredLanguage = iosPreferredLanguageCode(preferredSubtitleLanguage),
                        loading = !subtitlesResolved,
                        onPlayerOff = { select(-1) },
                        style = subtitleStyle,
                        onStyleChange = onSubtitleStyleChanged,
                        delayMs = subtitleDelayMs,
                        onDelayChange = onSubtitleDelayChanged,
                        onSyncByEar = { trackPanel = null; syncByEarOpen = true },
                        // Auto sync compares the selected add-on subtitle with the video's embedded subtitle timing.
                        onAutoSync = {
                            val selected = bridge.readSubtitleTracks().firstOrNull { it.selected && it.external }
                            autoSyncSubtitle(url, requestHeaders, selected?.url)
                        },
                        onDismiss = { trackPanel = null },
                    )
                } else {
                    PlayerAudioSheet(
                        tracks = audioTracks.map { track ->
                            AudioSheetTrack(track.audioDisplay(), track.selected, enabled = true) {
                                bridge.selectAudioTrack(track.id)
                                onTrackChoice(audioChoice(track.language, track.label))
                                trackPanel = null
                            }
                        },
                        onDismiss = { trackPanel = null },
                    )
                }
            }
        }

        if (chaptersOpen) {
            val dismiss = { chaptersOpen = false }
            PlayerPanel("Chapters", dismiss) { PlayerChapterSheet(chapters, positionMs, seekTo, dismiss) }
        }

        if (syncByEarOpen && !playerPanelOpen) {
            SubtitleSyncByEarCard(
                delayMs = subtitleDelayMs,
                onDelayChange = onSubtitleDelayChanged,
                positionMs = { bridge.getCurrentPositionMs().coerceAtLeast(0) },
                onClose = { syncByEarOpen = false },
                modifier = Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 16.dp, start = 16.dp, end = 16.dp),
            )
        }

        DoubleTapSeekOverlay(
            feedback = seekFeedback,
            modifier = Modifier.matchParentSize(),
        )
    }
}

private fun IosPlayerBridge.readAudioTracks(): List<IosTrack> =
    (0 until getAudioTrackCount()).map { index ->
        IosTrack(
            id = getAudioTrackId(index),
            label = getAudioTrackLabel(index).ifBlank { "Audio ${index + 1}" },
            language = getAudioTrackLang(index),
            localizedLanguage = getAudioTrackLanguageName(index),
            codec = getAudioTrackCodec(index),
            channels = getAudioTrackChannels(index),
            channelCount = getAudioTrackChannelCount(index),
            sampleRate = getAudioTrackSampleRate(index),
            bitrate = getAudioTrackBitrate(index),
            selected = isAudioTrackSelected(index),
        )
    }

private fun IosPlayerBridge.readSubtitleTracks(): List<IosTrack> =
    (0 until getSubtitleTrackCount()).map { index ->
        IosTrack(
            id = getSubtitleTrackId(index),
            label = getSubtitleTrackLabel(index).ifBlank { "Subtitle ${index + 1}" },
            language = getSubtitleTrackLang(index),
            codec = getSubtitleTrackCodec(index),
            external = isSubtitleTrackExternal(index),
            url = getSubtitleTrackUrl(index),
            selected = isSubtitleTrackSelected(index),
        )
    }

@Composable
private fun IosPlayerTimePill(
    value: String,
    onClick: (() -> Unit)? = null,
    contentDescription: String? = null,
) {
    val interactionModifier = if (onClick != null) {
        Modifier
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription?.let { this.contentDescription = it } }
    } else {
        Modifier
    }
    Surface(
        modifier = interactionModifier,
        color = Color.Black.copy(alpha = .65f),
        shape = RoundedCornerShape(18.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .22f)),
    ) {
        Text(
            value,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

private fun nextIosResizeMode(mode: Int): Int = when (mode) {
    0 -> 1
    1 -> 2
    else -> 0
}

private fun iosResizeModeLabel(mode: Int): String = when (mode) {
    1 -> "Fill"
    2 -> "Zoom"
    else -> "Fit"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IosPlayerBottomAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    showLabel: Boolean,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .then(if (showLabel) Modifier else Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, label, tint = Color.White)
        if (showLabel) {
            Spacer(Modifier.width(5.dp))
            Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun IosTrack.audioDisplay(): AudioTrackDisplay = audioTrackDisplay(
    AudioTrackDisplayInfo(
        title = label,
        languageCode = language,
        languageName = audioLanguageName,
        codec = codec,
        channels = channels,
        channelCount = channelCount.takeIf { it > 0 },
        sampleRate = sampleRate.takeIf { it > 0 },
        bitrate = bitrate.takeIf { it > 0 },
    ),
    fallback = "Audio $id",
)

private val IosTrack.languageKey: String
    get() = iosSubtitleLanguageKey(language, label)

private val IosTrack.languageName: String
    get() = localizedLanguage.ifBlank {
        languageName(languageKey) ?: label.takeIf { languageKey != "und" }.orEmpty().ifBlank { "Unknown language" }
    }

private val IosTrack.audioLanguageName: String
    get() = localizedLanguage.ifBlank { languageName(languageKey) ?: "Unknown language" }

private val IosTrack.variantName: String
    get() {
        if (external) return "${label.ifBlank { "Add-on subtitle" }} · External"
        val subtitleCodec = codec.trim().takeIf(String::isNotBlank)?.lowercase()
        return subtitleCodec?.let { "${languageName}: $it" } ?: "Embedded"
    }

private fun iosSubtitleLanguageKey(language: String, label: String): String =
    trackLanguageCode(language, label) ?: "und"

/** Language a stored preference asks for on this device; blank when it names none. */
private fun iosPreferredLanguageCode(preference: String): String =
    preferredLanguageCode(preference, NSLocale.currentLocale.languageCode).orEmpty()

private fun IosPlayerBridge.streamDetails(): PlaybackStreamDetails {
    val audio = readAudioTracks().firstOrNull(IosTrack::selected)
    val subtitle = readSubtitleTracks().firstOrNull(IosTrack::selected)
    return PlaybackStreamDetails(
        videoCodec = getVideoCodec(),
        frameRate = getVideoFrameRate(),
        videoBitrate = getVideoBitrate(),
        audio = audio?.let { playbackTrackName(it.label, it.language) },
        audioCodec = audio?.codec,
        audioChannels = audio?.channelCount,
        subtitle = subtitle?.let { playbackTrackName(it.label, it.language) },
    )
}
