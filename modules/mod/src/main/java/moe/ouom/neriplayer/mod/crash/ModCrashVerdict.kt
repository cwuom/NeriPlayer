package moe.ouom.neriplayer.mod.crash

enum class ModCrashKind {
    Kotlin,
    Native,

    /** 没有响应或者说不清楚的，从来不怪模组 */
    Other
}

/** 应用上次出事时写下的报告。[name] 是文件名，[at] 是出事的时刻，[text] 是报告开头的一段 */
class ModCrashReport(internal val name: String, internal val at: Long, internal val kind: ModCrashKind, private val text: String = "") {
    private val native: Boolean get() = kind == ModCrashKind.Native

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
internal data class ModCrashVerdict(val guilty: String? = null, val suspects: Set<String> = emptySet()) {
    companion object {
        /**
         * [trials] 是着色器正在试运行的模组，[doubted] 是不久前那次崩溃的嫌疑者
         *
         * 要同时满足两样才算查清楚：崩溃的地方正是模组的内容在画或在算，而且指得出是哪一个。
         * 只是当时也在屏幕上的，出现多少次都不算
         */
        fun of(report: ModCrashReport, clues: ModCrashClues, trials: Set<String>, doubted: Set<String>): ModCrashVerdict = when (report.kind) {
            ModCrashKind.Kotlin -> inKotlin(clues, doubted)
            ModCrashKind.Native -> inNative(report, clues, trials, doubted)
            ModCrashKind.Other -> ModCrashVerdict()
        }

        private fun inKotlin(clues: ModCrashClues, doubted: Set<String>): ModCrashVerdict {
            val shown = clues.active[ModWork.View].orEmpty()
            return when {
                clues.thrownBy != null -> ModCrashVerdict(clues.thrownBy)
                clues.inView -> weigh(shown, shown, doubted)
                clues.onMain -> ModCrashVerdict(suspects = shown)
                else -> ModCrashVerdict()
            }
        }

        private fun inNative(report: ModCrashReport, clues: ModCrashClues, trials: Set<String>, doubted: Set<String>): ModCrashVerdict {
            val sounding = clues.active[ModWork.Sound].orEmpty()
            return when {
                report.inSound -> weigh(sounding, sounding, doubted)
                // 着色器画过好几秒才算通过。通过了的不一定怪它，显卡驱动自己也会出错，正在试的才最可疑
                report.inDrawing -> weigh(trials, clues.active[ModWork.Shader].orEmpty() + trials, doubted)
                // 着色器在后台的线程里编译，那里还有别的事在做，只能算可疑
                else -> ModCrashVerdict(suspects = trials)
            }
        }

        /** [likely] 只有一个时就是它，否则看 [near] 里有没有唯一一个上次也在的 */
        private fun weigh(likely: Set<String>, near: Set<String>, doubted: Set<String>): ModCrashVerdict {
            val guilty = likely.singleOrNull() ?: (near intersect doubted).singleOrNull()
            return if (guilty != null) ModCrashVerdict(guilty) else ModCrashVerdict(suspects = near)
        }
    }
}
