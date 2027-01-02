package media.conduit.mobile.cast

import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun JsonObject.string(name: String): String? = (get(name) as? JsonPrimitive)?.contentOrNull

/** A Cast device that answers as a real one does, and remembers what it was told. */
internal class FakeReceiver(private val refuses: Set<String> = emptySet()) {
    private inner class Connection : CastSocket {
        private val reader = CastFrameReader()
        override val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        override suspend fun send(bytes: ByteArray) = reader.add(bytes).forEach { answer(this, it) }
        override fun close() {
            incoming.close()
        }
    }

    private var connection: Connection? = null
    var reachable = true
    val received = mutableListOf<Pair<String, JsonObject>>()
    var app: String? = null
    private var mediaSession = 0
    var contentId: String? = null
    private var state = "IDLE"
    private var idleReason: String? = null
    var positionSeconds = 0.0
    private var live = false

    val types: List<String> get() = received.map { it.first }
    fun last(type: String): JsonObject = received.last { it.first == type }.second

    fun open(): CastSocket {
        check(reachable) { "unreachable" }
        return Connection().also { connection = it }
    }

    fun drop() {
        connection?.close()
    }

    /** Tells the sender about a change that it did not ask for. Real devices leave out the media then. */
    fun push(state: String, idleReason: String? = null) {
        this.state = state
        this.idleReason = idleReason
        connection?.let { mediaStatus(it, 0, withMedia = false) }
    }

    fun stopFromTv() {
        app = null
        connection?.let { receiverStatus(it, 0) }
    }

    private fun answer(to: Connection, message: CastMessage) {
        val body = Json.parseToJsonElement(message.payload).jsonObject
        val type = body.string("type").orEmpty()
        val id = body.string("requestId")?.toInt() ?: 0
        if (type == "PING") {
            reply(to, message.namespace, "receiver-0", """{"type":"PONG"}""")
            return
        }
        received += type to body
        when (type) {
            "LAUNCH" -> {
                app = "session-1"
                receiverStatus(to, id)
            }
            "STOP" -> {
                app = null
                receiverStatus(to, id)
            }
            "LOAD" -> {
                val media = body.getValue("media").jsonObject
                contentId = media.string("contentId")
                if (contentId in refuses) {
                    reply(to, message.namespace, Transport, """{"type":"LOAD_FAILED","requestId":$id}""")
                    return
                }
                mediaSession += 1
                positionSeconds = body.string("currentTime")?.toDouble() ?: 0.0
                live = media.string("streamType") == "LIVE"
                state = "BUFFERING"
                mediaStatus(to, id)
                push(if (body.string("autoplay") == "true") "PLAYING" else "PAUSED")
            }
            "GET_STATUS" -> if (message.namespace.endsWith("media")) mediaStatus(to, id) else receiverStatus(to, id)
            "PLAY", "PAUSE", "SEEK" -> {
                if (type == "PLAY") state = "PLAYING"
                if (type == "PAUSE") state = "PAUSED"
                body["currentTime"]?.let { positionSeconds = it.jsonPrimitive.content.toDouble() }
                mediaStatus(to, id)
            }
        }
    }

    private fun receiverStatus(to: Connection, id: Int) {
        val apps = app?.let { """{"appId":"CC1AD845","sessionId":"$it","transportId":"$Transport"}""" }.orEmpty()
        reply(to, "urn:x-cast:com.google.cast.receiver", "receiver-0", """{"type":"RECEIVER_STATUS","requestId":$id,"status":{"applications":[$apps]}}""")
    }

    private fun mediaStatus(to: Connection, id: Int, withMedia: Boolean = true) {
        val fields = listOfNotNull(
            """"mediaSessionId":$mediaSession,"playerState":"$state","currentTime":$positionSeconds,"playbackRate":1""",
            idleReason?.let { """"idleReason":"$it"""" },
            """"media":{"contentId":"$contentId","duration":${if (live) -1 else 600}}""".takeIf { withMedia },
        ).joinToString(",")
        reply(to, "urn:x-cast:com.google.cast.media", Transport, """{"type":"MEDIA_STATUS","requestId":$id,"status":[{$fields}]}""")
    }

    private fun reply(to: Connection, namespace: String, from: String, payload: String) {
        to.incoming.trySend(CastMessage(from, "sender-0", namespace, payload).encode())
    }

    private companion object {
        const val Transport = "transport-1"
    }
}
