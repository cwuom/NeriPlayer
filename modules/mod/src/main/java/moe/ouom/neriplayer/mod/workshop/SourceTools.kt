package moe.ouom.neriplayer.mod.workshop

import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import moe.ouom.neriplayer.mod.authoring.script.ScriptOutline
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.workshop.WorkshopTool.Field

private const val STRING = "string"
private const val FILES =
    "Path to content, for example {\"mod.js\": \"...\", \"lib/api.js\": \"...\", \"i18n/en.json\": \"...\"}. " +
        "A picture or sound is {\"base64\": \"...\"}. null deletes the file. Files of a shared mod that you do not name stay as they are"

/** 一次最多读出这么多字，再长的一段一段读，不然一个文件就占满了对方的记忆 */
private const val MAX_PAGE_CHARS = 60_000
private val ID = Field("id", STRING, "The @id of a shared mod", required = true)
private val FILE = Field("file", STRING, "Path in the package, for example lib/api.js. Without it: mod.js")
private val CHANGE = listOf(
    FILE,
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
        "One file of a shared mod, mod.js if you name none. mod_files lists the others. Long files come in parts: the last line says where to read on. " +
            "For an overview ask for the outline, without file it covers every script of the mod.",
        readOnly = true, fields = listOf(
            ID, FILE, Field("outline", "boolean", "Only the functions, registrations and TODOs with their lines"),
            Field("from", "integer", "First line, counted from 1"), Field("to", "integer", "Last line")
        )
    ) { workshop, input -> read(workshop.code(input.text("id")), input) },
    WorkshopTool(
        "mod_files",
        "The files of one shared mod with their size in bytes. mod.js is where it starts, lib/ holds code, assets/ pictures and data, i18n/ the texts per language.",
        readOnly = true, fields = listOf(ID)
    ) { workshop, input ->
        val code = workshop.code(input.text("id"))
        answer {
            put("package", code.isPackage)
            putJsonArray("files") {
                code.sizes.forEach { (path, size) -> addJsonObject { put("path", path); put("bytes", size) } }
            }
        }
    },
    WorkshopTool(
        "mod_check",
        "Check a mod without installing or running it: syntax of every file, header, imports of files or names that do not exist, unknown API names, " +
            "missing texts, permissions and hosts. Each problem names file and line. Pass files (or source for a mod of one file) as for mod_write, " +
            "or only the id of a shared mod to check what is installed.",
        readOnly = true, fields = listOf(Field("files", "object", FILES), Field("source", STRING), Field("id", STRING))
    ) { workshop, input ->
        val handed = input.handedIn() ?: HandedIn(input.optional("id") ?: throw WorkshopArgumentException("files, source or id is needed"), emptyMap())
        val found = workshop.check(handed)
        answer { put("problems", problems(found)) }
    },
    WorkshopTool(
        "mod_write",
        "Install a mod, or write files of a shared mod. Pass files: a package with mod.js for the header and the registration, lib/ for the work, " +
            "i18n/ for texts and .agsl files for shaders is the recommended form. Pass source only for a small mod of one file. " +
            "It is checked first and starts at once. Shaders are compiled too, their errors are in logs. " +
            "A new mod, a new permission or a new host waits for the user to approve it on the phone; until then send all files again.",
        readOnly = false, replaces = true, fields = listOf(
            Field("files", "object", FILES), Field("source", STRING, "A mod of one file, header comment included. In a package it replaces mod.js"),
            Field("id", STRING, "The shared mod to change, when mod.js is not among files")
        )
    ) { workshop, input -> written(workshop, workshop.write(input.handedIn() ?: throw WorkshopArgumentException("files or source is needed"))) },
    WorkshopTool(
        "mod_edit",
        "Replace text in the files of a shared mod and install the result. Use it for changes instead of mod_write. " +
            "Pass file, old_text and new_text, or edits to change several places and files at once.",
        readOnly = false, replaces = true, fields = listOf(ID) + CHANGE + Field("edits", "array", "Applied in order, all or nothing", items = CHANGE)
    ) { workshop, input ->
        val changes = input.each("edits").ifEmpty { listOf(input) }
            .map { TextChange(PackPaths.clean(it.optional("file") ?: PackPaths.ENTRY), it.text("old_text"), it.text("new_text"), it.flag("replace_all")) }
        written(workshop, workshop.edit(input.text("id"), changes))
    },
    WorkshopTool(
        "mod_rename_file",
        "Rename or move one file of a shared mod and install the result. The imports that point to it are rewritten, and so are the paths of pictures and data.",
        readOnly = false, replaces = true, fields = listOf(ID, Field("from", STRING, required = true), Field("to", STRING, "The new path, for example lib/api.js", required = true))
    ) { workshop, input -> written(workshop, workshop.rename(input.text("id"), PackPaths.clean(input.text("from")), PackPaths.clean(input.text("to")))) },
    WorkshopTool(
        "mod_delete_file", "Delete one file of a shared mod and install the result. It is refused while another file still imports it.",
        readOnly = false, replaces = true, fields = listOf(ID, Field("file", STRING, "Path in the package", required = true))
    ) { workshop, input -> written(workshop, workshop.delete(input.text("id"), PackPaths.clean(input.text("file")))) },
    WorkshopTool(
        "mod_undo", "Put back all files a shared mod had before its last update. Calling it twice returns to the newer ones.",
        readOnly = false, replaces = true, fields = listOf(ID)
    ) { workshop, input -> written(workshop, workshop.undo(input.text("id"))) }
)

private fun read(code: ModPackage, input: WorkshopInput): WorkshopAnswer {
    val file = input.optional("file")?.let(PackPaths::clean)
    if (input.flag("outline")) return outline(code, file)
    return page(readable(code, file ?: PackPaths.ENTRY).lines(), input.number("from"), input.number("to"))
}

private fun readable(code: ModPackage, path: String): String {
    val size = code.sizes[path] ?: throw missing(path, code.sizes.keys)
    if (ModCode.isBinary(path)) throw WorkshopRefusal("$path is not text ($size bytes).")
    return code.text(path).orEmpty()
}

/** 不说看哪个文件时，包里的每个脚本都列出来 */
private fun outline(code: ModPackage, file: String?): WorkshopAnswer {
    val texts = (if (file == null) code.sizes.keys.filter(PackPaths::isScript) else listOf(file)).associateWith { readable(code, it) }
    return answer {
        put("lines", texts.values.sumOf { it.lines().size })
        putJsonArray("outline") {
            for ((path, text) in texts) for (item in ScriptOutline.of(text)) addJsonObject {
                if (code.isPackage) put("file", path)
                put("line", item.line)
                put("kind", item.kind.name.lowercase())
                put("name", item.name)
            }
        }
    }
}

/** 从 [from] 读到 [to]，都从 1 开始，不大于 0 时不限。太长时只给前面一段，最后说明从哪里接着读 */
private fun page(lines: List<String>, from: Long, to: Long): WorkshopAnswer {
    val first = from.coerceAtLeast(1)
    val last = if (to <= 0) lines.size.toLong() else to.coerceAtMost(lines.size.toLong())
    if (first > last) throw WorkshopRefusal("The file has ${lines.size} lines.")
    val wanted = lines.subList(first.toInt() - 1, last.toInt())
    var room = MAX_PAGE_CHARS
    // 单独一行就超过上限的也要给出来，不然永远读不过去
    val shown = wanted.takeWhile { line -> (room == MAX_PAGE_CHARS || room > line.length).also { room -= line.length + 1 } }
    val text = shown.joinToString("\n") { if (it.length > MAX_PAGE_CHARS) it.take(MAX_PAGE_CHARS) + "…" else it }
    if (shown.size == wanted.size) return WorkshopAnswer(text)
    val next = first + shown.size
    return WorkshopAnswer("$text\n[Lines $first to ${next - 1} of ${lines.size}. Not part of the file. Read on with \"from\": $next]")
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
    WorkshopWrite.Status.Unchanged -> "These are already the installed files."
    WorkshopWrite.Status.Installed -> when {
        result.mod?.halt != null -> "Installed, but it stopped with an error. Read the log, fix it and write it again."
        result.mod?.running != true -> "Installed, but the user has turned this mod off. Ask them to turn it on."
        result.logs.any { it.level == 'e' } -> "Installed and running, but there are errors in logs. Fix them before you go on."
        else -> "Installed and running. Try its parts with mod_run, and look at mod_preview if it has looks."
    }
}
