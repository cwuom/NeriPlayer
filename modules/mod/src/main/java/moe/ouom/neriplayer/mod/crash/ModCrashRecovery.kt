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
internal class ModCrashRecovery(private val directory: File, private val now: () -> Long = System::currentTimeMillis) {
    private val files = ModCrashFiles(directory)

    /** 返回 true 表示已经停用了让应用崩溃的模组，可以照常启动。[report] 为空表示上次没有崩溃 */
    fun settle(report: ModCrashReport?): Boolean {
        val clues = if (report == null) null else files.clues
        files.clues = null
        val last = if (report == null) null else files.suspects
        // 停在安全模式里又重新打开时，还是同一份报告，已经查过了
        if (report == null || last?.report == report.name) return false
        val doubted = last?.takeIf { now() - it.at in 0..REPEAT_MILLIS }?.modIds.orEmpty()
        val seen = clues ?: ModCrashClues()
        val verdict = ModCrashVerdict.of(report, seen, EffectLedger(File(directory, EFFECTS)).trying(), doubted)
        return try {
            files.suspects = verdict.suspects.takeIf { it.isNotEmpty() }?.let { ModSuspects(report.name, it, now()) }
            turnOff(verdict.guilty) { it.haltedBy(ModHalt.Crashed, report.describe(seen), news = true) }
        } catch (error: IOException) {
            NPLogger.e(TAG, "the mods that crashed the app could not be turned off", error)
            false
        }
    }

    /** [report] 那次崩溃时在场、现在还开着的模组的名字 */
    fun suspects(report: String): List<String> = try {
        val doubted = files.suspects?.takeIf { it.report == report }?.modIds.orEmpty()
        if (doubted.isEmpty()) emptyList() else ModStore(directory).readAll().filter { it.id in doubted && it.switchedOn }.map { it.manifest.name }
    } catch (error: IOException) {
        NPLogger.w(TAG, "the mods could not be read", error)
        emptyList()
    }

    /** 用户在安全模式里决定停用它们，和自己在设置里关掉一样 */
    @Throws(IOException::class)
    fun disableSuspects(): Boolean = turnOff(files.suspects?.modIds.orEmpty()) { it.copy(enabled = false, defaulted = true) }

    private fun turnOff(modIds: Set<String>, change: (InstalledMod) -> InstalledMod): Boolean {
        if (modIds.isEmpty()) return false
        val store = ModStore(directory)
        val mods = store.readAll()
        // 已经关着的不会是它弄的，这时照平时的办法进安全模式，不会一直绕圈
        val found = mods.filter { it.id in modIds && it.switchedOn }.mapTo(LinkedHashSet(), InstalledMod::id)
        if (found.isEmpty()) return false
        store.saveAll(mods.map { if (it.id in found) change(it) else it })
        NPLogger.w(TAG, "turned off after a crash: $found")
        return true
    }

    companion object {
        private const val TAG = "ModCrash"
        const val EFFECTS = "effects.json"

        /** 隔得久的两次崩溃多半没有关系 */
        private const val REPEAT_MILLIS = 10L * 60 * 1000
    }
}
