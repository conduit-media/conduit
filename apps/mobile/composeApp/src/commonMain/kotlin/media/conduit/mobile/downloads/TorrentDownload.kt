package media.conduit.mobile.downloads

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import media.conduit.mobile.EngineAction
import media.conduit.mobile.EngineState
import media.conduit.mobile.P2pSource
import media.conduit.mobile.P2pStatus
import media.conduit.mobile.createP2pEngine
import media.conduit.mobile.foundation.DevicePreferences

private const val PollMs = 500L

/** How long nobody may send anything before a torrent makes way for the next download. */
private const val StalledPolls = 5 * 60 * 1000 / PollMs

/**
 * Downloads a queued torrent into [folder], which keeps the unfinished part between calls, and leaves the swarm. True
 * once the video is in place. Otherwise the download has failed and says why. Cancelling it pauses the transfer.
 */
internal suspend fun Downloads.transferTorrent(id: String, folder: String, preferences: () -> DevicePreferences): Boolean {
    val torrent = find(id)?.torrent ?: return false
    val problem = withContext(Dispatchers.Default) {
        val engine = createP2pEngine() ?: return@withContext DownloadProblem.NoEngine
        try {
            followTorrent(id, torrent, folder, preferences, engine::dispatch)
        } finally {
            withContext(NonCancellable) { engine.close() }
            update(id) { it.copy(receivedBytes = savedBytes.value[id] ?: 0) }
        }
    } ?: return true
    update(id) { if (it.state == DownloadState.Queued) it.copy(state = DownloadState.Failed, error = problem) else it }
    return false
}

/** Null once the video is complete, or what went wrong. */
internal suspend fun Downloads.followTorrent(
    id: String,
    torrent: P2pSource,
    folder: String,
    preferences: () -> DevicePreferences,
    dispatch: (EngineAction) -> EngineState,
): String? {
    if (!preferences().p2pEnabled) return DownloadProblem.TorrentsOff
    var status = dispatch(
        EngineAction.StartP2p(
            requestId = id,
            source = torrent,
            cacheDirectory = "$folder/torrent",
            connections = preferences().torrentConnections.id,
            saveTo = "$folder/${Downloads.VideoFile}",
        ),
    ).torrentStatus()
    var started = false
    var furthest = 0L
    var idlePolls = 0
    while (true) {
        when (status?.phase) {
            "finished" -> return null
            "ready" -> {
                val total = status.files.firstOrNull { it.index == status.fileIndex }?.size
                // The first report has no file yet.
                if (total != null) {
                    saved(id, status.verifiedBytes)
                    if (find(id)?.totalBytes != total) update(id) { it.copy(totalBytes = total) }
                    val missing = total - status.verifiedBytes + ReservedBytes - freeBytes
                    if (!started && missing > 0) return DownloadProblem.notEnoughStorage(missing)
                    if (freeBytes < ReservedBytes / 2) return DownloadProblem.StorageFull
                    started = true
                }
                idlePolls = if (status.verifiedBytes > furthest) 0 else idlePolls + 1
                furthest = maxOf(furthest, status.verifiedBytes)
                if (idlePolls > StalledPolls) return DownloadProblem.NoPeers
            }
            "resolving" -> Unit
            else -> return when {
                freeBytes < ReservedBytes / 2 -> DownloadProblem.StorageFull
                status?.error == "p2p_no_peers" -> DownloadProblem.NoPeers
                status?.error == "p2p_file_selection" -> DownloadProblem.NoVideo
                else -> DownloadProblem.StoppedResponding
            }
        }
        delay(PollMs)
        if (!preferences().p2pEnabled) return DownloadProblem.TorrentsOff
        status = dispatch(EngineAction.P2pStatus(requestId = id)).torrentStatus()
    }
}

private fun EngineState.torrentStatus(): P2pStatus? = (this as? EngineState.P2pSession)?.status
