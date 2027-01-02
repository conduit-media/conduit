package media.conduit.mobile.cast

import kotlin.time.TimeMark
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.addJsonObject

/** Google's own receiver app, which any sender may use without registering one. */
private const val DefaultMediaReceiver = "CC1AD845"

private const val Sender = "sender-0"
private const val Receiver = "receiver-0"
private const val ConnectionNamespace = "urn:x-cast:com.google.cast.tp.connection"
private const val HeartbeatNamespace = "urn:x-cast:com.google.cast.tp.heartbeat"
private const val ReceiverNamespace = "urn:x-cast:com.google.cast.receiver"
private const val MediaNamespace = "urn:x-cast:com.google.cast.media"

private val ConnectTimeout = 15.seconds
private val LoadTimeout = 25.seconds
private val HeartbeatInterval = 5.seconds
private val SilenceLimit = 15.seconds

/** Waits between attempts to get a lost connection back, for example after the phone slept. */
private val ReconnectDelays = listOf(0, 1, 2, 4, 8, 15)

/**
 * Plays a source on a Cast device. The device fetches the video itself, and goes on without this phone, so a lost
 * connection is picked up again where the video is by then. Use it from one thread.
 */
internal class GoogleCastPlayer(
    private val name: String,
    private val scope: CoroutineScope,
    private val time: TimeSource = TimeSource.Monotonic,
    private val open: suspend () -> CastSocket,
) : RemotePlayer {
    private data class App(val sessionId: String, val transportId: String)

    private var socket: CastSocket? = null
    private var connectionJobs = emptyList<Job>()
    private var reconnectJob: Job? = null
    private var lastHeard: TimeMark = time.markNow()
    private var requestSequence = 0
    private val replies = mutableMapOf<Int, CompletableDeferred<JsonObject>>()
    private val app = MutableStateFlow<App?>(null)
    private var joined: App? = null
    private var closed = false

    private var mediaSessionId: Int? = null
    private var replacedMediaSessionId: Int? = null
    private var loadRequestId = 0
    private var loadedUrl: String? = null
    private val phase = MutableStateFlow(RemotePhase.Loading)
    private var known = RemoteStatus()
    private var knownAt: TimeMark = time.markNow()

    override val status: RemoteStatus
        get() = known.copy(
            phase = if (reconnectJob?.isActive == true && phase.value == RemotePhase.Playing) RemotePhase.Buffering else phase.value,
            positionMs = position(),
        )

    /** The receiver only reports changes, so a playing video is counted on from the last one. */
    private fun position(): Long {
        val elapsed = if (phase.value == RemotePhase.Playing) (knownAt.elapsedNow().inWholeMilliseconds * known.rate).toLong() else 0
        val position = known.positionMs + elapsed
        return if (known.durationMs > 0) position.coerceAtMost(known.durationMs) else position
    }

    override suspend fun connect() {
        val connected = withTimeoutOrNull(ConnectTimeout) {
            runCatchingNetwork {
                attach()
                val reply = request(ReceiverNamespace, Receiver, "LAUNCH") { put("appId", DefaultMediaReceiver) }
                if (reply.text("type") != "RECEIVER_STATUS") throw CastException("$name couldn't start its video player.")
                join(app.first { it != null }!!)
            }
        }
        if (connected != true) throw CastException("Couldn't connect to $name. Check that it is on and on the same Wi-Fi.")
    }

    override suspend fun load(media: CastMedia) {
        phase.value = RemotePhase.Loading
        known = RemoteStatus(positionMs = if (media.live) 0 else media.positionMs)
        knownAt = time.markNow()
        loadedUrl = media.url
        replacedMediaSessionId = mediaSessionId
        mediaSessionId = null
        loadRequestId = ++requestSequence
        val target = joined ?: throw CastException("$name disconnected.")
        send(MediaNamespace, target.transportId, buildJsonObject {
            put("type", "LOAD")
            put("requestId", loadRequestId)
            put("sessionId", target.sessionId)
            put("autoplay", media.playing)
            // Without a position, a receiver joins a live stream at its newest part.
            if (!media.live) put("currentTime", media.positionMs / 1000.0)
            putJsonObject("media") {
                put("contentId", media.url)
                put("contentType", media.contentType)
                put("streamType", if (media.live) "LIVE" else "BUFFERED")
                putJsonObject("metadata") {
                    put("metadataType", 0)
                    put("title", media.title)
                    media.subtitle?.let { put("subtitle", it) }
                    media.artwork?.let { artwork -> putJsonArray("images") { addJsonObject { put("url", artwork) } } }
                }
            }
        })
        val result = withTimeoutOrNull(LoadTimeout) { phase.first { it != RemotePhase.Loading && it != RemotePhase.Buffering } }
        when (result) {
            RemotePhase.Playing, RemotePhase.Paused, RemotePhase.Ended -> Unit
            RemotePhase.Gone -> throw CastException("$name disconnected.")
            null -> throw CastException("$name took too long to open this source. Choose another source to cast.")
            else -> throw CastException("$name can't play this source. Choose another source to cast.")
        }
    }

    override fun play() = control("PLAY")

    override fun pause() = control("PAUSE")

    override fun seekTo(positionMs: Long) {
        // Shown at once, and corrected by the receiver's answer.
        known = known.copy(positionMs = positionMs.coerceAtLeast(0))
        knownAt = time.markNow()
        control("SEEK") { put("currentTime", positionMs.coerceAtLeast(0) / 1000.0) }
    }

    override fun setRate(rate: Float) = control("SET_PLAYBACK_RATE") { put("playbackRate", rate) }

    override suspend fun close() {
        if (closed) return
        reconnectJob?.cancel()
        val target = joined
        // Set first, so that the receiver stopping is not taken for someone else stopping it.
        closed = true
        if (target != null && phase.value != RemotePhase.Gone) {
            withTimeoutOrNull(2.seconds) { runCatchingNetwork { request(ReceiverNamespace, Receiver, "STOP") { put("sessionId", target.sessionId) } } }
        }
        detach()
    }

    private fun control(type: String, fields: JsonObjectBuilder.() -> Unit = {}) {
        val target = joined ?: return
        val media = mediaSessionId ?: return
        scope.launch {
            send(MediaNamespace, target.transportId, buildJsonObject {
                put("type", type)
                put("requestId", ++requestSequence)
                put("mediaSessionId", media)
                fields()
            })
        }
    }

    private suspend fun attach() {
        val next = open()
        socket = next
        lastHeard = time.markNow()
        val reader = CastFrameReader()
        connectionJobs = listOf(
            scope.launch {
                runCatchingNetwork { for (bytes in next.incoming) reader.add(bytes).forEach(::receive) }
                connectionLost(next)
            },
            scope.launch {
                while (true) {
                    delay(HeartbeatInterval)
                    if (lastHeard.elapsedNow() > SilenceLimit) break
                    send(HeartbeatNamespace, Receiver, message("PING"))
                    if (mediaSessionId != null) joined?.let { send(MediaNamespace, it.transportId, statusRequest()) }
                }
                connectionLost(next)
            },
        )
        send(ConnectionNamespace, Receiver, message("CONNECT"))
    }

    private suspend fun join(target: App) {
        joined = target
        send(ConnectionNamespace, target.transportId, message("CONNECT"))
    }

    private fun detach() {
        val jobs = connectionJobs
        connectionJobs = emptyList()
        socket?.close()
        socket = null
        replies.values.forEach { it.cancel() }
        replies.clear()
        jobs.forEach { it.cancel() }
    }

    private fun connectionLost(lost: CastSocket) {
        if (socket !== lost) return
        detach()
        if (closed || joined == null || reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            val restored = ReconnectDelays.any { wait ->
                delay(wait.seconds)
                withTimeoutOrNull(ConnectTimeout) { runCatchingNetwork { rejoin() } } == true
            }
            if (!restored) gone()
        }
    }

    private suspend fun rejoin() {
        detach()
        attach()
        request(ReceiverNamespace, Receiver, "GET_STATUS")
        // Another app, or none, means that someone stopped the video on the receiver.
        val target = joined ?: return
        if (phase.value == RemotePhase.Gone) return
        join(target)
        if (mediaSessionId != null) send(MediaNamespace, target.transportId, statusRequest())
    }

    private fun gone() {
        // The receiver forgets a video that ended while the phone was away.
        val finished = known.durationMs > 0 && known.durationMs - position() < 10_000
        settle(if (finished || phase.value == RemotePhase.Ended) RemotePhase.Ended else RemotePhase.Gone)
    }

    /** Keeps the position when the video stops being played. */
    private fun settle(next: RemotePhase) {
        known = known.copy(positionMs = position())
        knownAt = time.markNow()
        phase.value = next
    }

    private fun receive(message: CastMessage) {
        lastHeard = time.markNow()
        val body = runCatching { Json.parseToJsonElement(message.payload) as? JsonObject }.getOrNull() ?: return
        val type = body.text("type")
        when (message.namespace) {
            HeartbeatNamespace -> if (type == "PING") scope.launch { send(HeartbeatNamespace, message.source, message("PONG")) }
            ConnectionNamespace -> if (type == "CLOSE" && message.source == joined?.transportId && !closed) gone()
            ReceiverNamespace -> if (type == "RECEIVER_STATUS") receiverStatus(body)
            MediaNamespace -> when (type) {
                "MEDIA_STATUS" -> mediaStatus(body)
                "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST" ->
                    if (body.int("requestId") == loadRequestId && phase.value != RemotePhase.Gone) settle(RemotePhase.Failed)
            }
        }
        body.int("requestId")?.let(replies::remove)?.complete(body)
    }

    private fun receiverStatus(body: JsonObject) {
        val running = ((body["status"] as? JsonObject)?.get("applications") as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { it.text("appId") == DefaultMediaReceiver }
            ?.let { App(it.text("sessionId") ?: return@let null, it.text("transportId") ?: return@let null) }
        app.value = running
        if (!closed && joined != null && running?.sessionId != joined?.sessionId) gone()
    }

    private fun mediaStatus(body: JsonObject) {
        if (phase.value == RemotePhase.Gone || loadedUrl == null) return
        val status = (body["status"] as? JsonArray)?.firstOrNull() as? JsonObject
        if (status == null) {
            if (mediaSessionId != null && phase.value != RemotePhase.Failed) gone()
            return
        }
        val id = status.int("mediaSessionId") ?: return
        val media = status["media"] as? JsonObject
        if (id != mediaSessionId) {
            // The video that this one replaces can still report.
            val answersLoad = body.int("requestId") == loadRequestId
            if (!answersLoad && (id == replacedMediaSessionId || media?.text("contentId") != loadedUrl)) return
            mediaSessionId = id
        }
        val next = when (status.text("playerState")) {
            "PLAYING" -> RemotePhase.Playing
            "PAUSED" -> RemotePhase.Paused
            "BUFFERING", "LOADING" -> if (phase.value == RemotePhase.Loading) RemotePhase.Loading else RemotePhase.Buffering
            "IDLE" -> when (status.text("idleReason")) {
                "FINISHED" -> RemotePhase.Ended
                "ERROR" -> RemotePhase.Failed
                // Stopped with the TV's remote or by another phone.
                "CANCELLED", "INTERRUPTED" -> RemotePhase.Gone
                else -> phase.value
            }
            else -> phase.value
        }
        val video = status["videoInfo"] as? JsonObject
        val position = status.number("currentTime")?.let { (it * 1000).toLong() }
        known = RemoteStatus(
            // An idle receiver reports 0.
            positionMs = position?.takeIf { next != RemotePhase.Gone && next != RemotePhase.Failed && (next != RemotePhase.Ended || it > 0) }
                ?: if (next == RemotePhase.Ended && known.durationMs > 0) known.durationMs else position(),
            durationMs = media?.takeIf { it.text("streamType") != "LIVE" }?.number("duration")?.takeIf { it > 0 }?.let { (it * 1000).toLong() } ?: known.durationMs,
            rate = status.number("playbackRate")?.takeIf { it > 0 } ?: known.rate,
            width = video?.int("width") ?: known.width,
            height = video?.int("height") ?: known.height,
        )
        knownAt = time.markNow()
        phase.value = next
    }

    private suspend fun request(
        namespace: String,
        destination: String,
        type: String,
        fields: JsonObjectBuilder.() -> Unit = {},
    ): JsonObject {
        val id = ++requestSequence
        val reply = CompletableDeferred<JsonObject>()
        replies[id] = reply
        send(namespace, destination, buildJsonObject {
            put("type", type)
            put("requestId", id)
            fields()
        })
        return try {
            reply.await()
        } finally {
            replies.remove(id)
        }
    }

    private fun statusRequest() = buildJsonObject {
        put("type", "GET_STATUS")
        put("requestId", ++requestSequence)
    }

    private fun message(type: String) = buildJsonObject { put("type", type) }

    /** A failed write also ends the connection's [CastSocket.incoming], which is where losing it is handled. */
    private suspend fun send(namespace: String, destination: String, payload: JsonObject) {
        val target = socket ?: return
        runCatchingNetwork { target.send(CastMessage(Sender, destination, namespace, payload.toString()).encode()) }
    }

    /** False when it failed, without hiding that the coroutine was cancelled or what the viewer should be told. */
    private suspend fun runCatchingNetwork(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (problem: CastException) {
        throw problem
    } catch (cancelled: CancellationException) {
        // A reply is cancelled when its connection is lost, which must not cancel the caller.
        kotlinx.coroutines.currentCoroutineContext()[Job]?.let { if (!it.isActive) throw cancelled }
        false
    } catch (_: Exception) {
        false
    }
}

private fun JsonObject.primitive(name: String) = get(name) as? JsonPrimitive
private fun JsonObject.text(name: String): String? = primitive(name)?.contentOrNull
private fun JsonObject.int(name: String): Int? = primitive(name)?.intOrNull
private fun JsonObject.number(name: String): Double? = primitive(name)?.doubleOrNull
