package moe.ouom.neriplayer.ui.tv.phone

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PhoneEntryServerTest {
    private val entered = CompletableFuture<Map<String, String>>()
    private val fields = listOf(
        PhoneEntryField("token", "Token </script>", "ghp_…", secret = true, required = true),
        PhoneEntryField("name", "Name", "", secret = false, required = false)
    )
    private val server = PhoneEntryServer(
        "<html><script>const page = /*PAGE*/null</script></html>", PhoneEntryText("en", "Fill in", "Send", "Sent", "Failed"), fields, isLan = { false }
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

    private fun post(body: String): Int = connect().run {
        requestMethod = "POST"
        doOutput = true
        outputStream.use { it.write(body.toByteArray()) }
        responseCode
    }

    // 和网页里的脚本做同样的事
    private fun seal(json: String, key: ByteArray = address.fragment.hexToBytes()!!): String {
        fun hmac(key: ByteArray, message: ByteArray) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, algorithm)) }.doFinal(message)
        val nonce = ByteArray(16) { (it * 7).toByte() }
        val cipher = hmac(key, "cipher".toByteArray())
        val plain = json.toByteArray()
        val out = ByteArrayOutputStream().apply { write(nonce) }
        plain.indices.chunked(32).forEachIndexed { block, part ->
            val stream = hmac(cipher, nonce + ByteBuffer.allocate(4).putInt(block).array())
            part.forEachIndexed { index, at -> out.write((plain[at] xor stream[index]).toInt()) }
        }
        val sealed = out.toByteArray()
        return (sealed + hmac(hmac(key, "check".toByteArray()), sealed)).toHex()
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
        assertEquals(mapOf("token" to " ghp_音乐 ", "name" to ""), entered.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun ignoresMessagesWithoutTheRightKey() {
        assertEquals(403, post(seal("""{"token":"x"}""", key = ByteArray(16))))
        assertEquals(403, post("""{"token":"x"}"""))
        assertEquals(403, post(seal("[1,2]")))
        assertEquals(404, connect("/other").responseCode)
        assertFalse(entered.isDone)
    }

    @Test
    fun whatIsLeftOfARefusedMessageIsNotReadAsTheNextRequest() {
        // 没读完就断开，有的系统上来不及看到 413，只看到连接断了
        val refused = try {
            post("0".repeat(70_000))
        } catch (error: IOException) {
            if (error is SocketTimeoutException) throw error
            413
        }
        assertEquals(413, refused)
        assertEquals(404, connect("/other").responseCode)
        assertEquals(200, post(seal("""{"token":"x"}""")))
        assertEquals("x", entered.get(5, TimeUnit.SECONDS)["token"])
    }

    @Test
    fun aMessageWithoutTheKeyLeavesTheFormOpen() {
        assertEquals(403, post(seal("""{"token":"x"}""", key = ByteArray(16))))
        assertEquals(200, connect().responseCode)
        assertFalse(entered.isDone)
    }
}
