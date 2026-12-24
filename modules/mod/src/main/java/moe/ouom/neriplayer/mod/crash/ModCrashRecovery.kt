package moe.ouom.neriplayer.mod.crash

import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.mod.store.ModStore

/**
 * 应用崩溃以后再打开时，在模组系统启动之前查一次是不是模组弄的
 *
 * 只读写文件，不启动任何模组，安全模式里也能用
 */
internal class ModCrashRecovery(directory: File, private val store: ModStore = ModStore(directory)) {
    private val files = ModCrashFiles(directory)

    /**
     * [report] 为空表示上次没有留下崩溃报告，可能是没有崩溃，也可能是没写成。
     * [crashedAfter] 问系统：应用在这个时间以后崩溃过没有。只有当时用着模组的音效或着色器、又没有报告时才问
     */
    fun settle(report: ModCrashReport?, crashedAfter: (Long) -> Boolean = { false }): ModCrashOutcome {
        val clues = files.clues ?: ModCrashClues()
        val crash = report ?: unreported(clues, crashedAfter) ?: return ModCrashOutcome.None.also { forgetAll() }
        val settled = try {
            judge(crash, clues)
        } catch (error: IOException) {
            NPLogger.e(TAG, "the mods that crashed the app could not be turned off", error)
            return ModCrashOutcome.Open
        }
        // 没有报告时只有这份记录说明崩溃过，留到用户在安全模式里决定照常启动
        if (settled || report != null) forget()
        return if (settled) ModCrashOutcome.Settled else ModCrashOutcome.Open
    }

    /** 用户看过了，以后别的事不能再提到这几个模组 */
    fun forgetSuspects() = remember(null)

    /** 留着的话，以后会算到早就不在运行的模组头上 */
    private fun forget() {
        files.clues = null
    }

    private fun forgetAll() {
        forget()
        forgetSuspects()
    }

    /** 报告没写成时，模组这边在崩溃那一刻记下的、系统记下的都仍然算数。不然可能一直启动、一直崩溃 */
    private fun unreported(clues: ModCrashClues, crashedAfter: (Long) -> Boolean): ModCrashReport? = when {
        clues.message.isNotEmpty() -> ModCrashReport("", ModCrashKind.Kotlin)
        clues.active.isNotEmpty() && crashedAfter(files.writtenAt) -> ModCrashReport("", ModCrashKind.Native)
        else -> null
    }

    private fun judge(report: ModCrashReport, clues: ModCrashClues): Boolean {
        if (report.kind == ModCrashKind.Other) return false
        // 还是同一份报告，已经查过了：要么停在安全模式里又重新打开，要么停用以后没来得及清掉报告应用就没了
        val before = known()?.takeIf { report.name.isNotEmpty() && it.report == report.name }
        if (before != null) return before.guilty != null && store.readAll().any { it.id == before.guilty && it.halt == ModHalt.Crashed }
        val verdict = ModCrashVerdict.of(report, clues)
        val guilty = verdict.guilty?.takeIf { id -> store.readAll().any { it.id == id && it.switchedOn } }
        // 先记下来再停用。空间满了停用不成时，安全模式里还说得出是谁
        remember(ModSuspects(report.name, verdict.suspects + setOfNotNull(verdict.guilty), guilty))
        if (turnOff(setOfNotNull(guilty)) { it.haltedBy(ModHalt.Crashed, report.describe(clues), news = true) } == 0) return false
        // 有报告时先留着，报告真的清掉了才不需要它
        if (report.name.isEmpty()) forgetSuspects()
        return true
    }

    private fun remember(found: ModSuspects?) {
        unsaved = found
        files.suspects = found
        unsaved = null
    }

    private fun known(): ModSuspects? = unsaved ?: files.suspects

    /** [report] 那次崩溃时在场、现在还开着的模组的名字 */
    fun suspects(report: String): List<String> = try {
        val doubted = known()?.takeIf { it.report == report }?.mods.orEmpty()
        if (doubted.isEmpty()) emptyList() else store.readAll().filter { it.id in doubted && it.switchedOn }.map { it.manifest.name }
    } catch (error: IOException) {
        NPLogger.w(TAG, "the mods could not be read", error)
        emptyList()
    }

    /** 用户在安全模式里决定停用它们，和自己在设置里关掉一样。返回停用了几个，一个也没停成时抛出异常 */
    @Throws(IOException::class)
    fun disableSuspects(): Int {
        val count = turnOff(known()?.mods.orEmpty()) { it.copy(enabled = false, defaulted = true) }
        if (count == 0) throw IOException("the list of mods could not be read")
        unsaved = null
        return count
    }

    private fun turnOff(modIds: Set<String>, change: (InstalledMod) -> InstalledMod): Int {
        if (modIds.isEmpty()) return 0
        val mods = store.readAll()
        // 已经关着的不会是它弄的，这时照平时的办法进安全模式，不会一直绕圈
        val found = mods.filter { it.id in modIds && it.switchedOn }.mapTo(LinkedHashSet(), InstalledMod::id)
        if (found.isEmpty()) return 0
        store.saveAll(mods.map { if (it.id in found) change(it) else it })
        NPLogger.w(TAG, "turned off after a crash: $found")
        return found.size
    }

    companion object {
        private const val TAG = "ModCrash"

        /** 空间满了写不进磁盘的那一份。安全模式和这里在同一个进程，它仍然列得出是谁 */
        @Volatile
        private var unsaved: ModSuspects? = null
    }
}
