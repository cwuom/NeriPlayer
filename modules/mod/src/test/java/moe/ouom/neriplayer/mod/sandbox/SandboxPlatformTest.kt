package moe.ouom.neriplayer.mod.sandbox

import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.util.Base64
import javax.crypto.Cipher
import moe.ouom.neriplayer.mod.engine.ScriptFailure
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用到 Binder 和 JDK 私钥的部分，iOS 版不跑这里的用例 */
class SandboxPlatformTest {
    private fun transform(operation: String, text: String, data: ByteArray): ByteArray = ScriptTransforms.apply(operation, text, data, null, null)

    @Test
    fun largeMessagesAreReassembledAndOversizedOnesRejected() {
        val inbox = RecordingInbox()
        val host = InboundHost(inbox)
        val text = "x".repeat(BinderOutbox.CHUNK_CHARS * 2 + 5)
        BinderOutbox(host) {}.message("log", text)
        BinderOutbox(host) {}.message("ready", null)
        assertEquals(listOf("log" to text, "ready" to null), inbox.messages.toList())
        repeat(200) { host.message("log", "y".repeat(BinderOutbox.CHUNK_CHARS), true) }
        assertEquals(listOf(ScriptFailure.OutOfMemory), inbox.faults.toList())
    }

    @Test
    fun closedHostIgnoresLateMessages() {
        val inbox = RecordingInbox()
        InboundHost(inbox).apply {
            close()
            message("request", "{}", false)
            fault(0, "late")
        }
        assertTrue(inbox.messages.isEmpty() && inbox.faults.isEmpty())
    }

    /** 说成别的，主进程就会以为其他模组还能接着用这个进程。没有人可以告诉时也照样要结束 */
    @Test
    fun aStuckScriptIsReportedAsTheEndOfTheWholeProcessBeforeItEnds() {
        val inbox = RecordingInbox()
        for (host in listOf(InboundHost(inbox), null)) {
            val cells = ByteBuffer.wrap(byteArrayOf(1, 1))
            var known: List<ScriptFailure>? = null
            endProcess(host, TurnMarks().apply { open(cells) }) { known = inbox.faults.toList() }
            assertEquals(listOf(ScriptFailure.Crashed), known)
            assertEquals("nobody else is blamed", listOf<Byte>(0, 0), cells.array().toList())
        }
    }

    @Test
    fun aPublicKeyEncryptsWithEveryPadding() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        val plain = Base64.getEncoder().encodeToString(pair.public.encoded)
        val pem = "-----BEGIN PUBLIC KEY-----\n${plain.chunked(64).joinToString("\n")}\n-----END PUBLIC KEY-----\n"
        val data = "secret".toByteArray()
        for ((padding, name) in listOf("pkcs1" to "PKCS1Padding", "oaep" to "OAEPWithSHA-1AndMGF1Padding")) {
            val sealed = transform("rsa.$padding", pem, data)
            val opened = Cipher.getInstance("RSA/ECB/$name").apply { init(Cipher.DECRYPT_MODE, pair.private) }.doFinal(sealed)
            assertArrayEquals(padding, data, opened)
        }
        assertArrayEquals("LX scripts use the old name", transform("rsa.none", pem, data), transform("rsa.encrypt", plain, data))
        assertThrows(IllegalArgumentException::class.java) { transform("rsa.later", pem, data) }
    }
}
