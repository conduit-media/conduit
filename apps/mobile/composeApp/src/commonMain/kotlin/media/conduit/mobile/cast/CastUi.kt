package media.conduit.mobile.cast

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import media.conduit.mobile.ConduitButton
import media.conduit.mobile.DialogAction
import media.conduit.mobile.PLAYER_CONTROLS_BOTTOM_PADDING_DP
import media.conduit.mobile.PlaybackPresentation
import media.conduit.mobile.PlaybackRequest
import media.conduit.mobile.PlaybackSessionController
import media.conduit.mobile.PlaybackState
import media.conduit.mobile.PlayerPanel
import media.conduit.mobile.PlayerPanelHeader
import media.conduit.mobile.PlayerTimeline
import media.conduit.mobile.account.createPlatformHttpClient
import media.conduit.mobile.compactPlayerLandscapeInsets
import media.conduit.mobile.playerEpisodeLabel
import media.conduit.mobile.swallowTaps
import media.conduit.mobile.trimSpeed

/** Casting for as long as the player is open. Null where it is not offered. */
@Composable
internal fun rememberCastController(session: PlaybackSessionController, available: Boolean): Pair<CastController, CastPlatform>? {
    val platform = rememberCastPlatform()?.takeIf { available } ?: return null
    val (scope, controller, http) = remember(session) {
        // Outlives the player for a moment, to stop the receiver after the player closed.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val http = lazy { createPlatformHttpClient() }
        Triple(scope, CastController(session, scope) { http.value.contentTypeOf(it) }, http)
    }
    DisposableEffect(controller) {
        onDispose {
            scope.launch {
                controller.close()
                if (http.isInitialized()) http.value.close()
                scope.cancel()
            }
        }
    }
    val state = session.state
    LaunchedEffect(controller, state.sessionId, state.request?.url, state.request?.reloadKey) { controller.sessionChanged() }
    LaunchedEffect(controller, state.command?.sequence) { state.command?.let(controller::command) }
    return controller to platform
}

/** Keeps the system's playback controls and the connection to the receiver while the app is in the background. */
@Composable
internal expect fun CastBackgroundControls(title: String, subtitle: String?, artwork: String?, cast: CastController, playback: () -> PlaybackState)

/** Takes the place of the local player while a receiver shows the video. */
@Composable
internal fun CastPlayer(
    cast: CastController,
    request: PlaybackRequest,
    playback: PlaybackState,
    presentation: PlaybackPresentation,
    controlsEnabled: Boolean,
    compactControls: Boolean,
    panelOpen: Boolean,
    hasNext: Boolean,
    currentPlayback: () -> PlaybackState,
    onNext: () -> Unit,
    onSources: () -> Unit,
    onEpisodes: () -> Unit,
    onDevice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = cast.device?.name.orEmpty()
    CastBackgroundControls(castTitle(request), playerEpisodeLabel(request), request.poster ?: request.artwork, cast, currentPlayback)
    Box(modifier.background(Color.Black)) {
        // Panels let the video show through, which would mix these controls with theirs.
        if (!panelOpen) AsyncImage(
            request.artwork ?: request.poster,
            contentDescription = null,
            modifier = Modifier.fillMaxSize().alpha(.3f),
            contentScale = ContentScale.Crop,
        )
        if (presentation == PlaybackPresentation.Mini) {
            Row(
                Modifier.align(Alignment.Center).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.CastConnected, null, Modifier.size(18.dp), tint = Color.White)
                Text(name, color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else if (controlsEnabled && !panelOpen) {
            val live = playback.durationMs <= 0
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!live) SideButton(Icons.Rounded.Replay10, "Back 10 seconds") { cast.seekBy(-10_000) }
                    FilledIconButton(
                        onClick = { if (playback.playing) cast.pause() else cast.play() },
                        modifier = Modifier.size(64.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White, contentColor = Color.Black),
                    ) {
                        Icon(
                            if (playback.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if (playback.playing) "Pause" else "Play",
                            Modifier.size(38.dp),
                        )
                    }
                    if (!live) SideButton(Icons.Rounded.Forward10, "Forward 10 seconds") { cast.seekBy(10_000) }
                    if (hasNext) SideButton(Icons.Rounded.SkipNext, "Next episode", onNext)
                }
                TextButton(onClick = onDevice) {
                    Icon(Icons.Rounded.CastConnected, null, Modifier.size(20.dp), tint = Color.White)
                    Text("Playing on $name", Modifier.padding(start = 8.dp), color = Color.White, fontWeight = FontWeight.SemiBold)
                }
            }
            CastTimeline(cast, request, playback, live, compactControls, onSources, onEpisodes)
        }
    }
}

@Composable
private fun SideButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(52.dp)) {
        Icon(icon, label, Modifier.size(32.dp), tint = Color.White)
    }
}

@Composable
private fun BoxScope.CastTimeline(
    cast: CastController,
    request: PlaybackRequest,
    playback: PlaybackState,
    live: Boolean,
    compactControls: Boolean,
    onSources: () -> Unit,
    onEpisodes: () -> Unit,
) {
    var dragged by remember(request.url) { mutableStateOf<Float?>(null) }
    val insets = compactPlayerLandscapeInsets(compactControls)
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .padding(horizontal = insets?.horizontal ?: 18.dp)
            .padding(top = 14.dp, bottom = insets?.bottom ?: PLAYER_CONTROLS_BOTTOM_PADDING_DP.dp),
    ) {
        if (!live) {
            PlayerTimeline(
                compact = compactControls,
                bufferedPositionMs = 0,
                value = dragged ?: playback.positionMs.toFloat(),
                durationMs = playback.durationMs,
                enabled = true,
                onValueChange = { dragged = it },
                onValueChangeFinished = {
                    dragged?.let { cast.seekTo(it.toLong()) }
                    dragged = null
                },
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (!live) {
                val rate = playback.rate.toFloat()
                TimelineAction("${rate.trimSpeed()}×") { cast.setRate(CastRates[(CastRates.indexOf(rate) + 1) % CastRates.size]) }
            }
            TimelineAction("Sources", onSources)
            if (request.hasEpisodes) TimelineAction("Episodes", onEpisodes)
            Spacer(Modifier.weight(1f))
            Text(
                if (cast.live) "Live" else if (live) "" else "${formatCastTime(dragged?.toLong() ?: playback.positionMs)} / ${formatCastTime(playback.durationMs)}",
                color = Color.White,
                maxLines = 1,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}

/** The range that Cast devices support. */
private val CastRates = listOf(1f, 1.25f, 1.5f, 2f, .5f, .75f)

@Composable
private fun TimelineAction(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(label, color = Color.White) }
}

internal fun formatCastTime(milliseconds: Long): String {
    val seconds = (milliseconds / 1_000).coerceAtLeast(0)
    val rest = (seconds % 60).toString().padStart(2, '0')
    val minutes = seconds / 60 % 60
    return if (seconds >= 3_600) "${seconds / 3_600}:${minutes.toString().padStart(2, '0')}:$rest" else "$minutes:$rest"
}

@Composable
internal fun CastButton(casting: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(if (casting) Icons.Rounded.CastConnected else Icons.Rounded.Cast, if (casting) "Casting" else "Cast", tint = Color.White)
    }
}

/** Picks a receiver, or shows the one in use. Looks for devices only while it is open. */
@Composable
internal fun CastPanel(cast: CastController, platform: CastPlatform, onDismiss: () -> Unit) {
    val dismiss = {
        cast.clearProblem()
        onDismiss()
    }
    PlayerPanel("Cast", dismiss) {
        Column(Modifier.align(Alignment.CenterStart).widthIn(max = 460.dp)) {
            PlayerPanelHeader("Cast", dismiss)
            Column(
                Modifier.padding(top = 8.dp).swallowTaps().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                cast.problem?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, fontWeight = FontWeight.SemiBold)
                }
                val device = cast.device
                if (device != null) ConnectedDevice(cast, platform, device) else DeviceList(cast, platform)
            }
        }
    }
    // The video has moved to the other device, so there is nothing left to choose.
    val openedCasting = remember { cast.casting }
    LaunchedEffect(cast.casting) { if (cast.casting != openedCasting) onDismiss() }
}

@Composable
private fun ConnectedDevice(cast: CastController, platform: CastPlatform, device: CastDevice) {
    DeviceRow(device.name, if (cast.casting) "Connected" else "Connecting")
    if (cast.casting) Text("Audio and subtitle settings can't be changed while casting.", color = Color.White.copy(alpha = .76f))
    if (cast.casting && device.kind == CastKind.AirPlay) {
        // Only the system can send the sound back to this device.
        AirPlayRow("To stop, choose this device in the AirPlay list", cast, platform)
    } else {
        ConduitButton(DialogAction(if (cast.casting) "Disconnect" else "Cancel", onClick = cast::disconnect))
    }
}

@Composable
private fun DeviceList(cast: CastController, platform: CastPlatform) {
    val discovery = platform.googleCast
    DisposableEffect(discovery) {
        discovery.start()
        onDispose { discovery.stop() }
    }
    val devices by discovery.devices.collectAsState()
    var searchedLong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(6_000)
        searchedLong = true
    }
    if (platform.airPlay != null) AirPlayRow("AirPlay", cast, platform)
    devices.forEach { device ->
        DeviceRow(device.name, null) {
            cast.connect(device) { scope -> GoogleCastPlayer(device.name, scope) { discovery.open(device) } }
        }
    }
    if (devices.isEmpty()) {
        Text(
            if (searchedLong) "No Cast devices found. Check that the TV is on and on the same Wi-Fi as this device."
            else "Looking for Cast devices on your Wi-Fi",
            Modifier.padding(vertical = 10.dp),
        )
    }
}

@Composable
private fun AirPlayRow(label: String, cast: CastController, platform: CastPlatform) {
    Row(
        Modifier.fillMaxWidth().background(Color.White.copy(alpha = .05f), RoundedCornerShape(12.dp)).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        platform.airPlay?.Button({ device, player -> cast.connect(device, player) }, Modifier.size(48.dp))
    }
}

@Composable
private fun DeviceRow(name: String, detail: String?, onClick: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().background(Color.White.copy(alpha = .05f), shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (detail == null) Icons.Rounded.Cast else Icons.Rounded.CastConnected, null)
        Text(name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        detail?.let { Text(it, color = Color.White.copy(alpha = .76f)) }
    }
}
