package moe.ouom.neriplayer.core.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportPeriod
import moe.ouom.neriplayer.data.stats.report.ListeningReportRank
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.data.stats.report.ListeningReportWindow
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

internal const val MCP_VERSION = "2025-11-25"
internal val supportedMcpVersions = setOf(MCP_VERSION, "2025-06-18", "2025-03-26")
private const val TOOL = "get_listening_stats"
private const val MAX_JSON_DEPTH = 32
private val periodPattern = Regex("""([0-9]{4})(?:-(0[1-9]|1[0-2]))?""")
private val tool = Json.parseToJsonElement("""
    {"name":"get_listening_stats","description":"Listening statistics for the requested period in the phone's time zone. Rankings are by listening time (milliseconds). listeningRhythm includes averages in milliseconds and recorded listening time by weekday (Monday to Sunday) and local hour (0 to 23). An all-zero distribution means there is no recorded detail. earliestTrackListenDate is the earliest known listen for a matching track and can predate the range. missingBreakdown means older data could not be fully attributed. hourlyBreakdownComplete is false when hourlyListenMs covers only part of totalListenMs, so its peaks describe only the listens that have hourly detail.",
     "inputSchema":{"type":"object","properties":{
       "days":{"type":"integer","minimum":1,"description":"Last N calendar days including today. For example, 37 means today and the previous 36 days. The earliest report date is 0001-01-01."},
       "period":{"type":"string","description":"YYYY, YYYY-MM, YYYY-MM-DD, an inclusive YYYY-MM-DD/YYYY-MM-DD range, last:N for the last N days including today, or all"}
     },"minProperties":1,"maxProperties":1,"additionalProperties":false},
     "annotations":{"readOnlyHint":true,"openWorldHint":false}}
""")

internal class ListeningStatsProtocol(private val read: suspend (ListeningReportWindow) -> ListeningReport) {
    suspend fun reply(body: String): JsonObject? {
        if (exceedsJsonDepth(body)) return error(JsonNull, -32700, "Parse error")
        val request = try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (_: SerializationException) {
            return error(JsonNull, -32700, "Parse error")
        }
        val method = request?.text("method")
        val id = request?.get("id")
        if (request?.text("jsonrpc") != "2.0" || method == null ||
            (id != null && (id !is JsonPrimitive || (!id.isString && id.longOrNull == null)))) {
            return error(JsonNull, -32600, "Invalid request")
        }
        if (id == null) return null
        val params = request["params"] as? JsonObject
        val result = when (method) {
            "initialize" -> buildJsonObject {
                put("protocolVersion", params?.text("protocolVersion")?.takeIf { it in supportedMcpVersions } ?: MCP_VERSION)
                put("capabilities", buildJsonObject { put("tools", buildJsonObject {}) })
                put("serverInfo", buildJsonObject { put("name", "NeriPlayer"); put("version", "1") })
            }
            "ping" -> buildJsonObject {}
            "tools/list" -> buildJsonObject { put("tools", JsonArray(listOf(tool))) }
            "tools/call" -> {
                if (params?.text("name") != TOOL) return error(id, -32602, "Unknown tool")
                val args = params["arguments"] as? JsonObject
                val period = args?.let(::parseWindow)
                    ?: return error(id, -32602, "Provide either a positive integer days or a valid period.")
                try {
                    val stats = read(period).toMcpJson()
                    toolResult(stats.toString(), stats)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    toolResult("Listening statistics unavailable")
                }
            }
            else -> return error(id, -32601, "Method not found")
        }
        return envelope(id, "result", result)
    }

    private fun parseWindow(args: JsonObject): ListeningReportWindow? {
        if (args.size != 1) return null
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        args.text("period")?.let { return parsePeriod(it, today, zone) }
        val number = args["days"] as? JsonPrimitive ?: return null
        if (number.isString) return null
        val days = number.content.toBigDecimalOrNull() ?: return null
        if (days.signum() <= 0 || (days.scale() > 0 && days.stripTrailingZeros().scale() > 0)) return null
        return recentDays(days, today, zone)
    }

    private fun recentDays(days: BigDecimal, today: LocalDate, zone: ZoneId): ListeningReportWindow {
        val availableDays = today.toEpochDay() - LocalDate.of(1, 1, 1).toEpochDay() + 1
        val count = days.min(availableDays.toBigDecimal()).toLong()
        return ListeningReportWindow(PlaybackStatsPeriod.ALL, today.minusDays(count - 1)..today, zone)
    }

    private fun parsePeriod(raw: String, today: LocalDate, zone: ZoneId): ListeningReportWindow? {
        if (raw == "all") return ListeningReportWindow(PlaybackStatsPeriod.ALL, null, zone)
        periodPattern.matchEntire(raw)?.let { match ->
            val year = match.groupValues[1].toInt()
            if (year == 0) return null
            val calendar = ListeningReportPeriod(year, match.groups[2]?.value?.toInt())
            return if (calendar.dates(today).isEmpty()) null else calendar.window(today, zone)
        }
        if (raw.startsWith("last:")) {
            val days = raw.removePrefix("last:").toIntOrNull() ?: return null
            if (days < 1) return null
            return recentDays(days.toBigDecimal(), today, zone)
        }
        val start = parseDate(raw.substringBefore('/')) ?: return null
        val end = if ('/' in raw) parseDate(raw.substringAfter('/')) ?: return null else start
        if (start > end || end > today) return null
        val period = if (start == end) PlaybackStatsPeriod.DAY else PlaybackStatsPeriod.ALL
        return ListeningReportWindow(period, start..end, zone)
    }

    private fun parseDate(value: String): LocalDate? {
        if (value.length != 10) return null
        return try {
            LocalDate.parse(value).takeIf { it.year > 0 }
        } catch (_: java.time.format.DateTimeParseException) {
            null
        }
    }
}

// kotlinx 解析数组时逐层递归，超深嵌套会在工作线程抛出 StackOverflowError 并终止进程
private fun exceedsJsonDepth(body: String): Boolean {
    var depth = 0
    var inString = false
    var escaped = false
    for (char in body) {
        when {
            escaped -> escaped = false
            inString -> if (char == '\\') escaped = true else if (char == '"') inString = false
            char == '"' -> inString = true
            char == '[' || char == '{' -> if (++depth > MAX_JSON_DEPTH) return true
            char == ']' || char == '}' -> depth--
        }
    }
    return false
}

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun envelope(id: JsonElement, key: String, value: JsonElement) = buildJsonObject {
    put("jsonrpc", "2.0")
    put("id", id)
    put(key, value)
}

private fun error(id: JsonElement, code: Int, message: String) = envelope(id, "error", buildJsonObject {
    put("code", code)
    put("message", message)
})

private fun toolResult(text: String, structured: JsonObject? = null) = buildJsonObject {
    put("content", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", text) }) })
    if (structured != null) put("structuredContent", structured) else put("isError", true)
}

private fun ListeningReport.toMcpJson() = buildJsonObject {
    put("startDate", window.dates?.start?.toString())
    put("endDateInclusive", window.dates?.endInclusive?.toString())
    put("timeZone", window.zone.id)
    put("totalListenMs", listenMs)
    put("playCount", playCount)
    put("trackCount", trackCount)
    put("activeDays", activeDays)
    put("missingBreakdown", missingBreakdown)
    put("listeningRhythm", buildJsonObject {
        put("averagePerActiveDayMs", rhythm.averagePerActiveDayMs.takeIf { activeDays > 0 })
        put("averagePerPlayMs", rhythm.averagePerPlayMs.takeIf { playCount > 0 })
        put("weekdayListenMs", JsonArray(rhythm.weekdayListenMs.map(::JsonPrimitive)))
        put("hourlyListenMs", JsonArray(rhythm.hourlyListenMs.map(::JsonPrimitive)))
        put("hourlyBreakdownComplete", hasCompleteHourlyBreakdown)
        put("earliestTrackListenDate", rhythm.earliestTrackListenDate?.toString())
    })
    put("tracks", tracks.rankingJson())
    put("artists", artists.rankingJson())
}

private fun List<ListeningReportRank>.rankingJson() = buildJsonArray {
    for (rank in this@rankingJson) add(buildJsonObject {
        put("name", rank.name)
        rank.artist?.let { put("artist", it) }
        put("listenMs", rank.listenMs)
        put("playCount", rank.playCount)
    })
}
