package moe.ouom.neriplayer.core.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportPeriod
import moe.ouom.neriplayer.data.stats.report.ListeningReportRank
import java.time.LocalDate

internal const val MCP_VERSION = "2025-11-25"
internal val supportedMcpVersions = setOf(MCP_VERSION, "2025-06-18", "2025-03-26")
private const val TOOL = "get_listening_stats"
private val periodPattern = Regex("""([0-9]{4})(?:-(0[1-9]|1[0-2]))?""")
private val tool = Json.parseToJsonElement("""
    {"name":"get_listening_stats","description":"Listening statistics for a calendar month or year in the phone's time zone. Rankings are by listening time (milliseconds). missingBreakdown means older data could not be fully attributed.",
     "inputSchema":{"type":"object","properties":{"period":{"type":"string","description":"YYYY-MM or YYYY"}},"required":["period"],"additionalProperties":false},
     "annotations":{"readOnlyHint":true,"openWorldHint":false}}
""")

internal class ListeningStatsProtocol(private val read: suspend (ListeningReportPeriod) -> ListeningReport) {
    suspend fun reply(body: String): JsonObject? {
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
                val period = args?.text("period")?.let(::parsePeriod)
                if (period == null || args.size != 1) return error(id, -32602, "Expected period YYYY-MM or YYYY")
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

    private fun parsePeriod(raw: String): ListeningReportPeriod? {
        val match = periodPattern.matchEntire(raw) ?: return null
        val year = match.groupValues[1].toInt()
        if (year == 0) return null
        val period = ListeningReportPeriod(year, match.groups[2]?.value?.toInt())
        return period.takeUnless { it.dates(LocalDate.now()).isEmpty() }
    }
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
    put("startDate", dates.start.toString())
    put("endDateInclusive", dates.endInclusive.toString())
    put("timeZone", zone.id)
    put("totalListenMs", listenMs)
    put("playCount", playCount)
    put("trackCount", trackCount)
    put("activeDays", activeDays)
    put("missingBreakdown", missingBreakdown)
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
