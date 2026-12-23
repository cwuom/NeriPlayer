package org.java_websocket

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FrameTest {
    private val received = mutableListOf<Pair<Int, ByteArray>>()

    /** 客户端发的帧要加掩码 */
    private fun frame(opcode: Int, payload: ByteArray, isFinal: Boolean = true): ByteArray {
        val plain = FrameReader.encode(opcode, payload)
        val header = plain.size - payload.size
        val key = byteArrayOf(0x12, 0x7f, 0x33, 0x55)
        plain[0] = (opcode or if (isFinal) 0x80 else 0).toByte()
        plain[1] = (plain[1].toInt() or 0x80).toByte()
        return plain.copyOf(header) + key + ByteArray(payload.size) { (payload[it].toInt() xor key[it and 3].toInt()).toByte() }
    }

    private fun FrameReader.take(bytes: ByteArray) = feed(bytes, 0, bytes.size) { opcode, payload -> received += opcode to payload }

    @Test
    fun framesCutAnywhereAreReadWhole() {
        val sizes = listOf(0, 1, 125, 126, 65_535, 65_536, 200_000)
        val stream = sizes.fold(ByteArray(0)) { all, size -> all + frame(FrameReader.TEXT, ByteArray(size) { (it * 7).toByte() }) }
        for (step in listOf(1_000_000, 1_447, 13)) {
            received.clear()
            val reader = FrameReader(300_000)
            for (start in stream.indices step step) reader.take(stream.copyOfRange(start, minOf(start + step, stream.size)))
            assertEquals(sizes, received.map { it.second.size })
            for ((_, payload) in received) assertContentEquals(ByteArray(payload.size) { (it * 7).toByte() }, payload)
        }
    }

    @Test
    fun pingsMayComeBetweenTheParts() {
        val reader = FrameReader(1_000)
        reader.take(frame(FrameReader.TEXT, "一起".encodeToByteArray(), isFinal = false))
        reader.take(frame(FrameReader.PING, byteArrayOf(1)))
        reader.take(frame(FrameReader.CONTINUATION, "听".encodeToByteArray()))
        assertEquals(listOf(FrameReader.PING, FrameReader.TEXT), received.map { it.first })
        assertEquals("一起听", received.last().second.decodeToString())
    }

    @Test
    fun brokenFramesAreRefused() {
        fun codeFor(vararg frames: ByteArray): Int = FrameReader(100).let { reader -> assertFailsWith<ProtocolException> { frames.forEach { reader.take(it) } }.code }
        assertEquals(FrameReader.PROTOCOL_ERROR, codeFor(FrameReader.encode(FrameReader.TEXT, byteArrayOf(1))), "没有掩码")
        assertEquals(FrameReader.PROTOCOL_ERROR, codeFor(frame(3, byteArrayOf())))
        assertEquals(FrameReader.PROTOCOL_ERROR, codeFor(frame(FrameReader.CONTINUATION, byteArrayOf(1))))
        assertEquals(FrameReader.PROTOCOL_ERROR, codeFor(frame(FrameReader.TEXT, byteArrayOf(1), isFinal = false), frame(FrameReader.TEXT, byteArrayOf(1))))
        assertEquals(FrameReader.PROTOCOL_ERROR, codeFor(frame(FrameReader.PING, byteArrayOf(1), isFinal = false)))
        assertEquals(FrameReader.TOO_BIG, codeFor(frame(FrameReader.TEXT, ByteArray(101))))
        assertEquals(FrameReader.TOO_BIG, codeFor(frame(FrameReader.TEXT, ByteArray(60), isFinal = false), frame(FrameReader.CONTINUATION, ByteArray(60))))
        // 声称极大的长度也不能先去要内存
        assertEquals(FrameReader.TOO_BIG, codeFor(byteArrayOf(0x81.toByte(), 0xff.toByte(), 0x7f, -1, -1, -1, -1, -1, -1, -1, 0, 0, 0, 0)))
    }
}
