package moe.ouom.neriplayer.mod.crash

import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.store.EffectLedger
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.mod.store.ModStore

/**
 * 应用崩溃以后再打开时，在模组系统启动之前查一次是不是模组弄的
 *
 * 只读写文件，不启动任何模组，安全模式里也能用
 */
internal class ModCrashRecovery(
    private val directory: File, private val store: ModStore = ModStore(directory), private val now: () -> Long = System::currentTimeMillis
) {
    private val files = ModCrashFiles(directory)

    /** 返回 true 表示已经停用了让应用崩溃的模组，可以照常启动。[report] 为空表示上次没有留下崩溃报告 */
    fun settle(report: ModCrashReport?): Boolean = try {
        val clues = files.clues ?: ModCrashClues()
        val crash = report ?: unreported(clues)
        val settled = crash != null && judge(crash, clues)
        files.clues = null
        settled
    } catch (error: IOException) {
        NPLogger.e(TAG, "the mods that crashed the app could not be turned off", error)
        false
    }

    /** 报告没写成时，模组这边在崩溃那一刻记下的仍然算数 */
    private fun unreported(clues: ModCrashClues): ModCrashReport? =
        if (clues.message.isEmpty()) null else now().let { ModCrashReport("unreported-$it", it, ModCrashKind.Kotlin) }

    private fun judge(report: ModCrashReport, clues: ModCrashClues): Boolean {
        val before = files.suspects
        // 停在安全模式里又重新打开时，还是同一份报告，已经查过了
        if (before?.report == report.name) return false
        val mods = store.readAll()
        val last = before?.takeIf { report.at - it.at in 0..REPEAT_MILLIS }
        val doubted = mods.filter { last?.stillDoubted(it) == true }.mapTo(HashSet(), InstalledMod::id)
        val verdict = ModCrashVerdict.of(report, clues, EffectLedger(File(directory, EFFECTS)).trying(), doubted)
        val named = verdict.suspects + setOfNotNull(verdict.guilty)
        // 先记下来再停用。空间满了停用不成时，安全模式里还说得出是谁
        files.suspects = mods.filter { it.id in named }.associate { it.id to it.sha256 }.takeIf { it.isNotEmpty() }?.let { ModSuspects(report.name, it, report.at) }
        if (turnOff(setOfNotNull(verdict.guilty)) { it.haltedBy(ModHalt.Crashed, report.describe(clues), news = true) } == 0) return false
        files.suspects = null
        return true
    }

    /** [report] 那次崩溃时在场、现在还开着的模组的名字 */
    fun suspects(report: String): List<String> = try {
        val doubted = files.suspects?.takeIf { it.report == report }?.mods?.keys.orEmpty()
        if (doubted.isEmpty()) emptyList() else store.readAll().filter { it.id in doubted && it.switchedOn }.map { it.manifest.name }
    } catch (error: IOException) {
        NPLogger.w(TAG, "the mods could not be read", error)
        emptyList()
    }

    /** 用户在安全模式里决定停用它们，和自己在设置里关掉一样。返回停用了几个，一个也没停成时抛出异常 */
    @Throws(IOException::class)
    fun disableSuspects(): Int = turnOff(files.suspects?.mods?.keys.orEmpty()) { it.copy(enabled = false, defaulted = true) }
        .also { if (it == 0) throw IOException("the list of mods could not be read") }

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
        const val EFFECTS = "effects.json"

        /** 隔得久的两次崩溃多半没有关系 */
        private const val REPEAT_MILLIS = 10L * 60 * 1000
    }
}
