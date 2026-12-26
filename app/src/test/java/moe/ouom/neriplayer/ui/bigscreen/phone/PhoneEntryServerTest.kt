package moe.ouom.neriplayer.ui.bigscreen.phone

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PhoneEntryServerTest {
    private val entered = CompletableFuture<PhoneEntry>()
    private val fields = listOf(
        PhoneEntryField("token", "Token </script>", "ghp_…", secret = true, required = true),
        PhoneEntryField("name", "Name", "", secret = false, required = false)
    )
    private val server = PhoneEntryServer(
        "<html><script>const page = /*PAGE*/null</script></html>", PhoneEntryText("en", "Fill in", "Send", "Sent", "Failed"), PhoneEntryForm(fields), isLan = { false }
    ) { entered.complete(it) }
    private lateinit var address: URI

    @Before
    fun start() {
        server.start()
        address = URI(server.address("127.0.0.1"))
    }

    @After
    fun stop() = server.stop()

    private fun connect(path: String = "/") = (URI("http://127.0.0.1:${address.port}$path").toURL().openConnection() as HttpURLConnection).apply {
        connectTimeout = 5_000
        readTimeout = 5_000
    }

    private fun post(body: ByteArray, to: URI = address): Int = (to.toURL().openConnection() as HttpURLConnection).run {
        connectTimeout = 5_000
        readTimeout = 5_000
        requestMethod = "POST"
        doOutput = true
        outputStream.use { it.write(body) }
        responseCode
    }

    // 和网页里的脚本做同样的事
    private fun seal(json: String, file: ByteArray = ByteArray(0), key: ByteArray = address.fragment.hexToBytes()!!, claimed: Int? = null): ByteArray {
        fun hmac(key: ByteArray, message: ByteArray) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, algorithm)) }.doFinal(message)
        val nonce = ByteArray(16) { (it * 7).toByte() }
        val cipher = hmac(key, "cipher".toByteArray())
        val words = json.toByteArray()
        val plain = ByteBuffer.allocate(4).putInt(claimed ?: words.size).array() + words + file
        val out = ByteArrayOutputStream().apply { write(nonce) }
        plain.indices.chunked(32).forEachIndexed { block, part ->
            val stream = hmac(cipher, nonce + ByteBuffer.allocate(4).putInt(block).array())
            part.forEachIndexed { index, at -> out.write((plain[at] xor stream[index]).toInt()) }
        }
        val sealed = out.toByteArray()
        return sealed + hmac(hmac(key, "check".toByteArray()), sealed)
    }

    @Test
    fun thePageShowsTheFieldsButNeverTheKey() {
        val page = connect().run { inputStream.reader().readText() }
        assertTrue(page.contains("\"token\""))
        assertFalse("a label must not end the script", page.contains("Token </script>"))
        assertFalse(page.contains(address.fragment))
    }

    @Test
    fun handsOverWhatThePhoneSent() {
        assertEquals(200, post(seal("""{"token":" ghp_音乐 ","other":"x"}""")))
        entered.get(5, TimeUnit.SECONDS).run {
            assertEquals(mapOf("token" to " ghp_音乐 ", "name" to ""), values)
            assertNull(file)
        }
    }

    @Test
    fun aFileComesAlongOnlyWhenTheFormAsksForOne() {
        val script = ByteArray(300_000) { (it % 251).toByte() }
        assertEquals("a form without a file has a small limit", 413, refusedOr { post(seal("{}", script)) })
        val received = CompletableFuture<PhoneEntry>()
        val withFile = PhoneEntryServer(
            "/*PAGE*/null", PhoneEntryText("en", "Fill in", "Send", "Sent", "Failed"), PhoneEntryForm(fields, PhoneEntryFile("Mod file", "Too large", "Empty")), isLan = { false }
        ) { received.complete(it) }
        withFile.start()
        try {
            val target = URI(withFile.address("127.0.0.1"))
            val page = target.toURL().readText()
            assertTrue(page, page.contains("\"file\":{\"label\":\"Mod file\",\"max\":$MAX_FILE_BYTES,"))
            assertEquals(200, post(seal("{}", script, target.fragment.hexToBytes()!!), target))
            assertArrayEquals(script, received.get(5, TimeUnit.SECONDS).file)
        } finally {
            withFile.stop()
        }
    }

    @Test
    fun aMessageThatClaimsMoreTextThanItHasIsRefused() {
        for (claimed in listOf(14, Int.MAX_VALUE, -1)) assertEquals("claimed $claimed", 403, post(seal("""{"token":"x"}""", claimed = claimed)))
        assertFalse(entered.isDone)
    }

    /** 没读完就断开，有的系统上来不及看到 413，只看到连接断了 */
    private fun refusedOr(send: () -> Int): Int = try {
        send()
    } catch (_: IOException) {
        413
    }

    @Test
    fun ignoresMessagesWithoutTheRightKey() {
        assertEquals(403, post(seal("""{"token":"x"}""", key = ByteArray(16))))
        assertEquals(403, post("""{"token":"x"}""".toByteArray()))
        assertEquals(403, post(seal("[1,2]")))
        assertEquals(404, connect("/other").responseCode)
        assertFalse(entered.isDone)
    }

    @Test
    fun whatIsLeftOfARefusedMessageIsNotReadAsTheNextRequest() {
        assertEquals(413, refusedOr { post(ByteArray(70_000)) })
        assertEquals(404, connect("/other").responseCode)
        assertEquals(200, post(seal("""{"token":"x"}""")))
        assertEquals("x", entered.get(5, TimeUnit.SECONDS).values["token"])
    }

    @Test
    fun aMessageWithoutTheKeyLeavesTheFormOpen() {
        assertEquals(403, post(seal("""{"token":"x"}""", key = ByteArray(16))))
        assertEquals(200, connect().responseCode)
        assertFalse(entered.isDone)
    }
}
