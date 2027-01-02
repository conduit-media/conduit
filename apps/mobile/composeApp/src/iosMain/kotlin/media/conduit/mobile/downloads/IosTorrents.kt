package media.conduit.mobile.downloads

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import media.conduit.mobile.IosP2pEnvironmentFactory
import media.conduit.mobile.foundation.AppleSettingsStore
import media.conduit.mobile.foundation.DevicePreferencesRepository
import media.conduit.mobile.p2pAvailable
import media.conduit.mobile.p2pRunning
import platform.Foundation.NSUserDefaults

/**
 * Downloads queued torrents one at a time. iOS only transfers links by itself, so these wait while the app is in the
 * background and continue once it is open again. They also wait while a torrent plays: each one opens a file per peer,
 * and iOS allows an app 256. [onComplete] is called with the video in place.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class IosTorrents(private val downloads: Downloads, private val files: DownloadFiles, private val onComplete: () -> Unit) {
    private val preferences = DevicePreferencesRepository(AppleSettingsStore(NSUserDefaults.standardUserDefaults))

    init {
        downloads.scope.launch {
            downloads.items.map { items -> items.firstOrNull(::isWaiting)?.id }.distinctUntilChanged()
                .flatMapLatest { id -> if (id == null) flowOf(null) else whileOpen(id) }.distinctUntilChanged()
                // Pausing, removing or leaving the app cancels the transfer, which keeps what it has.
                .collectLatest { id -> if (id != null) transfer(id) }
        }
    }

    private fun isWaiting(download: Download) =
        download.torrent != null && download.state == DownloadState.Queued && files.savedBytes(download.id) == 0L

    private fun whileOpen(id: String) = flow {
        while (true) {
            // A build without the engine has no environment, and only has to say so.
            emit(id.takeIf { !p2pAvailable || (IosP2pEnvironmentFactory.environment().appActive() && !p2pRunning) })
            delay(1_000)
        }
    }

    private suspend fun transfer(id: String) {
        files.prepare(id)
        downloads.transferring(downloads.active.value + id)
        try {
            downloads.transferTorrent(id, files.folder(id), preferences::load)
        } finally {
            // Also when this was cancelled just as the video got in place.
            if (files.savedBytes(id) > 0L) onComplete()
            downloads.transferring(downloads.active.value - id)
            // Removed while its file was open.
            if (downloads.find(id) == null) files.deleteFiles(id)
        }
    }
}
