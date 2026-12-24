package moe.ouom.neriplayer.mod.workshop

import java.time.LocalDate
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import moe.ouom.neriplayer.mod.authoring.StageLight
import moe.ouom.neriplayer.mod.trace.TraceGroup
import moe.ouom.neriplayer.mod.workshop.WorkshopTool.Field

private const val STRING = "string"
private val ID = Field("id", STRING, "The @id of a shared mod", required = true)

/** 执行轨迹里可以只看的几类 */
private val TRACE_GROUPS = mapOf(
    "calls" to TraceGroup.Called, "network" to TraceGroup.Network, "data" to TraceGroup.Data, "changes" to TraceGroup.Change,
    "screen" to TraceGroup.Screen, "app" to TraceGroup.App
)
private const val REFUSED = "refused"

/** 试运行、看外观、调设置和数据的工具 */
internal val trialTools = listOf(
    WorkshopTool(
        "mod_run",
        "Run one part of a shared mod and return its result, how long it took and what it logged. mod_list names the parts, " +
            "for example source.search, menu.<id>, button.<key>, page.<id>, bar.<id>, gesture.<area>.<kind>, lyrics.load or server.GET /path, which reaches the handler without opening a port. " +
            "audio.chain checks the sound effects and gives their " +
            "frequency response without touching what is playing. Use input to try other situations. " +
            "An event such as player.track returns null once every listener has finished, its errors are in the log. " +
            "page.<id> loads a page and lists its blocks; input {\"params\":{...}} opens it with params, and {\"tap\":\"title or id\",\"value\":...} then " +
            "taps something or changes a control and shows the page afterwards.",
        readOnly = false, reachesNetwork = true, fields = listOf(
            ID, Field("part", STRING, required = true),
            Field(
                "text", STRING, "The search text for source.search and search.results, the lyrics for lyrics.load, or the body (or the first :parameter) of a server route"
            ),
            Field(
                "input", "object",
                "Values to replace in what the part receives, for example {\"reason\":\"unavailable\",\"song\":{\"source\":\"netease\",\"id\":\"186016\"," +
                    "\"title\":\"...\",\"artist\":\"...\"}}, {\"page\":2}, {\"kind\":\"translation\"} or, for a server route, " +
                    "{\"query\":\"a=1\",\"body\":\"{}\",\"headers\":{}}"
            )
        )
    ) { workshop, input ->
        val (result, lines) = workshop.bench.run(input.text("id"), input.text("part"), input.optional("text").orEmpty(), input.fields("input"))
        answer(failed = result.error != null) {
            result.value?.let { put("value", it) }
            result.error?.let { put("error", it) }
            result.at?.let {
                put("file", it.file)
                put("line", it.line)
            }
            put("millis", result.millis)
            put("logs", logs(lines))
        }
    },
    WorkshopTool(
        "mod_logs", "Recent console output and errors of a shared mod, oldest first.",
        readOnly = true, fields = listOf(ID, Field("after", "integer", "Only lines after this sequence number"))
    ) { workshop, input ->
        val lines = workshop.bench.logs(input.text("id"), input.number("after"))
        answer { put("logs", logs(lines)) }
    },
    WorkshopTool(
        "mod_trace",
        "What a shared mod really did, newest first: the calls it received, what it asked the app to do, the hosts it reached, what was refused and how long " +
            "each took. Repeated events share one entry with a count and a total. Use it to find slow, failing or needless requests. It never holds contents, " +
            "addresses or credentials; those are in mod_logs only if the mod prints them.",
        readOnly = true, fields = listOf(
            ID, Field("only", STRING, "Everything if left out", choices = TRACE_GROUPS.keys.toList() + REFUSED),
            Field("after", "integer", "Only what happened after this time, the \"until\" of an earlier entry")
        )
    ) { workshop, input ->
        val only = input.optional("only")
        if (only != null && only != REFUSED && only !in TRACE_GROUPS) throw WorkshopArgumentException("unknown kind $only")
        val entries = workshop.bench.trace(input.text("id"), TRACE_GROUPS[only], only == REFUSED, input.number("after"))
        answer { put("trace", trace(entries)) }
    },
    WorkshopTool(
        "mod_preview",
        "A picture of what the mod draws: background, effects, cover effect and icons on a sketch of the player page and the navigation bar. " +
            "It is drawn for you and never shows the user's screen. Take several at different seconds to judge movement.",
        readOnly = true, fields = listOf(
            ID, Field("seconds", "number", "How long the effect has been running, 5 if left out"),
            Field("dark", "boolean", "The dark theme. The player page is always dark"),
            Field("beat", "number", "0 to 1, how strong the beat is at that moment"),
            Field("date", STRING, "yyyy-MM-dd, to see the looks scheduled for a day")
        )
    ) { workshop, input ->
        val beat = input.decimal("beat", 0f).coerceIn(0f, 1f)
        val light = StageLight(input.flag("dark"), input.decimal("seconds", DEFAULT_SECONDS).coerceIn(0f, MAX_SECONDS), beat, beat, day(input.optional("date")))
        val picture = workshop.bench.picture(input.text("id"), light)
        WorkshopAnswer(picture.problems.ifEmpty { listOf("Drawn without problems.") }.joinToString("\n"), jpeg = picture.jpeg)
    },
    WorkshopTool(
        "mod_settings", "The settings of a shared mod with their values. Pass key and value to change one, as the user would.",
        readOnly = false, fields = listOf(ID, Field("key", STRING), Field("value", null, "true or false, a number or a text, depending on the type"))
    ) { workshop, input ->
        val id = input.text("id")
        input.optional("key")?.let { workshop.bench.change(id, it, input.value("value") ?: throw WorkshopArgumentException("value is missing")) }
        val settings = workshop.bench.settings(id)
        answer {
            putJsonArray("settings") {
                for ((setting, value) in settings) addJsonObject {
                    put("key", setting.key)
                    put("type", setting.type.name.lowercase())
                    put("title", setting.title)
                    put("value", value ?: JsonNull)
                    if (setting.options.isNotEmpty()) put("options", strings(setting.options.map { it.value }))
                }
            }
        }
    },
    WorkshopTool(
        "mod_storage",
        "What a shared mod keeps in neri.storage. Read all of it, change or remove one key, or clear it to try the first run again.",
        readOnly = false, replaces = true, fields = listOf(
            ID, Field("action", STRING, "read if left out", choices = listOf("read", "set", "remove", "clear")),
            Field("key", STRING), Field("value", null, "Any JSON value, for set")
        )
    ) { workshop, input ->
        val id = input.text("id")
        when (val action = input.optional("action") ?: "read") {
            "read" -> Unit
            "set" -> workshop.bench.store(id, input.text("key"), input.value("value") ?: throw WorkshopArgumentException("value is missing"))
            "remove" -> workshop.bench.store(id, input.text("key"), null)
            "clear" -> workshop.bench.clear(id)
            else -> throw WorkshopArgumentException("unknown action $action")
        }
        val kept = workshop.bench.storage(id)
        val text = kept.toString()
        answer {
            put("size", text.length)
            if (text.length <= MAX_STORAGE_CHARS) put("values", kept) else {
                val key = input.optional("key")
                put("keys", strings(kept.keys))
                if (key != null) put("value", JsonPrimitive(kept[key].toString().take(MAX_STORAGE_CHARS)))
            }
        }
    }
)

private const val DEFAULT_SECONDS = 5f
private const val MAX_SECONDS = 3_600f
private const val MAX_STORAGE_CHARS = 30_000

private fun day(text: String?): String = when {
    text == null -> LocalDate.now().toString()
    DAY.matches(text) -> text
    else -> throw WorkshopArgumentException("date must be yyyy-MM-dd")
}

private val DAY = Regex("""\d{4}-\d{2}-\d{2}""")
