package moe.ouom.neriplayer.mod.store

import java.io.File
import java.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger

/**
 * 模组目录：`index.json` 记录全部模组的状态，每个模组一个子目录存脚本、设置和私有数据
 *
 * 所有方法都会读写磁盘，只能在 IO 线程调用
 */
internal class ModStore(private val root: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val index = File(root, "index.json")

    fun loadAll(): List<InstalledMod> = try {
        readAll()
    } catch (error: IOException) {
        NPLogger.e(TAG, "mod index could not be read", error)
        emptyList()
    }

    /** 读不出来时抛出，不能当成“一个模组都没有” */
    fun readAll(): List<InstalledMod> {
        if (!index.exists()) return emptyList()
        return try {
            json.decodeFromString<List<InstalledMod>>(index.readText())
        } catch (error: SerializationException) {
            NPLogger.e(TAG, "mod index is unreadable, keeping a copy and starting empty", error)
            index.copyTo(File(root, "index.broken.json"), overwrite = true)
            emptyList()
        }
    }

    fun saveAll(mods: List<InstalledMod>) {
        root.mkdirs()
        index.writeTextAtomically(json.encodeToString(mods))
    }

    /** 上一份先留着：脚本和索引是两个文件，两次写入之间断电时，索引里记的还是上一份 */
    fun writeScript(id: String, script: String) {
        val target = File(directory(id).apply { mkdirs() }, SCRIPT)
        if (target.exists()) target.copyTo(File(directory(id), PREVIOUS_SCRIPT), overwrite = true)
        target.writeTextAtomically(script)
    }

    fun readScript(id: String): String = File(directory(id), SCRIPT).readText()

    fun readPreviousScript(id: String): String? = File(directory(id), PREVIOUS_SCRIPT).takeIf(File::exists)?.readText()

    fun deleteScript(id: String) {
        File(directory(id), SCRIPT).delete()
        File(directory(id), PREVIOUS_SCRIPT).delete()
    }

    /** 上次同步自带模组时的安装包和语言，没变就不用再读一遍 */
    var bundleStamp: String
        get() = File(root, STAMP).takeIf(File::exists)?.readText().orEmpty()
        set(value) {
            root.mkdirs()
            File(root, STAMP).writeTextAtomically(value)
        }

    fun readObject(id: String, file: ModFile): JsonObject {
        val source = File(directory(id), file.fileName)
        if (!source.exists()) return JsonObject(emptyMap())
        return try {
            json.parseToJsonElement(source.readText()) as? JsonObject ?: JsonObject(emptyMap())
        } catch (error: SerializationException) {
            NPLogger.e(TAG, "${file.fileName} of $id is unreadable", error)
            JsonObject(emptyMap())
        }
    }

    fun writeObject(id: String, file: ModFile, value: Map<String, JsonElement>) {
        File(directory(id).apply { mkdirs() }, file.fileName)
            .writeTextAtomically(json.encodeToString(JsonObject(value)))
    }

    fun delete(id: String) {
        directory(id).deleteRecursively()
    }

    private fun directory(id: String): File {
        // 标识符在解析清单时已经校验过，这里再挡一次，避免索引被改坏后删到别的目录
        require(safeName.matches(id)) { "invalid mod id" }
        return File(root, id)
    }

    private companion object {
        const val TAG = "ModStore"
        const val SCRIPT = "mod.js"
        const val PREVIOUS_SCRIPT = "mod.previous.js"
        const val STAMP = "bundle.txt"
        val safeName = Regex("[a-z0-9][a-z0-9_-]*(\\.[a-z0-9_-]+)+")
    }
}

internal enum class ModFile(val fileName: String) {
    Settings("settings.json"),
    Data("data.json")
}
