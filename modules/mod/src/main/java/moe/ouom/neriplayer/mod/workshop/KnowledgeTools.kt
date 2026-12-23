package moe.ouom.neriplayer.mod.workshop

import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import moe.ouom.neriplayer.mod.workshop.WorkshopTool.Field

private const val STRING = "string"
private const val MAX_ICONS = 40
private const val MAX_TEXTS = 60
private val ICON_SLOTS = listOf("nav.home", "nav.explore", "nav.library", "nav.settings", "home.title")

/** 查资料的工具，不碰任何装着的模组 */
internal val knowledgeTools = listOf(
    WorkshopTool(
        "mod_guide",
        "How to write a NeriPlayer mod: how mods run, the steps to follow, the rules, common mistakes, a checklist, every permission, " +
            "limits and the full type declarations. Read this before writing code. Pass example to get the source of a working mod instead.",
        readOnly = true, fields = listOf(Field("example", STRING, choices = WorkshopLibrary.EXAMPLES))
    ) { workshop, input ->
        WorkshopAnswer(input.optional("example")?.let(workshop.library::example) ?: workshop.library.guide())
    },
    WorkshopTool(
        "mod_api",
        "Look something up in the API: what a function, hook, event, header tag or permission does, what it takes and returns, its limits, " +
            "and a complete example that runs. Without query it lists all groups and names.",
        readOnly = true, fields = listOf(
            Field("query", STRING, "A name such as neri.player.enqueue, a group such as looks, or words such as \"lyrics translation\"")
        )
    ) { workshop, input ->
        WorkshopAnswer(input.optional("query")?.trim()?.takeIf(String::isNotEmpty)?.let(workshop.library::api) ?: workshop.library.overview())
    },
    WorkshopTool(
        "mod_icon",
        "Icons for mods, ready to paste. query searches the built-in library, key returns the code of one icon, svg converts your own drawing. " +
            "Use it instead of inventing path data.",
        readOnly = true, fields = listOf(
            Field("query", STRING, "Words in English or Chinese, for example \"star\". Empty lists everything"),
            Field("key", STRING, "The key of a library icon"),
            Field("svg", STRING, "SVG markup or a single path"),
            Field("slot", STRING, "Where it goes. Without a slot you get the forms for @icon and for menu items", choices = ICON_SLOTS)
        )
    ) { workshop, input -> icon(workshop.library, input) },
    WorkshopTool(
        "mod_texts",
        "Find the names of texts in the app's interface, for neri.ui.text. Searches names and the current wording. " +
            "Placeholders such as %1\$d must be kept.",
        readOnly = true, fields = listOf(Field("query", STRING, "Part of the text on the screen or of its name", required = true))
    ) { workshop, input ->
        val found = workshop.bench.texts(input.text("query"))
        answer {
            putJsonArray("texts") {
                found.take(MAX_TEXTS).forEach { addJsonObject { put("name", it.name); put("text", it.text) } }
            }
            if (found.size > MAX_TEXTS) put("more", found.size - MAX_TEXTS)
        }
    }
)

private fun icon(library: WorkshopLibrary, input: WorkshopInput): WorkshopAnswer {
    val svg = input.optional("svg")
    val key = input.optional("key")
    if (svg == null && key == null) return answer {
        val found = library.icons(input.optional("query").orEmpty())
        putJsonArray("icons") { found.take(MAX_ICONS).forEach { addJsonObject { put("key", it.key); put("name", it.en); put("group", it.group) } } }
        if (found.size > MAX_ICONS) put("more", found.size - MAX_ICONS)
    }
    val (choice, line) = if (svg != null) library.drawn(svg) else library.icon(checkNotNull(key))
    val slot = input.optional("slot")
    return answer {
        if (slot != null) put("code", choice.script(slot)) else {
            put("header", "@icon $line")
            put("menuItem", "icon: ${choice.literal()}")
        }
    }
}
