package moe.ouom.neriplayer.mod.store

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import moe.ouom.neriplayer.common.io.writeBytesAtomically
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.StoredCode

/**
 * 模组目录：`index.json` 记录全部模组的状态，每个模组一个子目录存内容、设置和私有数据
 *
 * 所有方法都会读写磁盘，只能在 IO 线程调用
 */
internal open class ModStore(private val root: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val index = File(root, "index.json")

    /** 更新的版本写下、这一版读不懂的模组。不能运行，但要原样留着，换回新版本以后还在 */
    @Volatile
    private var foreign: List<JsonObject> = emptyList()

    /** 索引就在那里，却没读出来。这时写回去会把所有模组都弄丢 */
    @Volatile
    private var unread = false

    fun loadAll(): List<InstalledMod> = try {
        readAll()
    } catch (error: IOException) {
        NPLogger.e(TAG, "mod index could not be read", error)
        emptyList()
    }

    /** 读不出来时抛出，不能当成“一个模组都没有”。一条一条地读，看不懂其中一个不影响其余的 */
    fun readAll(): List<InstalledMod> {
        if (!index.exists()) return emptyList()
        unread = true
        val unknown = ArrayList<JsonObject>()
        val mods = try {
            json.parseToJsonElement(index.readText()).jsonArray.map(JsonElement::jsonObject).mapNotNull { record ->
                read(record).also { if (it == null) unknown += record }
            }
        } catch (error: IllegalArgumentException) {
            NPLogger.e(TAG, "mod index is unreadable, keeping a copy and starting empty", error)
            index.copyTo(File(root, "index.broken.json"), overwrite = true)
            emptyList()
        }
        foreign = unknown
        unread = false
        return mods
    }

    private fun read(record: JsonObject): InstalledMod? = try {
        json.decodeFromJsonElement<InstalledMod>(record).withDeclarer()
    } catch (error: SerializationException) {
        NPLogger.e(TAG, "a mod was written by a newer version, keeping its record", error)
        null
    }

    @Synchronized
    open fun saveAll(mods: List<InstalledMod>) {
        root.mkdirs()
        writeIndex(mods, foreign)
    }

    /** 索引没读出来时，不知道已经装着什么，什么都不能改。下次打开应用会重新读 */
    @Throws(IOException::class)
    fun requireIndex() {
        if (unread && index.exists()) throw IOException("the mod index could not be read, so it is left alone")
    }

    /** 写成功了才换掉记着的那一份，写不进去时下次还能照原样再来 */
    private fun writeIndex(mods: List<InstalledMod>, others: List<JsonObject>) {
        requireIndex()
        val known = mods.mapTo(HashSet(), InstalledMod::id)
        val kept = others.filterNot { idOf(it) in known }
        index.writeTextAtomically(JsonArray(mods.map(json::encodeToJsonElement) + kept).toString())
        foreign = kept
    }

    /** 读不懂的也一起关掉，换回新版本以后不会自己又跑起来。返回关掉了几个 */
    @Synchronized
    fun disableForeign(mods: List<InstalledMod>): Int {
        val enabled = foreign.count { it["enabled"] != JsonPrimitive(false) }
        if (enabled > 0) writeIndex(mods, foreign.map { JsonObject(it + ("enabled" to JsonPrimitive(false))) })
        return enabled
    }

    private fun idOf(record: JsonObject): String? =
        ((record["manifest"] as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull

    /**
     * 换上新内容。[installed] 是现在装着的那一份，没有时为空
     *
     * 内容和索引是两个文件，两次写入之间断电时，索引里记的还是原来那份，所以它要留到索引写好以后。
     * 写好了调用 [ReplacedCode.keep]，没写成调用 [ReplacedCode.restore]
     */
    fun writeCode(id: String, code: ModPackage, installed: StoredCode?): ReplacedCode {
        requireIndex()
        val folder = directory(id).apply { mkdirs() }
        val waiting = installed?.let { File(folder, "$REPLACED.${it.file.extension}").apply { writeBytesAtomically(it.file.readBytes()) } }
        val current = File(folder, "$CURRENT.${StoredCode.extensionOf(code)}")
        current.writeBytesAtomically(StoredCode.bytesOf(code))
        return ReplacedCode(folder, current, waiting)
    }

    class ReplacedCode internal constructor(private val folder: File, private val current: File, private val waiting: File?) {
        /** 更新成功了，换下来的那份从这时起才算“上一版”。挪不动也不要紧，找上一版时会先看它 */
        fun keep() {
            // 从单个脚本换成包以后，原来那种写法的文件就没有用了
            stages(folder, CURRENT).filter { it != current }.forEach(File::delete)
            if (waiting == null) return
            try {
                val earlier = File(folder, "$EARLIER.${waiting.extension}")
                Files.move(waiting.toPath(), earlier.toPath(), StandardCopyOption.REPLACE_EXISTING)
                stages(folder, EARLIER).filter { it != earlier }.forEach(File::delete)
            } catch (error: IOException) {
                NPLogger.w(TAG, "cannot rename the previous code", error)
            }
        }

        fun restore() {
            if (waiting == null || waiting.extension != current.extension) current.delete()
            waiting?.let {
                File(folder, "$CURRENT.${it.extension}").writeBytesAtomically(it.readBytes())
                it.delete()
            }
        }
    }

    /** 索引里记着摘要 [sha256] 的那一份。更新到一半断过电时，装着的可能是刚换下来的那个文件 */
    fun findCode(id: String, sha256: String): StoredCode? = codes(id, CURRENT, REPLACED, EARLIER).firstOrNull { it.isIntact(sha256) }

    /** 装着 [current] 时的上一版 */
    fun earlierCode(id: String, current: String?): StoredCode? = codes(id, REPLACED, EARLIER).firstOrNull { !it.isIntact(current.orEmpty()) }

    /** 坏掉的文件读不出摘要，当作不是它 */
    private fun StoredCode.isIntact(expected: String): Boolean = try {
        sha256 == expected
    } catch (error: IOException) {
        NPLogger.e(TAG, "${file.name} is unreadable", error)
        false
    }

    private fun codes(id: String, vararg stages: String): Sequence<StoredCode> =
        stages.asSequence().flatMap { stages(directory(id), it) }.map(::StoredCode)

    fun deleteCode(id: String) = listOf(CURRENT, REPLACED, EARLIER).flatMap { stages(directory(id), it) }.forEach(File::delete)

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
        const val CURRENT = "mod"

        /** 更新到一半时，换下来的那一份 */
        const val REPLACED = "mod.replaced"

        /** 上一次更新之前的那一份，撤销时用 */
        const val EARLIER = "mod.previous"

        fun stages(folder: File, stage: String): List<File> =
            listOf(StoredCode.SCRIPT, StoredCode.ARCHIVE).map { File(folder, "$stage.$it") }.filter(File::exists)

        const val STAMP = "bundle.txt"
        val safeName = Regex("[a-z0-9][a-z0-9_-]*(\\.[a-z0-9_-]+)+")
    }
}

internal enum class ModFile(val fileName: String) {
    Settings("settings.json"),
    Data("data.json"),

    /** 上次放在首页的几个分区，打开应用时先显示它 */
    HomeSections("home-sections.json"),

    /** 哪些收藏已经和平台对上了，模组读不到 */
    Likes("likes.json"),

    /** 执行轨迹里要留到下次打开的那一部分，模组读不到 */
    Trace("trace.json"),

    /** 接管首页时最后画出来的样子 */
    Home("home.json")
}
