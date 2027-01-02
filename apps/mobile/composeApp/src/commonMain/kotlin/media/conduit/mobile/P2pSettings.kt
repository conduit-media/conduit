package media.conduit.mobile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import media.conduit.mobile.downloads.formatBytes
import media.conduit.mobile.foundation.DevicePreferences
import media.conduit.mobile.foundation.TorrentCacheSize
import media.conduit.mobile.foundation.TorrentConnections

/** Mirror the device preferences for the next torrent, like [p2pPermitted]. */
internal var p2pCacheSize = TorrentCacheSize.Default
internal var p2pConnections = TorrentConnections.Balanced

/** Whether a torrent is open. Snapshot state, so the cache row follows it. */
internal var p2pRunning by mutableStateOf(false)

/** Held while a torrent starts, because clearing the cache then would make it fail. */
internal val p2pCacheLock = Mutex()

/** The bytes that torrents take up on this device, or null when that is unknown. */
internal suspend fun torrentCacheUsed(directory: String, clear: Boolean = false): Long? = withContext(Dispatchers.Default) {
    p2pCacheLock.withLock {
        val engine = createP2pEngine() ?: return@withLock null
        try {
            (engine.dispatch(EngineAction.P2pCache(cacheDirectory = directory, clear = clear)) as? EngineState.P2pCache)?.usedBytes
        } finally {
            engine.close()
        }
    }
}

internal class TorrentCache(private val directory: () -> String, private val scope: CoroutineScope) {
    private var used by mutableStateOf<Long?>(null)
    private var failed by mutableStateOf(false)
    var clearing by mutableStateOf(false)
        private set

    val clearable: Boolean get() = !clearing && !p2pRunning && (used ?: 0) > 0
    val description: String get() = torrentCacheDescription(used, p2pRunning, failed)

    suspend fun refresh() {
        used = torrentCacheUsed(directory())
        if (used == 0L) failed = false
    }

    fun clear() {
        if (!clearable) return
        clearing = true
        scope.launch {
            failed = torrentCacheUsed(directory(), clear = true) == null
            refresh()
            clearing = false
        }
    }
}

internal fun torrentCacheDescription(used: Long?, running: Boolean, failed: Boolean): String = when {
    used == null -> "Checking..."
    running -> "${formatBytes(used)} used by the open video. Deleted when you close it."
    failed -> "Could not clear ${formatBytes(used)}. Try again."
    used == 0L -> "Empty"
    else -> "${formatBytes(used)} used"
}

@Composable
internal fun rememberTorrentCache(): TorrentCache {
    val environment = rememberP2pEnvironment()
    val scope = rememberCoroutineScope()
    val cache = remember(environment) { TorrentCache({ environment.cacheDirectory }, scope) }
    // A video in the miniplayer goes on downloading.
    LaunchedEffect(cache, p2pRunning) {
        do {
            cache.refresh()
            delay(2_000)
        } while (p2pRunning)
    }
    return cache
}

/** The rows below "Allow P2P sources". */
@Composable
internal fun TorrentSettings(support: SettingsSupport, update: (DevicePreferences) -> Unit) {
    var sizePicker by remember { mutableStateOf(false) }
    var connectionsPicker by remember { mutableStateOf(false) }
    val preferences = support.preferences
    if (support.has(Setting.TorrentCacheSize)) {
        SettingsValueAction(Setting.TorrentCacheSize, preferences.torrentCacheSize.label) { sizePicker = true }
        SettingsValueAction(Setting.TorrentConnections, preferences.torrentConnections.label) { connectionsPicker = true }
    }
    val cache = rememberTorrentCache()
    Row(
        Modifier.searchTarget(Setting.TorrentCache).fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(Setting.TorrentCache.title, style = SettingsTitleStyle)
            Text(cache.description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp))
        }
        ConduitButton(DialogAction("Clear", enabled = cache.clearable, busy = cache.clearing) { cache.clear() }, small = true)
    }
    if (sizePicker) ConduitDialog("Torrent cache size", onDismiss = { sizePicker = false }, message = TorrentCacheSize.Description, cancel = null) {
        TorrentCacheSize.entries.forEach { size ->
            DialogChoice(size.label, size == preferences.torrentCacheSize) {
                update(preferences.copy(torrentCacheSize = size))
                sizePicker = false
            }
        }
    }
    if (connectionsPicker) ConduitDialog("Torrent connections", onDismiss = { connectionsPicker = false }, message = "Applies to the next torrent.", cancel = null) {
        TorrentConnections.entries.forEach { connections ->
            DialogChoice(connections.label, connections == preferences.torrentConnections, connections.description) {
                update(preferences.copy(torrentConnections = connections))
                connectionsPicker = false
            }
        }
    }
}
