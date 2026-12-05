package moe.ouom.neriplayer.platform.netease.api.crypto

import java.math.BigInteger
import java.security.SecureRandom

/** 一次加密用到的随机输入；测试固定它来比对独立实现生成的样本 */
internal class NeteaseClientLogEntropy(
    val key: ByteArray,
    val uuid: ByteArray,
    val baseSequence: Int
) {
    init {
        require(key.size == 32 && uuid.size == 16) { "invalid NCBL entropy" }
        require(baseSequence in 0..0xffff) { "NCBL sequence must fit in 16 bits" }
    }

    companion object {
        fun random(random: SecureRandom = SecureRandom()): NeteaseClientLogEntropy {
            val key = ByteArray(32).also(random::nextBytes)
            val uuid = ByteArray(16).also(random::nextBytes)
            // 与官方一致按 UUID v4 设置版本和变体位
            uuid[6] = ((uuid[6].toInt() and 0x0f) or 0x40).toByte()
            uuid[8] = ((uuid[8].toInt() and 0x3f) or 0x80).toByte()
            return NeteaseClientLogEntropy(key, uuid, random.nextInt(0x10000))
        }
    }
}

/**
 * 网易云客户端日志上传用的 NCBL v3 信封。
 *
 * 布局参照 NeteaseCloudMusicApiEnhanced/api-enhanced 的 util/ncbl.js：
 * 70 字节固定头，之后是用包裹密钥加密的元数据块，再之后是按 32 KiB 分帧的 ChaCha20 密文。
 * 日志体必须是有效的 Zstandard 帧：Coda 实测 gzip 体会被服务端回执接收但不入账。
 */
internal object NeteaseClientLogCipher {
    private val MAGIC = byteArrayOf('N'.code.toByte(), 'C'.code.toByte(), 'B'.code.toByte(), 'L'.code.toByte())
    private const val VERSION = 3
    private const val FIXED_HEADER_SIZE = 70
    private const val META_BLOCK_TYPE = 0x4343
    private const val FRAME_SIZE = 0x8000
    private const val MAX_BODY_SIZE = 512 * 1024

    // 服务端用这把 256 位 RSA 公钥的私钥还原 ChaCha20 密钥
    private val RSA_MODULUS = BigInteger("fd90bd466ff9bc8a3fec2fbcf263b90d5c564879fa5d7aab89b31c1d5cb4139d", 16)
    private val RSA_EXPONENT = BigInteger.valueOf(65537L)

    fun encode(
        meta: ByteArray,
        body: ByteArray,
        entropy: NeteaseClientLogEntropy = NeteaseClientLogEntropy.random()
    ): ByteArray {
        require(body.size <= MAX_BODY_SIZE) { "NCBL body too large" }
        val key = entropy.key.copyOf()
        // 密钥按大端整数必须小于模数，官方客户端以首字节不超过 0xa2 保证
        if ((key[0].toInt() and 0xff) >= 0xa3) key[0] = 0xa2.toByte()
        val wrappedKey = wrapKey(key)
        val nonce = entropy.uuid.copyOfRange(0, 12)
        val counter = readIntLe(entropy.uuid, 12) ushr 2

        val metaCipher = chacha20(wrappedKey, counter, nonce, meta)
        val headerSize = FIXED_HEADER_SIZE + 4 + metaCipher.size
        require(headerSize <= 0xffff) { "NCBL meta too large" }

        val frames = chunks(zstdRawFrame(body), FRAME_SIZE)
        val trailingSize = frames.sumOf { 6 + it.size }
        val lastSequence = entropy.baseSequence + frames.size - 1

        val out = LittleEndianWriter(headerSize + trailingSize)
        out.bytes(MAGIC)
        out.int(VERSION)
        out.short(headerSize)
        out.bytes(entropy.uuid)
        out.bytes(wrappedKey)
        out.int(entropy.baseSequence)
        out.int(lastSequence)
        out.int(trailingSize)
        out.short(META_BLOCK_TYPE)
        out.short(metaCipher.size)
        out.bytes(metaCipher)
        frames.forEachIndexed { index, frame ->
            out.short(frame.size)
            out.int(entropy.baseSequence + index)
            // 每帧都从同一计数器起算，与官方实现一致
            out.bytes(chacha20(key, counter, nonce, frame))
        }
        return out.result()
    }

    internal fun wrapKey(key: ByteArray): ByteArray {
        val wrapped = BigInteger(1, key).modPow(RSA_EXPONENT, RSA_MODULUS).toByteArray()
        val magnitude = if (wrapped.size > 32) wrapped.copyOfRange(wrapped.size - 32, wrapped.size) else wrapped
        return ByteArray(32 - magnitude.size) + magnitude
    }

    /** RFC 8439 ChaCha20，32 位块计数器加 96 位 nonce */
    internal fun chacha20(key: ByteArray, counter: Int, nonce: ByteArray, input: ByteArray): ByteArray {
        require(key.size == 32 && nonce.size == 12) { "invalid ChaCha20 key or nonce" }
        val initial = IntArray(16)
        initial[0] = 0x61707865
        initial[1] = 0x3320646e
        initial[2] = 0x79622d32
        initial[3] = 0x6b206574
        for (i in 0 until 8) initial[4 + i] = readIntLe(key, i * 4)
        for (i in 0 until 3) initial[13 + i] = readIntLe(nonce, i * 4)

        val output = ByteArray(input.size)
        val keyStream = ByteArray(64)
        var offset = 0
        while (offset < input.size) {
            initial[12] = counter + offset / 64
            val state = initial.copyOf()
            repeat(10) {
                quarterRound(state, 0, 4, 8, 12)
                quarterRound(state, 1, 5, 9, 13)
                quarterRound(state, 2, 6, 10, 14)
                quarterRound(state, 3, 7, 11, 15)
                quarterRound(state, 0, 5, 10, 15)
                quarterRound(state, 1, 6, 11, 12)
                quarterRound(state, 2, 7, 8, 13)
                quarterRound(state, 3, 4, 9, 14)
            }
            for (i in 0 until 16) writeIntLe(keyStream, i * 4, state[i] + initial[i])
            val length = minOf(64, input.size - offset)
            for (i in 0 until length) {
                output[offset + i] = (input[offset + i].toInt() xor keyStream[i].toInt()).toByte()
            }
            offset += 64
        }
        return output
    }

    /**
     * 只用 Raw 块的 Zstandard 帧（RFC 8878）。日志只有几百字节，压缩收益可以忽略，
     * 这样不必为一个 native 压缩库增加各 ABI 的 so。
     */
    internal fun zstdRawFrame(input: ByteArray): ByteArray {
        val blocks = chunks(input, 128 * 1024)
        val out = LittleEndianWriter(4 + 1 + 4 + blocks.sumOf { 3 + it.size })
        out.int(0xFD2FB528.toInt())
        // Single_Segment 置位且内容大小占 4 字节：不需要窗口描述符
        out.byte(0xA0)
        out.int(input.size)
        blocks.forEachIndexed { index, block ->
            val last = if (index == blocks.lastIndex) 1 else 0
            val header = last or (block.size shl 3)
            out.byte(header)
            out.byte(header ushr 8)
            out.byte(header ushr 16)
            out.bytes(block)
        }
        return out.result()
    }

    /** 空输入也返回一个空块：Zstd 帧至少要有一个块，NCBL 也至少要有一帧 */
    private fun chunks(bytes: ByteArray, size: Int): List<ByteArray> {
        if (bytes.isEmpty()) return listOf(ByteArray(0))
        val result = ArrayList<ByteArray>((bytes.size + size - 1) / size)
        var start = 0
        while (start < bytes.size) {
            result.add(bytes.copyOfRange(start, minOf(start + size, bytes.size)))
            start += size
        }
        return result
    }

    private fun quarterRound(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
        s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 16)
        s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 12)
        s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 8)
        s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 7)
    }

    private fun readIntLe(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)

    private fun writeIntLe(bytes: ByteArray, offset: Int, value: Int) {
        for (i in 0 until 4) bytes[offset + i] = (value ushr (8 * i)).toByte()
    }

    private class LittleEndianWriter(size: Int) {
        private val buffer = ByteArray(size)
        private var position = 0

        fun byte(value: Int) {
            buffer[position++] = value.toByte()
        }

        fun short(value: Int) {
            byte(value)
            byte(value ushr 8)
        }

        fun int(value: Int) {
            writeIntLe(buffer, position, value)
            position += 4
        }

        fun bytes(value: ByteArray) {
            System.arraycopy(value, 0, buffer, position, value.size)
            position += value.size
        }

        fun result(): ByteArray {
            check(position == buffer.size) { "NCBL size mismatch" }
            return buffer
        }
    }
}
