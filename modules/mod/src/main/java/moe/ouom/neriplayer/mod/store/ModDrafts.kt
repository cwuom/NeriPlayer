package moe.ouom.neriplayer.mod.store

import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger

/** 一个还没安装过的模组，写到一半 */
class ModDraft(val key: String, val source: String)

/**
 * 还没保存的修改，应用被系统关掉以后还能接着写
 *
 * 装好的模组用自己的标识存一份，还没安装的用 [newKey] 各存一份。所有方法都会读写磁盘，只能在 IO 线程调用
 */
class ModDrafts(private val directory: File) {
    fun read(key: String): String? = try {
        file(key).takeIf(File::exists)?.readText()
    } catch (error: IOException) {
        NPLogger.w(TAG, "draft could not be read", error)
        null
    }

    fun write(key: String, source: String) {
        directory.mkdirs()
        file(key).writeTextAtomically(source)
    }

    fun delete(key: String) {
        file(key).delete()
    }

    /** 还没安装的模组，最近改过的在前面 */
    fun unfinished(): List<ModDraft> = directory.listFiles().orEmpty()
        .filter { it.extension == EXTENSION && newName.matches(it.nameWithoutExtension) }
        .sortedByDescending(File::lastModified)
        .mapNotNull { file -> read(file.nameWithoutExtension)?.let { ModDraft(file.nameWithoutExtension, it) } }

    private fun file(key: String): File {
        require(safeName.matches(key)) { "invalid draft key" }
        return File(directory, "$key.$EXTENSION")
    }

    companion object {
        private const val TAG = "ModDrafts"
        private const val EXTENSION = "js"
        private const val NEW = "new-"

        /** 模组的标识至少有一个点，这里没有点，不会重名 */
        private val newName = Regex("$NEW[a-z0-9]+")
        private val safeName = Regex("${newName.pattern}|[a-z0-9][a-z0-9_-]*(\\.[a-z0-9_-]+)+")

        fun newKey(nowMillis: Long): String = NEW + nowMillis.toString(Character.MAX_RADIX)
    }
}
