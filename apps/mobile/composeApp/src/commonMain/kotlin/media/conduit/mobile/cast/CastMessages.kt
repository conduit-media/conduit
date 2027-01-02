package media.conduit.mobile.cast

/**
 * One message of the Cast V2 protocol, which Cast devices speak over TLS on the local network.
 * Google publishes it as `cast_channel.proto` in Chromium's Open Screen library. Every payload
 * Conduit needs is JSON text, so this covers only those fields.
 */
internal data class CastMessage(
    val source: String,
    val destination: String,
    val namespace: String,
    val payload: String,
)

internal class CastFormatException(message: String) : Exception(message)

/** The protocol's own limit, which also keeps a broken device from filling memory. */
private const val MaxMessageBytes = 64 * 1024

/** A message is a length of four bytes, then a protocol buffer. */
internal fun CastMessage.encode(): ByteArray {
    val body = ByteWriter().apply {
        number(field = 1, value = 0) // CASTV2_1_0
        text(field = 2, value = source)
        text(field = 3, value = destination)
        text(field = 4, value = namespace)
        number(field = 5, value = 0) // text payload
        text(field = 6, value = payload)
    }.bytes()
    val size = body.size
    return byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()) + body
}

/** Puts messages back together from however the network split them. */
internal class CastFrameReader {
    private var buffer = ByteArray(0)

    fun add(bytes: ByteArray): List<CastMessage> {
        buffer += bytes
        val messages = mutableListOf<CastMessage>()
        var start = 0
        while (buffer.size - start >= 4) {
            val size = (0 until 4).fold(0) { total, index -> (total shl 8) or (buffer[start + index].toInt() and 0xFF) }
            if (size !in 0..MaxMessageBytes) throw CastFormatException("Cast message of $size bytes")
            if (buffer.size - start - 4 < size) break
            decode(buffer.copyOfRange(start + 4, start + 4 + size))?.let(messages::add)
            start += 4 + size
        }
        buffer = buffer.copyOfRange(start, buffer.size)
        return messages
    }
}

/** Null for a binary payload, which only device authentication uses. */
private fun decode(body: ByteArray): CastMessage? {
    var source = ""
    var destination = ""
    var namespace = ""
    var payload: String? = null
    var offset = 0
    fun varint(): Long {
        var value = 0L
        var shift = 0
        while (true) {
            if (offset >= body.size || shift > 63) throw CastFormatException("Cut off Cast message")
            val next = body[offset++].toInt()
            value = value or ((next and 0x7F).toLong() shl shift)
            if (next and 0x80 == 0) return value
            shift += 7
        }
    }
    fun skip(count: Long) {
        if (count < 0 || count > body.size - offset) throw CastFormatException("Cut off Cast message")
        offset += count.toInt()
    }
    while (offset < body.size) {
        val tag = varint()
        when ((tag and 7).toInt()) {
            0 -> varint()
            1 -> skip(8)
            5 -> skip(4)
            2 -> {
                val size = varint()
                val from = offset
                skip(size)
                val field = (tag ushr 3).toInt()
                if (field in setOf(2, 3, 4, 6)) {
                    val text = body.decodeToString(from, offset)
                    when (field) {
                        2 -> source = text
                        3 -> destination = text
                        4 -> namespace = text
                        else -> payload = text
                    }
                }
            }
            else -> throw CastFormatException("Unknown field in a Cast message")
        }
    }
    return payload?.let { CastMessage(source, destination, namespace, it) }
}

private class ByteWriter {
    private val out = mutableListOf<Byte>()

    fun number(field: Int, value: Int) {
        varint(field shl 3)
        varint(value)
    }

    fun text(field: Int, value: String) {
        val bytes = value.encodeToByteArray()
        varint((field shl 3) or 2)
        varint(bytes.size)
        out.addAll(bytes.asList())
    }

    fun bytes(): ByteArray = out.toByteArray()

    private fun varint(value: Int) {
        var rest = value
        while (rest and 0x7F.inv() != 0) {
            out += ((rest and 0x7F) or 0x80).toByte()
            rest = rest ushr 7
        }
        out += rest.toByte()
    }
}
