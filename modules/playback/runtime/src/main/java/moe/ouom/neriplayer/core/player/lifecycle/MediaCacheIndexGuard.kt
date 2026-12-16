@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package moe.ouom.neriplayer.core.player.lifecycle

import androidx.media3.database.DatabaseProvider
import androidx.media3.database.VersionTable
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.io.IOException
import java.nio.file.Files
import moe.ouom.neriplayer.common.logging.NPLogger

private val indexedMediaSpanName = Regex("([0-9]+)\\.[0-9]+\\.[0-9]+\\.v3\\.exo")
private val indexedMediaUidName = Regex("[0-9a-f]+\\.uid")

internal fun verifyMediaCacheIndex(directory: File, provider: DatabaseProvider) {
    if (!directory.exists()) return
    if (SimpleCache.isCacheFolderLocked(directory)) throw IOException("media cache is in use")
    val entries = directory.listFiles() ?: throw IOException("media cache directory is unreadable")
    val spans = entries.flatMap { entry ->
        if (Files.isSymbolicLink(entry.toPath())) throw IOException("media cache contains a symbolic link")
        if (entry.isDirectory) {
            entry.listFiles()?.toList() ?: throw IOException("media cache span directory is unreadable")
        } else listOf(entry)
    }.filter { it.name.endsWith(".v3.exo") }.filter { span ->
        if (!span.isFile || Files.isSymbolicLink(span.toPath()) || !span.canRead()) {
            throw IOException("media cache span is not a readable regular file")
        }
        // 强杀可能留下尚未登记的空文件，不应因此隐藏其它完整缓存
        span.length() > 0L
    }
    if (spans.isEmpty()) return
    val uidEntries = entries.filter { it.name.endsWith(".uid") }
    val identity = uidEntries.singleOrNull()
        ?.takeIf { it.isFile && indexedMediaUidName.matches(it.name) }
        ?: throw IOException("media cache identity is ambiguous")
    val uid = identity.name.removeSuffix(".uid").toLongOrNull(16)
        ?: throw IOException("media cache identity is invalid")
    val hexUid = uid.toString(16)
    val ids = spans.map { span ->
        if (!span.isFile || Files.isSymbolicLink(span.toPath())) throw IOException("media cache span is not a regular file")
        indexedMediaSpanName.matchEntire(span.name)?.groupValues?.get(1)?.toIntOrNull()
            ?: throw IOException("media cache span identity is invalid")
    }.toSet()
    val database = provider.readableDatabase
    // 这些表格式来自固定的 Media3 1.10.1，升级依赖时需同步核对，不能让空索引触发旧音频删除
    if (VersionTable.getVersion(database, VersionTable.FEATURE_CACHE_CONTENT_METADATA, hexUid) != 1) {
        throw IOException("media cache content index cannot be verified; original spans preserved")
    }
    val mapped = mutableSetOf<Int>()
    database.query(DatabaseProvider.TABLE_PREFIX + "CacheIndex" + hexUid,
        arrayOf("id", "key"), null, null, null, null, null).use { cursor ->
        while (cursor.moveToNext()) {
            if (!cursor.isNull(1) && cursor.getString(1).isNotEmpty()) mapped += cursor.getInt(0)
        }
    }
    if (!mapped.containsAll(ids)) {
        throw IOException("media cache resource mappings cannot be verified; original spans preserved")
    }
    if (VersionTable.getVersion(database, VersionTable.FEATURE_CACHE_FILE_METADATA, hexUid) == 1) {
        val lengths = spans.associate { it.name to it.length() }
        val stale = mutableListOf<String>()
        val table = DatabaseProvider.TABLE_PREFIX + "CacheFileMetadata" + hexUid
        database.query(table, arrayOf("name", "length"), null, null, null, null, null).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0)
                val length = lengths[name]
                if (length != null && length != cursor.getLong(1)) stale += name
            }
        }
        // 文件长度索引可由文件重建，移除失真的派生记录可避免库误删实际音频
        if (stale.isNotEmpty()) {
            NPLogger.w("NERI-PlayerCache", "cached file lengths differ from the index, rebuild their records: count=${stale.size}/${lengths.size}")
        }
        stale.forEach { name -> provider.writableDatabase.delete(table, "name = ?", arrayOf(name)) }
    }
}
