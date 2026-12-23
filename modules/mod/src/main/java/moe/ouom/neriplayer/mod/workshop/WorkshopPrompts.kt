package moe.ouom.neriplayer.mod.workshop

/** 用户在 AI 工具里能直接选用的一句话。[arguments] 是要他填的内容 */
class WorkshopPrompt internal constructor(
    val name: String, val about: String, val arguments: List<Argument>, private val text: (Map<String, String>) -> String
) {
    class Argument internal constructor(val name: String, val about: String, val required: Boolean = true)

    /** 必填的没有填时说明缺了哪一项 */
    fun fill(values: Map<String, String>): String {
        val missing = arguments.firstOrNull { it.required && values[it.name].isNullOrBlank() }
        if (missing != null) throw WorkshopArgumentException("${missing.name} is required")
        return text(arguments.associate { it.name to values[it.name].orEmpty().trim() })
    }

    companion object {
        private const val BEFORE = "Read mod_guide first and follow its steps. "
        private const val AFTER = " Run every part you touched, look at mod_preview if anything visible changed, fix what the log reports, " +
            "and then tell me in my language what it does, which permissions it asks for, and what you could not try."
        private val id = Argument("id", "The @id of the mod, see mod_list")

        val ALL = listOf(
            WorkshopPrompt("write_mod", "Write a new mod for NeriPlayer", listOf(Argument("goal", "What the mod should do"))) {
                "Write a NeriPlayer mod: ${it["goal"]}\n\n$BEFORE$AFTER"
            },
            WorkshopPrompt("change_mod", "Change a mod you shared", listOf(id, Argument("change", "What should be different"))) {
                "Change the NeriPlayer mod ${it["id"]}: ${it["change"]}\n\n${BEFORE}Keep everything else as it is.$AFTER"
            },
            WorkshopPrompt(
                "fix_mod", "Find out why a mod does not work and repair it",
                listOf(id, Argument("problem", "What goes wrong", required = false))
            ) {
                val problem = it["problem"].orEmpty().ifEmpty { "Find out what goes wrong." }
                "The NeriPlayer mod ${it["id"]} does not work. $problem\n\n${BEFORE}Read its source and mod_logs, run its parts to see the " +
                    "failure yourself, and repair the cause instead of hiding the error.$AFTER"
            },
            WorkshopPrompt("review_mod", "Check a mod for mistakes, waste and needless permissions", listOf(id)) {
                "Review the NeriPlayer mod ${it["id"]}.\n\n${BEFORE}Go through its common mistakes and its checklist, run every part, and list " +
                    "what is wrong, slow or not needed, with line numbers. Do not change anything until I agree."
            }
        )
    }
}
