package moe.ouom.neriplayer.ui.bigscreen.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 密文是用网页里那段脚本真的算出来的，两边的算法改了一边这里就会失败 */
class PhoneEntryCipherTest {
    private val key = "00112233445566778899aabbccddeeff".hexToBytes()!!
    private val sealed = (
        "0102030405060708090a0b0c0d0e0f105f06fac578a191b0a62843df982811b0bbf51483dae28749e20b42b7ede0c4e8599d62d2a0550ab2cf931bc910d7a45e7db667a41fef3f1965e23d1239e51617" +
            "e9920a4b642196001994c3772c46e0426ed9a614c8e75b216413dd86b067b3d7aefecc071c6435dd"
        ).hexToBytes()!!

    @Test
    fun opensWhatThePageSealed() {
        assertEquals("""{"token":"ghp_exampleTokenForTests0123456789abcdef","note":"音乐 ♪"}""", PhoneEntryCipher.open(sealed, key)!!.decodeToString())
    }

    @Test
    fun refusesAnythingThatWasChanged() {
        sealed.indices.forEach { index ->
            val changed = sealed.copyOf().also { it[index] = (it[index] + 1).toByte() }
            assertNull("byte $index", PhoneEntryCipher.open(changed, key))
        }
    }

    @Test
    fun refusesAnotherKeyAndShortMessages() {
        assertNull(PhoneEntryCipher.open(sealed, ByteArray(16)))
        assertNull(PhoneEntryCipher.open(sealed.copyOf(47), key))
        assertNull(PhoneEntryCipher.open(ByteArray(0), key))
    }

    @Test
    fun hexRejectsWhatIsNotHex() {
        assertEquals("00ff10", byteArrayOf(0, -1, 16).toHex())
        assertNull("abc".hexToBytes())
        assertNull("zz".hexToBytes())
    }
}
