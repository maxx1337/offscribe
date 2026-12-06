package de.offscribe.core.plaud

import de.offscribe.core.bytes.u16le
import de.offscribe.core.bytes.u32le
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class AssemblersTest {
    private fun listPage(requestId: Long, total: Int, offset: Int, vararg ids: Long): ByteArray {
        var packet = byteArrayOf(1, 26, 0) + u32le(requestId) + u16le(total) + u16le(offset)
        for (id in ids) packet += u32le(id) + u32le(1000 + id) + byteArrayOf(3, 7)
        return packet
    }

    @Test
    fun sessionListAcrossPagesInAnyOrder() {
        val assembler = SessionListAssembler(5, 20)
        assertNull(assembler.add(listPage(5, 3, 2, 300)))
        val result = assembler.add(listPage(5, 3, 0, 100, 200))!!
        assertEquals(listOf(100L, 200L, 300L), result.map { it.sessionId })
        assertEquals(DeviceRecording(100, 1100, scene = 7, attribute = 3), result[0])
    }

    @Test
    fun sessionListRejectsInconsistencies() {
        assertFailsWith<PlaudProtocolException> { SessionListAssembler(5, 20).add(listPage(6, 1, 0, 1)) }
        val changing = SessionListAssembler(5, 20)
        changing.add(listPage(5, 3, 0, 1))
        assertFailsWith<PlaudProtocolException> { changing.add(listPage(5, 4, 1, 2)) }
        assertFailsWith<PlaudProtocolException> { SessionListAssembler(5, 20).add(listPage(5, 2, 0, 9, 9)) }
    }

    @Test
    fun keyExchangeJoinsChunksByIndex() {
        val secret = ByteArray(256) { it.toByte() }
        val chunks = (0 until 3).map { i ->
            u16le(0xFE12) + byteArrayOf(3, i.toByte()) + secret.copyOfRange(i * 100, minOf(256, (i + 1) * 100))
        }
        val assembler = KeyExchangeAssembler()
        assertNull(assembler.add(chunks[2]))
        assertNull(assembler.add(chunks[0]))
        assertEquals(secret.toList(), assembler.add(chunks[1])!!.toList())
    }

    @Test
    fun keyExchangeRejectsWrongSize() {
        val assembler = KeyExchangeAssembler()
        assertFailsWith<PlaudProtocolException> { assembler.add(u16le(0xFE12) + byteArrayOf(1, 0) + ByteArray(100)) }
    }
}
