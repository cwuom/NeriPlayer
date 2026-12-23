package moe.ouom.neriplayer.mod.crash

enum class ModCrashKind {
    Kotlin,
    Native,

    /** 没有响应或者说不清楚的，从来不怪模组 */
    Other
}

/** 查过上次崩溃以后，这次该怎么启动 */
enum class ModCrashOutcome {
    /** 没有崩溃过 */
    None,

    /** 弄崩应用的模组已经停用，可以照常启动 */
    Settled,

    /** 崩溃过，也没有停用谁，要先问用户。没有崩溃报告时也一样，否则可能一直启动、一直崩溃 */
    Open
}

/** 应用上次出事时写下的报告。[name] 是文件名，报告没写成时为空，[text] 是报告开头的一段 */
class ModCrashReport(internal val name: String, internal val kind: ModCrashKind, private val text: String = "") {
    private val native: Boolean get() = kind == ModCrashKind.Native

    /** 模组的效果链正在处理声音，这一行由原生的崩溃处理器写 */
    internal val inSound: Boolean get() = native && SOUND_LINE in text

    /** 着色器在系统的这个线程上画 */
    internal val inDrawing: Boolean get() = native && line("Thread: ") == "RenderThread"

    /** 内存用完时，正好轮到谁谁就出错，不一定是它占的 */
    internal val outOfMemory: Boolean get() = native && "bad_alloc" in line("Reason: ").orEmpty()

    /** 系统说是原生代码崩溃的，应用自己的报告却没写成，不知道当时在做什么 */
    internal val blank: Boolean get() = native && text.isEmpty()

    /** 着色器在应用的后台线程里编译，那里还有很多别的事在做 */
    internal val inBackground: Boolean get() = native && line("Thread: ").orEmpty().startsWith("DefaultDispatch")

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
         * [trials] 是着色器正在试运行的模组
         *
         * 只有直接的证据才算查清楚：异常从它的内容里抛出来，或者出错的那种工作这次运行期间只有它一个在做。
         * 当时也在屏幕上、连着几次都在场，这些都只是可疑，出现多少次都不停用
         */
        fun of(report: ModCrashReport, clues: ModCrashClues, trials: Set<String>): ModCrashVerdict = when (report.kind) {
            ModCrashKind.Kotlin -> if (clues.thrownBy != null) ModCrashVerdict(clues.thrownBy) else ModCrashVerdict(suspects = clues.shownOnMain)
            ModCrashKind.Native -> if (report.outOfMemory) ModCrashVerdict() else inNative(report, clues, trials)
            ModCrashKind.Other -> ModCrashVerdict()
        }

        private fun inNative(report: ModCrashReport, clues: ModCrashClues, trials: Set<String>): ModCrashVerdict {
            val compiling = clues.active[ModWork.Compile].orEmpty()
            val drawing = clues.active[ModWork.Shader].orEmpty() + compiling + trials
            return when {
                report.inSound -> clues.active[ModWork.Sound].orEmpty().let { pin(it, near = it) }
                // 着色器画过好几秒才算通过。通过了的不一定怪它，显卡驱动自己也会出错。
                // 试运行的记录可能是更早留下的，也可能那一个还在编译、画着的是同一个模组的另一个，所以还要当时真的在画它
                report.inDrawing -> pin(trials.intersect(clues.active[ModWork.Shader].orEmpty()) - compiling, near = drawing)
                report.inBackground -> ModCrashVerdict(suspects = drawing)
                report.blank -> ModCrashVerdict(suspects = drawing + clues.active[ModWork.Sound].orEmpty())
                else -> ModCrashVerdict()
            }
        }

        /** 做这件事的 [near] 只有一个，而且它就在 [likely] 里，才说得准 */
        private fun pin(likely: Set<String>, near: Set<String>): ModCrashVerdict =
            near.singleOrNull()?.takeIf(likely::contains)?.let { ModCrashVerdict(it) } ?: ModCrashVerdict(suspects = near)
    }
}
