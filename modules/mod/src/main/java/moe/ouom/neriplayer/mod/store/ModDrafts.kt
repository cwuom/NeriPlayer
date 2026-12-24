package moe.ouom.neriplayer.mod.store

import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.common.io.writeBytesAtomically
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingChanges
import moe.ouom.neriplayer.mod.pack.WorkingFile

/** 一个还没安装过的模组，写到一半。[source] 是它的入口脚本 */
class ModDraft(val key: String, val source: String)

/**
 * 还没保存的修改，应用被系统关掉以后还能接着写
 *
 * 装好的模组用自己的标识存一份，还没安装的用 [newKey] 各存一份。单个脚本存成一个文件；
 * 几个文件的存成一个文件夹，只放改过的那些，名字是内容的摘要，哪个路径用哪一份写在表里。
 * 表最后写，旧内容等新表写好才删，写到一半被关掉时上一份草稿还在。所有方法都会读写磁盘，只能在 IO 线程调用
 */
class ModDrafts(private val directory: File, private val maxBytes: Long = MAX_BYTES) {
    /** 单个脚本的草稿 */
    fun read(key: String): String? = try {
        script(key).takeIf(File::exists)?.readText()
    } catch (error: IOException) {
        NPLogger.w(TAG, "draft could not be read", error)
        null
    }

    fun write(key: String, source: String) {
        directory.mkdirs()
        script(key).writeTextAtomically(source)
        deleteFolder(key)
    }

    /** 没有草稿，或者草稿已经读不出来时为空 */
    fun open(key: String): WorkingChanges? {
        val index = readIndex(key)
        return if (index != null) WorkingChanges(true, index.files.mapNotNull { (path, name) -> load(key, name)?.let { path to it } }.toMap(), index.removed)
        else read(key)?.let { WorkingChanges(false, mapOf(PackPaths.ENTRY to WorkingFile(it))) }
    }

    /** 一处也没改时删掉草稿 */
    fun write(key: String, changes: WorkingChanges) {
        val entry = changes.files[PackPaths.ENTRY]
        when {
            changes.isPackage -> writeFolder(key, changes)
            entry == null -> delete(key)
            else -> write(key, entry.text)
        }
    }

    fun delete(key: String) {
        script(key).delete()
        deleteFolder(key)
    }

    /** 还没安装的模组，最近改过的在前面 */
    fun unfinished(): List<ModDraft> = directory.listFiles().orEmpty()
        .map { it.name.removeSuffix(EXTENSION).removeSuffix(FOLDER) }.distinct().filter(newName::matches)
        .sortedByDescending { maxOf(script(it).lastModified(), index(it).lastModified()) }
        .mapNotNull { key -> entryOf(key)?.let { ModDraft(key, it) } }

    private fun entryOf(key: String): String? {
        val index = readIndex(key) ?: return read(key)
        return index.files[PackPaths.ENTRY]?.let { load(key, it) }?.text
    }

    // ---------- 几个文件的草稿 ----------

    private class Index(val files: Map<String, String>, val removed: Set<String>)

    private fun writeFolder(key: String, changes: WorkingChanges) {
        val folder = folder(key)
        val wanted = changes.files.values.associateBy(WorkingFile::sha256)
        val missing = wanted.filterKeys { !File(folder, it).exists() }
        if (used() + missing.values.sumOf(WorkingFile::size) > maxBytes) throw IOException("the drafts take too much space")
        folder.mkdirs()
        missing.forEach { (name, file) -> File(folder, name).writeBytesAtomically(file.bytes) }
        val lines = changes.files.map { (path, file) -> "$KEEP${file.sha256} $path" } + changes.removed.map { REMOVE + it }
        index(key).writeTextAtomically((listOf(FORMAT) + lines).joinToString("\n"))
        script(key).delete()
        folder.listFiles().orEmpty().filter { it.name != INDEX && it.name !in wanted }.forEach(File::delete)
    }

    /** 两种形式都在，是换形式时没收拾完就被关掉了，后写的那份才是最新的 */
    private fun readIndex(key: String): Index? {
        val file = index(key).takeIf { it.exists() && it.lastModified() >= script(key).lastModified() } ?: return null
        val lines = try {
            file.readLines()
        } catch (error: IOException) {
            NPLogger.w(TAG, "draft could not be read", error)
            return null
        }
        if (lines.firstOrNull() != FORMAT) return null
        val files = lines.mapNotNull { line -> kept.matchEntire(line)?.destructured?.let { (name, path) -> path to name } }
        val removed = lines.filter { it.startsWith(REMOVE) }.map { it.removePrefix(REMOVE) }
        return Index(files.filter { PackPaths.problemOf(it.first) == null }.toMap(), removed.toSet())
    }

    /** 坏掉的那一个不要了，别的照样接着写 */
    private fun load(key: String, name: String): WorkingFile? = try {
        WorkingFile(File(folder(key), name).readBytes()).takeIf { it.sha256 == name }
    } catch (error: IOException) {
        NPLogger.w(TAG, "a file of a draft could not be read", error)
        null
    }

    /** 先删表：删到一半被关掉时，剩下的内容不会被当成草稿 */
    private fun deleteFolder(key: String) {
        index(key).delete()
        folder(key).deleteRecursively()
    }

    private fun used(): Long = directory.walk().filter(File::isFile).sumOf(File::length)

    private fun checked(key: String): String = key.also { require(safeName.matches(it)) { "invalid draft key" } }

    private fun script(key: String) = File(directory, checked(key) + EXTENSION)

    private fun folder(key: String) = File(directory, checked(key) + FOLDER)

    private fun index(key: String) = File(folder(key), INDEX)

    companion object {
        /** 只有图片和声音才会这么大，写到这里还没有装上的多半已经忘了 */
        const val MAX_BYTES = 96L * 1024 * 1024
        private const val TAG = "ModDrafts"
        private const val EXTENSION = ".js"

        /** 标识可以叫 `a.js`，不加后缀会和 `a` 的脚本重名 */
        private const val FOLDER = ".pack"
        private const val INDEX = "index"
        private const val FORMAT = "neri-draft 1"
        private const val KEEP = "+ "
        private const val REMOVE = "- "
        private const val NEW = "new-"

        /** 模组的标识至少有一个点，这里没有点，不会重名 */
        private val newName = Regex("$NEW[a-z0-9]+")
        private val safeName = Regex("${newName.pattern}|[a-z0-9][a-z0-9_-]*(\\.[a-z0-9_-]+)+")
        private val kept = Regex("""\+ ([0-9a-f]{64}) (.+)""")

        fun newKey(nowMillis: Long): String = NEW + nowMillis.toString(Character.MAX_RADIX)
    }
}
