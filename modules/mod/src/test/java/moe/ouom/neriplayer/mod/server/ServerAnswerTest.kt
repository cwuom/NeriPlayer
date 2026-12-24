package moe.ouom.neriplayer.mod.server

import java.io.IOException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ServerAnswerTest {
    private fun read(json: String) = ServerAnswer.read(Json.parseToJsonElement(json))
    private fun refusal(json: String) = assertThrows(IOException::class.java) { read(json) }.message.orEmpty()

    @Test
    fun textAndBytesAreRead() {
        val text = read("""{"status":201,"type":"text/plain","headers":{"X-Total":12,"Content-Type":"text/csv"},"body":"晴天"}""")
        assertEquals("a header wins over the default type", "text/csv", text.type)
        assertEquals(mapOf("X-Total" to "12"), text.headers)
        assertEquals("晴天", text.body.decodeToString())
        assertArrayEquals(byteArrayOf(-1, 0), read("""{"bodyBase64":"/wA="}""").body)
        assertEquals(200, read("{}").status)
    }

    @Test
    fun filesOfThePackageAreSentAsTheyAre() {
        val files = mapOf("www/index.html" to "<p>", "data.bin" to "0")
        fun open(json: String) = ServerAnswer.read(Json.parseToJsonElement(json)) { files[it]?.toByteArray() }
        val page = open("""{"file":"/www/index.html","headers":{"X-A":"b"}}""")
        assertEquals(listOf(200, "text/html; charset=utf-8", "<p>"), listOf(page.status, page.type, page.body.decodeToString()))
        assertEquals(mapOf("X-A" to "b"), page.headers)
        assertEquals("application/octet-stream", open("""{"file":"data.bin"}""").type)
        assertEquals("text/csv", open("""{"file":"data.bin","type":"text/csv","status":203}""").type)
        for (path in listOf("www/none.js", "../data.bin", "/etc/hosts")) assertEquals(path, 404, open("""{"file":"$path"}""").status)
    }

    @Test
    fun whatTheAppDecidesCannotBeChanged() {
        for (name in listOf("Set-Cookie", "Referrer-Policy", "Connection", "content-length", "Access-Control-Allow-Origin")) {
            assertEquals("the header $name is set by the app", refusal("""{"headers":{"$name":"x"}}"""))
        }
        assertEquals("the header X-A is not usable", refusal("""{"headers":{"X-A":"b\r\nSet-Cookie: c"}}"""))
        assertEquals("the header X A is not usable", refusal("""{"headers":{"X A":"b"}}"""))
        assertEquals("the content type is not usable", refusal("""{"type":"a\nb"}"""))
        assertEquals("more than 32 headers", refusal("""{"headers":{${(0..32).joinToString(",") { "\"h$it\":\"1\"" }}}}"""))
    }

    @Test
    fun unusableAnswersSayWhy() {
        assertEquals("the handler returned no answer", refusal("null"))
        assertEquals("status must be from 200 to 599: 101", refusal("""{"status":101}"""))
        assertEquals("the answer is not valid base64", refusal("""{"bodyBase64":"*"}"""))
    }

    @Test
    fun aLargeAnswerIsRefused() {
        assertEquals("the answer is larger than 5 MB", refusal("""{"body":"${"音".repeat(3_000_000)}"}"""))
    }
}
