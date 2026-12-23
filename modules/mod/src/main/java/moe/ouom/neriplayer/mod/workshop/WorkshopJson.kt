package moe.ouom.neriplayer.mod.workshop

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.runtime.ModLogLine
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.trace.TraceEntry

private const val MAX_LOG_LINES = 100
private const val MAX_TRACE_ENTRIES = 100

internal fun answer(failed: Boolean = false, build: JsonObjectBuilder.() -> Unit): WorkshopAnswer =
    buildJsonObject(build).let { WorkshopAnswer(it.toString(), it, failed) }

internal fun strings(values: Collection<String>) = JsonArray(values.map(::JsonPrimitive))

/** 一个模组现在的样子：开没开、能试哪些部分、登记了什么、缺了哪些权限 */
internal fun describe(workshop: ModWorkshop, mod: InstalledMod): JsonObject = buildJsonObject {
    put("id", mod.id)
    put("name", mod.manifest.name)
    put("version", mod.manifest.version)
    if (mod.isPackage) put("files", mod.files.size)
    put("running", mod.running)
    mod.halt?.let { put("stoppedBecause", mod.haltMessage) }
    put("parts", strings(workshop.bench.parts(mod)))
    put("looks", strings(looks(mod.contributions)))
    entries(mod.contributions).takeIf { it.isNotEmpty() }?.let { put("pageEntries", strings(it)) }
    val (granted, denied) = mod.manifest.permissions.partition { id -> ModPermission.find(id)?.let(mod::isGranted) == true }
    put("grantedPermissions", strings(granted))
    put("deniedPermissions", strings(denied))
    if (mod.manifest.networkHosts.isNotEmpty()) put("hosts", strings(mod.manifest.networkHosts))
    if (mod.manifest.settings.isNotEmpty()) put("settings", strings(mod.manifest.settings.map(ModSetting::key)))
    if (mod.contributions.source?.login != null) put("signedIn", mod.accountName != null)
}

private fun looks(declared: ModContributions): List<String> = with(declared.ui) {
    listOfNotNull("background".takeIf { background != null }, "theme".takeIf { theme != null }, "cover motion".takeIf { coverMotion != null }) +
        effects.map { (id, effect) -> "effect $id on ${effect.slot}" } + icons.keys.map { "icon $it" } +
        texts.keys.map { "text $it" } + schedule.map { look -> "schedule " + look.dates.joinToString { if (it.from == it.to) it.from else "${it.from}..${it.to}" } }
}

/** 用户从哪里能打开它的页面 */
private fun entries(declared: ModContributions): List<String> =
    declared.buttons.map { button -> "button ${button.id} in ${button.place}" + button.page?.let { " opens page ${it.page}" }.orEmpty() } +
        declared.tabs.map { "tab ${it.id} in ${it.place} shows page ${it.page.page}" }

internal fun problems(found: List<ScriptProblem>): JsonArray = buildJsonArray {
    found.forEach { problem ->
        add(buildJsonObject {
            put("severity", problem.kind.severity.name.lowercase())
            put("file", problem.file)
            put("line", problem.line)
            put("message", message(problem))
        })
    }
}

private fun message(problem: ScriptProblem): String = when (problem.kind) {
    ScriptProblemKind.WidePunctuation -> "Chinese punctuation \"${problem.detail}\" is used as code"
    ScriptProblemKind.Syntax -> problem.detail
    ScriptProblemKind.Manifest -> "The header is not valid: ${problem.manifest?.message ?: problem.detail}" + when (problem.manifest?.problem) {
        ManifestProblem.InvalidSetting -> ". Write each setting as JSON on one line, see mod_api \"@setting\": " +
            "@setting {\"key\": \"speed\", \"type\": \"slider\", \"title\": \"Speed\", \"min\": 0, \"max\": 2, \"default\": 1}"
        else -> ""
    }
    ScriptProblemKind.UnknownCall -> "${problem.detail} does not exist" + problem.fix?.let { ", did you mean ${it.text}?" }.orEmpty()
    ScriptProblemKind.MissingFile -> "There is no file \"${problem.detail}\" in this mod" + problem.fix?.let { ", did you mean \"${it.text}\"?" }.orEmpty()
    ScriptProblemKind.NotImportable -> "\"${problem.detail}\" cannot be imported, read it with neri.assets"
    ScriptProblemKind.MissingExport -> "The imported file does not export \"${problem.detail}\"" + problem.fix?.let { ", did you mean ${it.text}?" }.orEmpty()
    ScriptProblemKind.UnknownText -> "No file in i18n/ has the key \"${problem.detail}\""
    ScriptProblemKind.MissingPermission -> "The code needs \"@permission ${problem.detail}\" in the header"
    ScriptProblemKind.MissingHost -> "Add the host ${problem.detail} to \"@permission network\""
    ScriptProblemKind.UndeclaredSetting -> "The setting \"${problem.detail}\" has no @setting line in the header"
    ScriptProblemKind.UnknownTag -> "Unknown tag @${problem.detail}" + problem.fix?.let { ", did you mean @${it.text}?" }.orEmpty()
    ScriptProblemKind.UnusedPermission -> "The permission ${problem.detail} is not used, remove it"
}

internal fun logs(lines: List<ModLogLine>): JsonArray = buildJsonArray {
    lines.takeLast(MAX_LOG_LINES).forEach { line ->
        add(buildJsonObject {
            put("sequence", line.sequence)
            put("level", if (line.level == 'e') "error" else if (line.level == 'w') "warning" else "info")
            put("message", line.message)
        })
    }
}

internal fun trace(entries: List<TraceEntry>): JsonArray = buildJsonArray {
    entries.take(MAX_TRACE_ENTRIES).forEach { entry ->
        add(buildJsonObject {
            put("until", entry.until)
            put("kind", entry.kind.name.lowercase())
            put("name", entry.name)
            put("result", entry.result.name.lowercase())
            entry.problem?.let { put("problem", it.removePrefix("@")) }
            listOf("subject" to entry.subject, "platform" to entry.place, "permission" to entry.permission, "during" to entry.cause)
                .forEach { (name, value) -> value?.let { put(name, it) } }
            if (entry.items > 0) put("songs", entry.items)
            entry.on?.let { put("on", it) }
            if (entry.count > 1) put("count", entry.count)
            if (entry.micros > 0) put("totalMillis", entry.micros / 1_000f)
        })
    }
}
