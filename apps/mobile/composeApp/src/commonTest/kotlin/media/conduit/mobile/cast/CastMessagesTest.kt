package media.conduit.mobile.cast

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CastMessagesTest {
    private val message = CastMessage("sender-0", "receiver-0", "urn:x-cast:test", "Amélie")

    @Test
    fun encodesAsTheProtocolDefines() {
        // The length, then what protoc writes for the same message of cast_channel.proto.
        val expected = "00000016" + "08001201611a016222016328003207416dc3a96c6965"
        assertEquals(expected, CastMessage("a", "b", "c", "Amélie").encode().joinToString("") { it.toUByte().toString(16).padStart(2, '0') })
    }

    @Test
    fun readsMessagesHoweverTheyArrive() {
        val bytes = message.encode() + message.copy(payload = "x".repeat(5_000)).encode()
        val byByte = CastFrameReader().let { reader -> bytes.flatMap { reader.add(byteArrayOf(it)) } }
        assertEquals(CastFrameReader().add(bytes), byByte)
        assertEquals(message, byByte.first())
        assertEquals(5_000, byByte.last().payload.length)
    }

    @Test
    fun skipsBinaryMessagesAndUnknownFields() {
        // Field 7 holds a binary payload, and field 15 is not defined.
        assertTrue(CastFrameReader().add(byteArrayOf(0, 0, 0, 5, 0x3A, 1, 9, 0x78, 1)).isEmpty())
    }

    @Test
    fun rejectsMessagesThatCannotBeValid() {
        assertFailsWith<CastFormatException> { CastFrameReader().add(byteArrayOf(0x7F, 0, 0, 0)) }
        assertFailsWith<CastFormatException> { CastFrameReader().add(byteArrayOf(0, 0, 0, 2, 0x32, 9)) }
    }
}
