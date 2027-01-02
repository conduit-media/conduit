package media.conduit.mobile.cast

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import media.conduit.mobile.AndroidNowPlayingSnapshot
import media.conduit.mobile.AndroidPlayerNowPlayingController
import media.conduit.mobile.PlaybackState
import media.conduit.mobile.tv.isTelevision

private const val ServiceType = "_googlecast._tcp"
private const val StatusIntervalMs = 500L

/** Longer than any video, so that a lost release can't keep the phone awake for good. */
private const val WakeLimitMs = 8 * 60 * 60 * 1_000L

@Composable
internal actual fun rememberCastPlatform(): CastPlatform? {
    val context = LocalContext.current
    return remember(context) {
        // A television is where others cast to.
        if ((context as? Activity)?.isTelevision() == true) null
        else context.applicationContext.getSystemService(NsdManager::class.java)?.let { CastPlatform(NsdCastDiscovery(it)) }
    }
}

/** Finds Cast devices with Android's own service discovery, so it works without Google Play services. */
@Suppress("DEPRECATION") // The replacement for resolveService needs Android 14.
private class NsdCastDiscovery(private val nsd: NsdManager) : CastDiscovery {
    override val devices = MutableStateFlow<List<CastDevice>>(emptyList())

    private val main = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    private val addresses = mutableMapOf<String, InetSocketAddress>()

    /** Android resolves one service at a time. */
    private val unresolved = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    override fun start() {
        if (listener != null) return
        devices.value = emptyList()
        val next = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                Log.w("ConduitCast", "Could not look for Cast devices: $error")
            }

            override fun onServiceFound(service: NsdServiceInfo) = onMain(this) {
                unresolved += service
                resolveNext()
            }

            override fun onServiceLost(service: NsdServiceInfo) = onMain(this) {
                devices.update { found -> found.filterNot { it.id == service.serviceName } }
            }
        }
        listener = next
        nsd.discoverServices(ServiceType, NsdManager.PROTOCOL_DNS_SD, next)
    }

    override fun stop() {
        val active = listener ?: return
        listener = null
        unresolved.clear()
        runCatching { nsd.stopServiceDiscovery(active) }
    }

    override suspend fun open(device: CastDevice): CastSocket =
        TlsCastSocket.connect(addresses[device.id] ?: throw IOException("Unknown Cast device"))

    private fun onMain(from: NsdManager.DiscoveryListener, block: () -> Unit) {
        main.post { if (listener === from) block() }
    }

    private fun resolveNext() {
        if (resolving) return
        val service = unresolved.removeFirstOrNull() ?: return
        resolving = true
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(service: NsdServiceInfo, error: Int) = done(null)
            override fun onServiceResolved(service: NsdServiceInfo) = done(service)
        })
    }

    private fun done(service: NsdServiceInfo?) {
        main.post {
            resolving = false
            val host = service?.host
            if (host != null && listener != null) {
                fun attribute(name: String) = service.attributes[name]?.decodeToString()
                val id = service.serviceName
                addresses[id] = InetSocketAddress(host, service.port)
                if (castDeviceShowsVideo(attribute("ca"))) {
                    val device = CastDevice(id, attribute("fn")?.ifBlank { null } ?: id, CastKind.GoogleCast)
                    devices.update { found -> (found.filterNot { it.id == id } + device).sortedBy { it.name.lowercase() } }
                }
            }
            resolveNext()
        }
    }
}

/** Cast devices use a certificate they made themselves, so there is none to check it against. */
@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
private object CastTrust : X509TrustManager {
    override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = Unit
    override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

internal class TlsCastSocket private constructor(private val socket: Socket) : CastSocket {
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val writing = Mutex()

    init {
        thread(name = "ConduitCast", isDaemon = true) {
            val buffer = ByteArray(8 * 1024)
            try {
                while (true) {
                    val count = socket.inputStream.read(buffer)
                    if (count < 0) break
                    incoming.trySend(buffer.copyOf(count))
                }
            } catch (_: IOException) {
                // Closed here or by the device.
            }
            close()
        }
    }

    override suspend fun send(bytes: ByteArray) = withContext(Dispatchers.IO) {
        writing.withLock {
            socket.outputStream.write(bytes)
            socket.outputStream.flush()
        }
    }

    override fun close() {
        incoming.close()
        // Closing a TLS connection writes to the network, which Android forbids on the main thread.
        thread(name = "ConduitCastClose", isDaemon = true) { runCatching { socket.close() } }
    }

    companion object {
        suspend fun connect(address: InetSocketAddress): CastSocket = withContext(Dispatchers.IO) {
            val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(CastTrust), null) }
            val plain = Socket()
            try {
                plain.connect(address, 5_000)
                plain.soTimeout = 5_000
                val secure = context.socketFactory.createSocket(plain, address.hostString, address.port, true) as javax.net.ssl.SSLSocket
                secure.startHandshake()
                secure.soTimeout = 0
                secure.tcpNoDelay = true
                TlsCastSocket(secure)
            } catch (failure: Exception) {
                plain.close()
                throw failure
            }
        }
    }
}

@Composable
internal actual fun CastBackgroundControls(title: String, subtitle: String?, artwork: String?, cast: CastController, playback: () -> PlaybackState) {
    val context = LocalContext.current
    val controls = remember(cast) {
        AndroidPlayerNowPlayingController.Controls(cast::play, cast::pause, cast::seekTo, cast::seekBy)
    }
    // Unplugging the phone's headphones must not pause the TV.
    val nowPlaying = remember(context, cast) { AndroidPlayerNowPlayingController(context, pausesWhenNoisy = false) { controls } }
    val currentPlayback by rememberUpdatedState(playback)
    DisposableEffect(nowPlaying) { onDispose { nowPlaying.release() } }
    LaunchedEffect(nowPlaying, title, subtitle, artwork) { nowPlaying.updateMetadata(title, subtitle, artwork) }
    LaunchedEffect(nowPlaying) {
        while (true) {
            val state = currentPlayback()
            nowPlaying.syncPlayback(
                AndroidNowPlayingSnapshot(
                    loading = state.loading || state.buffering,
                    playing = state.playing,
                    ended = state.ended,
                    positionMs = state.positionMs,
                    durationMs = state.durationMs,
                    playbackSpeed = state.rate.toFloat(),
                ),
            )
            delay(StatusIntervalMs)
        }
    }
    DisposableEffect(context) {
        // A sleeping phone would drop the connection and stop saving progress.
        val lock = context.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "conduit:cast")
        lock?.acquire(WakeLimitMs)
        onDispose { lock?.takeIf { it.isHeld }?.release() }
    }
}
