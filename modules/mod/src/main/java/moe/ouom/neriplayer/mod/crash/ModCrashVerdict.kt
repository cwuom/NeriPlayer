package moe.ouom.neriplayer.mod.crash

/** 应用上次崩溃时写下的报告。[name] 是文件名，[native] 表示是原生代码崩溃，[text] 是报告开头的一段 */
class ModCrashReport(internal val name: String, private val native: Boolean, private val text: String) {
    /** 模组的效果链正在处理声音，这一行由原生的崩溃处理器写 */
    internal val inSound: Boolean get() = native && SOUND_LINE in text

    /** 着色器在系统的这个线程上画 */
    internal val inDrawing: Boolean get() = native && line("Thread: ") == "RenderThread"

    internal fun describe(clues: ModCrashClues): String = when {
        !native -> clues.message
        inSound -> "${line("Signal: ") ?: "native crash"} in its sound effects"
        else -> "${line("Signal: ") ?: "native crash"} while its effect was shown"
    }

    private fun line(name: String): String? = text.lineSequence().firstOrNull { it.startsWith(name) }?.removePrefix(name)?.trim()

    private companion object {
        const val SOUND_LINE = "Mod work: sound effects"
    }
}

/** [guilty] 是查清楚了的，直接停用。[suspects] 只是当时正好在起作用，交给用户决定 */
internal data class ModCrashVerdict(val guilty: Set<String> = emptySet(), val suspects: Set<String> = emptySet()) {
    companion object {
        /**
         * [trials] 是着色器正在试运行的模组，[doubted] 是不久前那次崩溃的嫌疑者
         *
         * 只有指得出是哪一个时才算查清楚。连着两次崩溃都有它在场，也算
         */
        fun of(report: ModCrashReport, clues: ModCrashClues, trials: Set<String>, doubted: Set<String>): ModCrashVerdict {
            clues.thrownBy?.let { return ModCrashVerdict(setOf(it)) }
            if (report.inDrawing && trials.isNotEmpty()) return ModCrashVerdict(trials)
            val near = near(report, clues)
            // 着色器画过好几秒才算通过，之后才崩的不一定怪它，显卡驱动自己也会出错
            if (near.size == 1 && !report.inDrawing && (report.inSound || clues.inView)) return ModCrashVerdict(near)
            val again = near intersect doubted
            return if (again.isNotEmpty()) ModCrashVerdict(again) else ModCrashVerdict(suspects = near)
        }

        private fun near(report: ModCrashReport, clues: ModCrashClues): Set<String> = when {
            report.inSound -> clues.active[ModWork.Sound]
            report.inDrawing -> clues.active[ModWork.Shader]
            clues.inView || clues.onMain -> clues.active[ModWork.View]
            else -> null
        }.orEmpty()
    }
}
