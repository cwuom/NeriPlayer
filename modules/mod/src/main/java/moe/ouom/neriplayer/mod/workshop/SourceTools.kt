package moe.ouom.neriplayer.mod.workshop

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import moe.ouom.neriplayer.mod.authoring.ScriptOutline
import moe.ouom.neriplayer.mod.workshop.WorkshopTool.Field

private const val STRING = "string"
private val ID = Field("id", STRING, "The @id of a shared mod", required = true)
private val CHANGE = listOf(
    Field("old_text", STRING, "Exact text from mod_read, unique in the file unless replace_all is true"),
    Field("new_text", STRING), Field("replace_all", "boolean")
)

/** 读写源码的工具 */
internal val sourceTools = listOf(
    WorkshopTool(
        "mod_list",
        "The mods the user shared with AI tools: whether they run, the parts mod_run can start, their looks, settings and permissions, " +
            "and what is still waiting for the user's approval.",
        readOnly = true
    ) { workshop, _ ->
        answer {
            putJsonArray("mods") { workshop.shared().forEach { add(describe(workshop, it)) } }
            put("waitingForUser", strings(workshop.proposals.value.map(ModProposal::id)))
            put("notShared", workshop.hidden())
        }
    },
    WorkshopTool(
        "mod_read",
        "The source of one shared mod. Without a range you get the whole file. For a long file ask for the outline first and then read lines.",
        readOnly = true, fields = listOf(
            ID, Field("outline", "boolean", "Only the functions, registrations and TODOs with their lines"),
            Field("from", "integer", "First line, counted from 1"), Field("to", "integer", "Last line")
        )
    ) { workshop, input -> read(workshop.source(input.text("id")), input) },
    WorkshopTool(
        "mod_check",
        "Check source without installing or running it: syntax, header, unknown API names, missing permissions and hosts. " +
            "Pass source, or the id of a shared mod to check what is installed.",
        readOnly = true, fields = listOf(Field("source", STRING), Field("id", STRING))
    ) { workshop, input ->
        val source = input.optional("source") ?: workshop.source(input.optional("id") ?: throw WorkshopArgumentException("source or id is needed"))
        val found = workshop.check(source)
        answer { put("problems", problems(found)) }
    },
    WorkshopTool(
        "mod_write",
        "Install a mod from its complete source, or replace a shared mod that has the same @id. It is checked first and starts at once. " +
            "Shaders are compiled too, their errors are in logs. A new mod, a new permission or a new host waits for the user to approve it on the phone.",
        readOnly = false, replaces = true, fields = listOf(Field("source", STRING, "The whole file, header comment included", required = true))
    ) { workshop, input -> written(workshop, workshop.write(input.text("source"))) },
    WorkshopTool(
        "mod_edit",
        "Replace text in the source of a shared mod and install the result. Use it for changes instead of mod_write. " +
            "Pass old_text and new_text, or edits to change several places at once.",
        readOnly = false, replaces = true, fields = listOf(ID) + CHANGE + Field("edits", "array", "Applied in order, all or nothing", items = CHANGE)
    ) { workshop, input ->
        val changes = input.each("edits").ifEmpty { listOf(input) }
            .map { TextChange(it.text("old_text"), it.text("new_text"), it.flag("replace_all")) }
        written(workshop, workshop.edit(input.text("id"), changes))
    },
    WorkshopTool(
        "mod_undo", "Put back the source a shared mod had before its last update. Calling it twice returns to the newer one.",
        readOnly = false, replaces = true, fields = listOf(ID)
    ) { workshop, input -> written(workshop, workshop.undo(input.text("id"))) }
)

private fun read(source: String, input: WorkshopInput): WorkshopAnswer {
    if (input.flag("outline")) return answer {
        put("lines", source.lines().size)
        putJsonArray("outline") {
            ScriptOutline.of(source).forEach { item ->
                add(buildJsonObject {
                    put("line", item.line)
                    put("kind", item.kind.name.lowercase())
                    put("name", item.name)
                })
            }
        }
    }
    val from = input.number("from")
    val to = input.number("to")
    if (from <= 0 && to <= 0) return WorkshopAnswer(source)
    val lines = source.lines()
    val first = from.coerceAtLeast(1)
    val last = if (to <= 0) lines.size.toLong() else to.coerceAtMost(lines.size.toLong())
    if (first > last) throw WorkshopRefusal("The file has ${lines.size} lines.")
    return WorkshopAnswer(lines.subList(first.toInt() - 1, last.toInt()).joinToString("\n"))
}

private fun written(workshop: ModWorkshop, result: WorkshopWrite): WorkshopAnswer = answer {
    put("status", result.status.name.lowercase())
    put("next", nextStep(result))
    result.mod?.let { put("mod", describe(workshop, it)) }
    put("problems", problems(result.problems))
    if (result.logs.isNotEmpty()) put("logs", logs(result.logs))
}

private fun nextStep(result: WorkshopWrite): String = when (result.status) {
    WorkshopWrite.Status.Rejected -> "Not installed. Fix the errors in problems and write it again."
    WorkshopWrite.Status.Waiting -> "Not installed yet. NeriPlayer on the phone is asking the user to approve it. " +
        "Ask them to open the app and answer, then call mod_list."
    WorkshopWrite.Status.Declined -> "The user declined. Ask them what to change before you try again."
    WorkshopWrite.Status.Unchanged -> "This is already the installed source."
    WorkshopWrite.Status.Installed -> when {
        result.mod?.halt != null -> "Installed, but it stopped with an error. Read the log, fix it and write it again."
        result.mod?.running != true -> "Installed, but the user has turned this mod off. Ask them to turn it on."
        result.logs.any { it.level == 'e' } -> "Installed and running, but there are errors in logs. Fix them before you go on."
        else -> "Installed and running. Try its parts with mod_run, and look at mod_preview if it has looks."
    }
}
