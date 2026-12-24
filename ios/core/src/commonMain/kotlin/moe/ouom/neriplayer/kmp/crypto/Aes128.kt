package moe.ouom.neriplayer.kmp.crypto

/**
 * AES-128 加密，PKCS7 填充。
 *
 * 只在请求参数上使用，单次几 KB，用纯 Kotlin 实现可以让各平台跑同一份代码和同一组测试
 */
internal object Aes128 {
    private val sbox = IntArray(256)
    val inverseSbox = IntArray(256)

    init {
        var p = 1
        var q = 1
        do {
            p = p xor ((p shl 1) and 0xff) xor (if (p and 0x80 != 0) 0x1b else 0)
            q = q xor (q shl 1)
            q = q xor (q shl 2)
            q = (q xor (q shl 4)) and 0xff
            if (q and 0x80 != 0) q = q xor 0x09
            val value = (q xor rotl8(q, 1) xor rotl8(q, 2) xor rotl8(q, 3) xor rotl8(q, 4)) xor 0x63
            sbox[p] = value
            inverseSbox[value] = p
        } while (p != 1)
        sbox[0] = 0x63
        inverseSbox[0x63] = 0
    }

    private fun rotl8(value: Int, shift: Int): Int = ((value shl shift) or (value ushr (8 - shift))) and 0xff

    private fun xtime(value: Int): Int = ((value shl 1) xor (if (value and 0x80 != 0) 0x1b else 0)) and 0xff

    fun encryptEcb(plain: ByteArray, key: ByteArray): ByteArray = encrypt(plain, key, iv = null)

    fun encryptCbc(plain: ByteArray, key: ByteArray, iv: ByteArray): ByteArray = encrypt(plain, key, iv)

    private fun encrypt(plain: ByteArray, key: ByteArray, iv: ByteArray?): ByteArray {
        require(key.size == 16) { "AES-128 needs a 16 byte key" }
        require(iv == null || iv.size == 16) { "AES needs a 16 byte iv" }
        val padding = 16 - plain.size % 16
        val out = plain.copyOf(plain.size + padding)
        out.fill(padding.toByte(), fromIndex = plain.size)
        val roundKeys = expandKey(key)
        val state = IntArray(16)
        val chain = IntArray(16) { iv?.get(it)?.toInt()?.and(0xff) ?: 0 }
        for (offset in out.indices step 16) {
            for (i in 0 until 16) state[i] = (out[offset + i].toInt() and 0xff) xor chain[i]
            encryptBlock(state, roundKeys)
            for (i in 0 until 16) {
                out[offset + i] = state[i].toByte()
                if (iv != null) chain[i] = state[i]
            }
        }
        return out
    }

    private fun expandKey(key: ByteArray): IntArray {
        val expanded = IntArray(176)
        for (i in 0 until 16) expanded[i] = key[i].toInt() and 0xff
        var rcon = 1
        for (i in 16 until 176 step 4) {
            var a = expanded[i - 4]
            var b = expanded[i - 3]
            var c = expanded[i - 2]
            var d = expanded[i - 1]
            if (i % 16 == 0) {
                val first = a
                a = sbox[b] xor rcon
                b = sbox[c]
                c = sbox[d]
                d = sbox[first]
                rcon = xtime(rcon)
            }
            expanded[i] = expanded[i - 16] xor a
            expanded[i + 1] = expanded[i - 15] xor b
            expanded[i + 2] = expanded[i - 14] xor c
            expanded[i + 3] = expanded[i - 13] xor d
        }
        return expanded
    }

    private fun encryptBlock(state: IntArray, keys: IntArray) {
        addRoundKey(state, keys, 0)
        for (round in 1..9) {
            substituteAndShift(state)
            mixColumns(state)
            addRoundKey(state, keys, round)
        }
        substituteAndShift(state)
        addRoundKey(state, keys, 10)
    }

    private fun addRoundKey(state: IntArray, keys: IntArray, round: Int) {
        for (i in 0 until 16) state[i] = state[i] xor keys[round * 16 + i]
    }

    private fun substituteAndShift(state: IntArray) {
        val source = IntArray(16) { sbox[state[it]] }
        for (column in 0 until 4) {
            for (row in 0 until 4) {
                state[column * 4 + row] = source[((column + row) and 3) * 4 + row]
            }
        }
    }

    private fun mixColumns(state: IntArray) {
        for (i in 0 until 16 step 4) {
            val a = state[i]
            val b = state[i + 1]
            val c = state[i + 2]
            val d = state[i + 3]
            val all = a xor b xor c xor d
            state[i] = a xor all xor xtime(a xor b)
            state[i + 1] = b xor all xor xtime(b xor c)
            state[i + 2] = c xor all xor xtime(c xor d)
            state[i + 3] = d xor all xor xtime(d xor a)
        }
    }
}
