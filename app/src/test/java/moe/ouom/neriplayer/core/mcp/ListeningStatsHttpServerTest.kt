package moe.ouom.neriplayer.core.mcp

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.Socket
import java.time.LocalDate
import kotlinx.serialization.json.*
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportWindow
import moe.ouom.neriplayer.data.stats.report.ListeningReportRhythm
import moe.ouom.neriplayer.data.stats.report.ListeningReportRank
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ListeningStatsHttpServerTest {
    private var token = "test-token"
    private val server = ListeningStatsHttpServer("127.0.0.1", 0, { token }, ListeningStatsProtocol(::fixture))
    private val client = OkHttpClient()
    private var calls = 0
    private var hourMs = 12_345L

    private fun fixture(window: ListeningReportWindow): ListeningReport {
        calls++
        return ListeningReport(window,
            12_345, 1, 1, 1, true, listOf(ListeningReportRank("Song", 12_345, 1, "Artist")),
            listOf(ListeningReportRank("Artist", 12_345, 1)),
            ListeningReportRhythm(12_345, 12_345, List(7) { if (it == 1) 12_345L else 0L },
                List(24) { if (it == 22) hourMs else 0L }, LocalDate.of(2024, 2, 6)))
    }

    @Before fun start() = server.start(3000, true)
    @After fun stop() = server.stop()

    @Test fun discoversAndReadsCalendarStatisticsWithoutLeakingStorageFields() {
        val init = rpc("initialize", """{"protocolVersion":"2025-06-18","capabilities":{}}""")
        assertEquals("2025-06-18", init["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
        val list = rpc("tools/list")["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals("get_listening_stats", list.single().jsonObject["name"]!!.jsonPrimitive.content)
        for ((input, end) in listOf("2024-02" to "2024-02-29", "2024" to "2024-12-31")) {
            val result = call(input)["result"]!!.jsonObject
            val stats = result["structuredContent"]!!.jsonObject
            assertEquals(end, stats["endDateInclusive"]!!.jsonPrimitive.content)
            assertEquals(true, stats["missingBreakdown"]!!.jsonPrimitive.boolean)
            val rhythm = stats["listeningRhythm"]!!.jsonObject
            assertEquals(12_345L, rhythm["averagePerActiveDayMs"]!!.jsonPrimitive.long)
            assertEquals(12_345L, rhythm["averagePerPlayMs"]!!.jsonPrimitive.long)
            assertEquals(12_345L, rhythm["weekdayListenMs"]!!.jsonArray[1].jsonPrimitive.long)
            assertEquals(12_345L, rhythm["hourlyListenMs"]!!.jsonArray[22].jsonPrimitive.long)
            assertEquals(true, rhythm["hourlyBreakdownComplete"]!!.jsonPrimitive.boolean)
            assertEquals("2024-02-06", rhythm["earliestTrackListenDate"]!!.jsonPrimitive.content)
            val track = stats["tracks"]!!.jsonArray.single().jsonObject
            assertEquals(setOf("name", "artist", "playCount", "listenMs"), track.keys)
            assertEquals(12_345L, track["listenMs"]!!.jsonPrimitive.long)
        }
        assertEquals(2, calls)
    }

    @Test fun flagsHourlyDistributionsThatCoverOnlyPartOfTheTotal() {
        hourMs = 6_000
        val rhythm = call("all")["result"]!!.jsonObject["structuredContent"]!!.jsonObject["listeningRhythm"]!!.jsonObject
        assertEquals(6_000L, rhythm["hourlyListenMs"]!!.jsonArray[22].jsonPrimitive.long)
        assertEquals(false, rhythm["hourlyBreakdownComplete"]!!.jsonPrimitive.boolean)
    }

    @Test fun acceptsDailyRollingCustomAndAllTimeReports() {
        val today = LocalDate.now()
        for ((input, start, end) in listOf(
            Triple("2024-02-29", "2024-02-29", "2024-02-29"),
            Triple("2024-02-26/2024-03-03", "2024-02-26", "2024-03-03"),
            Triple("last:14", today.minusDays(13).toString(), today.toString()),
            Triple("all", null, null)
        )) {
            val stats = call(input)["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            assertEquals(start, stats["startDate"]!!.jsonPrimitive.contentOrNull)
            assertEquals(end, stats["endDateInclusive"]!!.jsonPrimitive.contentOrNull)
        }
    }

    @Test fun discoversDaysAndReadsArbitraryInclusiveWindows() {
        val tool = rpc("tools/list")["result"]!!.jsonObject["tools"]!!.jsonArray.single().jsonObject
        val schema = tool["inputSchema"]!!.jsonObject
        val days = schema["properties"]!!.jsonObject["days"]!!.jsonObject
        assertEquals("integer", days["type"]!!.jsonPrimitive.content)
        assertEquals(1, days["minimum"]!!.jsonPrimitive.int)
        val today = LocalDate.now()
        for (count in listOf(1, 37, 366, 1001)) {
            val result = callArgs("""{"days":$count}""")["result"]!!.jsonObject["structuredContent"]!!.jsonObject
            assertEquals(today.minusDays(count - 1L).toString(), result["startDate"]!!.jsonPrimitive.content)
            assertEquals(today.toString(), result["endDateInclusive"]!!.jsonPrimitive.content)
            assertEquals(call("last:$count")["result"]!!.jsonObject["structuredContent"], result)
        }
        val huge = callArgs("""{"days":100000000000000000000}""")["result"]!!.jsonObject["structuredContent"]!!.jsonObject
        assertEquals("0001-01-01", huge["startDate"]!!.jsonPrimitive.content)
    }

    @Test fun rejectsInvalidOrAmbiguousDayCountsBeforeReading() {
        val bad = listOf("0", "-2", "1.5", "\"7\"", "null", "true", "[]", "{}").map { """{"days":$it}""" }
        for (args in bad + listOf("{}", """{"unexpected":4}""", """{"days":7,"period":"all"}""")) {
            assertEquals(-32602, callArgs(args)["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        }
        assertEquals(0, calls)
    }

    @Test fun validatesCredentialsOriginAndPeriodBeforeReadingStats() {
        assertEquals(401, post("{}", authorization = null).first)
        assertEquals(403, post("{}", origin = "http://untrusted.invalid").first)
        token = "rotated"
        assertEquals(401, post("{}", authorization = "Bearer test-token").first)
        assertEquals(200, post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""").first)
        assertEquals(202, post("""{"jsonrpc":"2.0","method":"notifications/initialized"}""").first)
        for (bad in listOf("2024-13", "2024-2", "9999", "yesterday", "2025-02-29", "2024-03-01/2024-02-01", "last:0", "last:-3")) {
            assertEquals(-32602, call(bad)["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        }
        assertEquals(0, calls)
    }

    @Test fun rejectsDeeplyNestedBodiesWithoutParsingThem() {
        val nested = "[".repeat(16_000)
        val (status, text) = post(nested)
        assertEquals(200, status)
        assertEquals(-32700, Json.parseToJsonElement(text).jsonObject["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        val quoted = """{"jsonrpc":"2.0","id":1,"method":"ping","params":{"note":"${"[{".repeat(64)}\\\""}}"""
        assertEquals(JsonObject(emptyMap()), Json.parseToJsonElement(post(quoted).second).jsonObject["result"])
    }

    @Test fun releasesStalledConnectionsSoLaterRequestsAreServed() {
        val limited = ListeningStatsHttpServer("127.0.0.1", 0, { token }, ListeningStatsProtocol(::fixture), 300)
        limited.start(60_000, true)
        val stalled = List(4) { Socket("127.0.0.1", limited.listeningPort) }
        try {
            for (socket in stalled) {
                socket.getOutputStream().apply { write("POST /mcp HTTP/1.1\r\n".toByteArray()); flush() }
            }
            for (socket in stalled) {
                socket.soTimeout = 10_000
                assertEquals(-1, socket.getInputStream().read())
            }
            val ping = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
            // 客户端先看到连接关闭，许可要等工作线程退出后才归还
            var status = 0
            for (attempt in 1..50) {
                status = try { post(ping, port = limited.listeningPort).first } catch (_: IOException) { 0 }
                if (status == 200) break
                Thread.sleep(100)
            }
            assertEquals(200, status)
        } finally {
            stalled.forEach(Socket::close)
            limited.stop()
        }
    }

    private fun call(period: String) = callArgs("""{"period":"$period"}""")

    private fun callArgs(arguments: String) = rpc("tools/call",
        """{"name":"get_listening_stats","arguments":$arguments}""")

    private fun rpc(method: String, params: String = "{}"): JsonObject {
        val (status, text) = post("""{"jsonrpc":"2.0","id":1,"method":"$method","params":$params}""")
        assertEquals(200, status)
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun post(
        body: String, authorization: String? = "Bearer $token", origin: String? = null, port: Int = server.listeningPort
    ): Pair<Int, String> {
        val request = Request.Builder().url("http://127.0.0.1:$port/mcp")
            .post(body.toRequestBody("application/json".toMediaType()))
        authorization?.let { request.header("Authorization", it) }
        origin?.let { request.header("Origin", it) }
        return client.newCall(request.build()).execute().use { it.code to it.body.string() }
    }
}
