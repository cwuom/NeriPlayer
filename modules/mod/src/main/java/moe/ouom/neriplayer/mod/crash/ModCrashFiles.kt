package moe.ouom.neriplayer.mod.crash

import java.io.File
import java.io.IOException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 可能和 [report] 那次崩溃有关、又说不准的模组，以及它们当时的版本 */
@Serializable
internal data class ModSuspects(val report: String, val mods: Map<String, String>, val at: Long) {
    /** 更新过、或者用户后来重新打开过的，要从头算起 */
    fun stillDoubted(mod: InstalledMod): Boolean = mods[mod.id] == mod.sha256 && mod.activatedAt <= at
}

/** 模组目录里和崩溃有关的两个文件。读写磁盘 */
internal class ModCrashFiles(directory: File) {
    private val running = File(directory, "running.json")
    private val doubted = File(directory, "suspects.json")

    /** 每次启动读一次就删，留着的话下次崩溃会算到早就不在运行的模组头上 */
    var clues: ModCrashClues?
        get() = read(running, ModCrashClues.serializer())
        set(value) = write(running, ModCrashClues.serializer(), value)

    var suspects: ModSuspects?
        get() = read(doubted, ModSuspects.serializer())
        set(value) = write(doubted, ModSuspects.serializer(), value)

    private fun <T> read(file: File, serializer: KSerializer<T>): T? = try {
        if (file.exists()) json.decodeFromString(serializer, file.readText()) else null
    } catch (error: SerializationException) {
        NPLogger.w(TAG, "${file.name} is unreadable", error)
        null
    } catch (error: IOException) {
        NPLogger.w(TAG, "${file.name} could not be read", error)
        null
    }

    private fun <T> write(file: File, serializer: KSerializer<T>, value: T?) {
        if (value == null) file.delete() else {
            file.parentFile?.mkdirs()
            file.writeTextAtomically(json.encodeToString(serializer, value))
        }
    }

    private companion object {
        const val TAG = "ModCrash"
        val json = Json { ignoreUnknownKeys = true }
    }
}
