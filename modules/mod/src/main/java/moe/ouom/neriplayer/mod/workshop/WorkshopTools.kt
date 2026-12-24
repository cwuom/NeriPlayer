package moe.ouom.neriplayer.mod.workshop

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** 把 [ModWorkshop] 变成 MCP 工具。说明用英文写，各家模型读起来最稳 */
class WorkshopTools(private val workshop: ModWorkshop) {
    /** 随时能读的说明和例子 */
    val library: WorkshopLibrary get() = workshop.library

    /** 工具名不认识时返回 null */
    suspend fun call(name: String, arguments: JsonObject): WorkshopAnswer? {
        val tool = TOOLS.firstOrNull { it.name == name } ?: return null
        tool.check(arguments)
        val input = WorkshopInput(arguments)
        return try {
            workshop.whileOpen { tool.run(workshop, input) }.also { note(name, input, it.failed) }
        } catch (error: IOException) {
            note(name, input, failed = true)
            WorkshopAnswer(error.message ?: "failed", failed = true)
        }
    }

    private fun note(name: String, input: WorkshopInput, failed: Boolean) = workshop.record(name, input.mod(), failed)

    companion object {
        /** 连上以后客户端会先把这段交给模型 */
        const val INSTRUCTIONS =
            "NeriPlayer is a music player on the user's phone. The mod_* tools let you write mods for it. A mod is a package of files that import each other: " +
                "mod.js with the header and the registration, lib/ for the work, i18n/ for texts, assets/ for pictures and data. Only a very small mod is one single file. " +
                "Work in this order. 1. Call mod_guide before writing any code: it holds the rules, the steps, common mistakes and the types. " +
                "2. Call mod_api with what you need, to read what an API takes, returns and does not do, with an example that runs. " +
                "3. mod_check the files, then mod_write them. 4. mod_run every part and compare the result with what the user asked for; " +
                "for backgrounds, effects and icons look at mod_preview. 5. Read mod_logs, fix the cause with mod_edit and run it again. Problems and errors name the file and the line. " +
                "Tell the user it is done only after it ran without errors, and say what you could not try. " +
                "A new mod, a new permission or a new host has to be approved by the user on the phone. " +
                "Ask for as few permissions as possible and never put passwords or tokens in the code."

        /** 有源码的请求。编辑器打得开的脚本最多 30 万字，全是中文也只有 90 万字节，剩下的留给转义 */
        const val MAX_REQUEST_BYTES = 2 * 1024 * 1024

        private val TOOLS: List<WorkshopTool> by lazy { knowledgeTools + sourceTools + trialTools }

        val NAMES: List<String> get() = TOOLS.map(WorkshopTool::name)

        /** `tools/list` 里的说明 */
        val DEFINITIONS: JsonArray by lazy { JsonArray(TOOLS.map(WorkshopTool::definition)) }
    }
}
