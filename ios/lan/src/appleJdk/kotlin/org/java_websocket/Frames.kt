@file:Suppress("PackageDirectoryMismatch")

package org.java_websocket

import java.io.ByteArrayOutputStream

internal class ProtocolException(val code: Int, message: String) : Exception(message)

/** 把收到的字节拼成一个个完整的帧，分段的消息合成一条。不合规矩的一律抛 [ProtocolException] */
internal class FrameReader(private val maxBytes: Int) {
    private var input = ByteArray(1024)
    private var size = 0
    private var parts: ByteArrayOutputStream? = null

    fun feed(bytes: ByteArray, offset: Int, length: Int, onFrame: (opcode: Int, payload: ByteArray) -> Unit) {
        if (size + length > input.size) input = input.copyOf(maxOf(input.size * 2, size + length))
        bytes.copyInto(input, size, offset, offset + length)
        size += length
        var position = 0
        while (true) {
            val used = next(position, onFrame)
            if (used == 0) break
            position += used
        }
        if (position > 0) {
            input.copyInto(input, 0, position, size)
            size -= position
        }
    }

    /** 返回用掉的字节数，不够一帧时返回 0 */
    private fun next(start: Int, onFrame: (Int, ByteArray) -> Unit): Int {
        if (size - start < 2) return 0
        val first = input[start].toInt() and 0xff
        val second = input[start + 1].toInt() and 0xff
        val isFinal = first and 0x80 != 0
        val opcode = first and 0x0f
        val isControl = opcode >= CLOSE
        if (first and 0x70 != 0 || opcode !in KNOWN) throw ProtocolException(PROTOCOL_ERROR, "unknown frame")
        if (second and 0x80 == 0) throw ProtocolException(PROTOCOL_ERROR, "frame is not masked")
        val lengthBytes = when (second and 0x7f) { 126 -> 2; 127 -> 8; else -> 0 }
        if (isControl && (!isFinal || lengthBytes > 0)) throw ProtocolException(PROTOCOL_ERROR, "invalid control frame")
        val header = 2 + lengthBytes + 4
        if (size - start < header) return 0
        var length = (second and 0x7f).toLong()
        if (lengthBytes > 0) {
            length = 0
            for (index in 0 until lengthBytes) length = (length shl 8) or (input[start + 2 + index].toLong() and 0xff)
        }
        if (length < 0 || length + (parts?.size() ?: 0) > maxBytes) throw ProtocolException(TOO_BIG, "message is too big")
        if (size - start < header + length) return 0
        val payload = ByteArray(length.toInt()) { (input[start + header + it].toInt() xor input[start + header - 4 + (it and 3)].toInt()).toByte() }
        accept(opcode, isFinal, isControl, payload, onFrame)
        return header + payload.size
    }

    private fun accept(opcode: Int, isFinal: Boolean, isControl: Boolean, payload: ByteArray, onFrame: (Int, ByteArray) -> Unit) {
        if (isControl) return onFrame(opcode, payload)
        val started = parts
        if ((opcode == CONTINUATION) != (started != null)) throw ProtocolException(PROTOCOL_ERROR, "unexpected continuation")
        when {
            started != null -> {
                started.write(payload)
                if (isFinal) { parts = null; onFrame(messageKind, started.toByteArray()) }
            }
            isFinal -> onFrame(opcode, payload)
            else -> { messageKind = opcode; parts = ByteArrayOutputStream().also { it.write(payload) } }
        }
    }

    private var messageKind = TEXT

    companion object {
        const val CONTINUATION = 0
        const val TEXT = 1
        const val CLOSE = 8
        const val PING = 9
        const val PONG = 10
        private val KNOWN = setOf(CONTINUATION, TEXT, 2, CLOSE, PING, PONG)

        const val GOING_AWAY = 1001
        const val PROTOCOL_ERROR = 1002
        const val NO_CODE = 1005
        const val ABNORMAL = 1006
        const val BAD_TEXT = 1007
        const val TOO_BIG = 1009

        /** 服务器发出的帧不加掩码 */
        fun encode(opcode: Int, payload: ByteArray): ByteArray {
            val lengthBytes = when { payload.size < 126 -> 0; payload.size < 1 shl 16 -> 2; else -> 8 }
            val frame = ByteArray(2 + lengthBytes + payload.size)
            frame[0] = (0x80 or opcode).toByte()
            frame[1] = when (lengthBytes) { 0 -> payload.size; 2 -> 126; else -> 127 }.toByte()
            for (index in 0 until lengthBytes) frame[2 + index] = (payload.size.toLong() ushr (8 * (lengthBytes - 1 - index))).toByte()
            payload.copyInto(frame, 2 + lengthBytes)
            return frame
        }
    }
}
