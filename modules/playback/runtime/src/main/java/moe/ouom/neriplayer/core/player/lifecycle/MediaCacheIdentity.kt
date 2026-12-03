@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.nio.file.Files
import moe.ouom.neriplayer.common.logging.NPLogger

private val mediaCacheUidName = Regex("[0-9a-f]+\\.uid")

internal fun restoreMediaCacheIdentity(directory: File) {
    if (Files.isSymbolicLink(directory.toPath())) throw IOException("media cache directory is a symbolic link")
    if (!directory.exists()) return
    if (!directory.isDirectory) throw IOException("media cache path is not a directory")
    val entries = directory.listFiles() ?: throw IOException("media cache directory is unreadable")
    val identities = entries.filter { it.name.endsWith(".uid") }
    if (identities.isNotEmpty()) {
        val identity = identities.singleOrNull()
        if (identity == null || !identity.isFile || Files.isSymbolicLink(identity.toPath()) ||
            !mediaCacheUidName.matches(identity.name) || identity.name.removeSuffix(".uid").toLongOrNull(16) == null
        ) throw IOException("media cache identity is ambiguous")
        return
    }
    val identity = AtomicFile(File(directory.parentFile, "${directory.name}.identity"))
    val previous = runCatching { identity.readFully().toString(Charsets.UTF_8).trim() }.getOrNull()
    if (previous != null && mediaCacheUidName.matches(previous)) {
        if (!File(directory, previous).createNewFile()) throw IOException("media cache identity could not be restored")
    } else if (entries.isNotEmpty()) {
        // 不让 SimpleCache 在 UID 未知时把仍有价值的旧 span 当作孤儿文件删除
        throw IOException("media cache identity is missing; existing data has been preserved")
    }
}

internal fun persistMediaCacheIdentity(directory: File, uid: Long) {
    val identity = AtomicFile(File(directory.parentFile, "${directory.name}.identity"))
    var output: java.io.FileOutputStream? = null
    try {
        output = identity.startWrite()
        output.write("${uid.toString(16)}.uid".toByteArray(Charsets.UTF_8))
        identity.finishWrite(output)
    } catch (error: IOException) {
        identity.failWrite(output)
        NPLogger.w("NERI-PlayerCache", "could not persist the media cache identity backup", error)
    }
}
