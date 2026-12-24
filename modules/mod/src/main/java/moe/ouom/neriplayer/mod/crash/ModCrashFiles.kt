package moe.ouom.neriplayer.mod.crash

import java.io.File
import java.io.IOException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger

/** 和 [report] 那次崩溃有关的模组。[guilty] 是查清楚了、要停用的那个 */
@Serializable
internal data class ModSuspects(val report: String, val mods: Set<String>, val guilty: String? = null)

/** 模组目录里和崩溃有关的两个文件。读写磁盘 */
internal open class ModCrashFiles(val directory: File) {
    private val running = File(directory, "running.json")
    private val doubted = File(directory, "suspects.json")

    /** 每次启动读一次就删，留着的话下次崩溃会算到早就不在运行的模组头上 */
    open var clues: ModCrashClues?
        get() = read(running, ModCrashClues.serializer())
        set(value) = write(running, ModCrashClues.serializer(), value)

    /** [clues] 是什么时候写下的 */
    val writtenAt: Long get() = running.lastModified()

    var suspects: ModSuspects?
        get() = read(doubted, ModSuspects.serializer())
        set(value) = write(doubted, ModSuspects.serializer(), value)

    private fun <T> read(file: File, serializer: KSerializer<T>): T? = try {
        // 每次启动都要读，坏掉的文件可能很大
        if (file.exists() && file.length() <= MAX_BYTES) json.decodeFromString(serializer, file.readText()) else null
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
        const val MAX_BYTES = 64L * 1024
        val json = Json { ignoreUnknownKeys = true }
    }
}
