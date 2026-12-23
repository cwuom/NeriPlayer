package moe.ouom.neriplayer.core.download.catalog

import java.io.File
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal const val DOWNLOAD_CATALOG_BACKUP_MIN_INTERVAL_MS = 30_000L

/**
 * 完整目录备份的写入节奏：连续下载时整份备份最多每 [minIntervalMs] 写一次
 *
 * 间隔内的变化先进小的待写文件，这里只记住最后一份快照，等间隔结束后整份补写
 */
internal class DownloadedSongCatalogBackupPace(
    private val minIntervalMs: Long = DOWNLOAD_CATALOG_BACKUP_MIN_INTERVAL_MS,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private var writtenRootKey: String? = null
    private var writtenAtMs = 0L
    private var pendingRootKey: String? = null
    private var pendingSongs: List<DownloadedSong>? = null

    @Synchronized
    fun shouldDefer(rootKey: String): Boolean {
        return writtenRootKey == rootKey && nowMs() - writtenAtMs < minIntervalMs
    }

    @Synchronized
    fun defer(rootKey: String, songs: List<DownloadedSong>) {
        pendingRootKey = rootKey
        pendingSongs = songs
    }

    /** 写失败时不再推迟，下一次变化立即重试整份写入 */
    @Synchronized
    fun onBackupWritten(rootKey: String, written: Boolean) {
        pendingRootKey = null
        pendingSongs = null
        writtenRootKey = rootKey.takeIf { written }
        writtenAtMs = nowMs()
    }

    /** 有增量没能落盘时调用，让下一次写入不再走待写文件 */
    @Synchronized
    fun requireFullBackup() {
        writtenRootKey = null
    }

    /** 距离该补写还有多久，没有待写内容时为 null */
    @Synchronized
    fun pendingDelayMs(): Long? {
        if (pendingSongs == null) return null
        if (writtenRootKey == null) return 0L
        return (writtenAtMs + minIntervalMs - nowMs()).coerceAtLeast(0L)
    }

    @Synchronized
    fun takePending(rootKey: String): List<DownloadedSong>? {
        val songs = pendingSongs.takeIf { pendingRootKey == rootKey }
        pendingRootKey = null
        pendingSongs = null
        return songs
    }
}

internal fun pendingCatalogBackupFile(backupFile: File): File {
    return File(backupFile.parentFile, "${backupFile.name.removeSuffix(".json")}.pending.json")
}

/**
 * 待写内容只属于当前这一份完整备份
 *
 * 整份备份一旦重写，长度或修改时间就会变，留下来的旧待写文件自动作废，不会盖掉更新的数据
 */
private fun pendingCatalogCacheKey(backupFile: File, rootKey: String): String {
    return "$rootKey#${backupFile.length()}#${backupFile.lastModified()}"
}

/** 把新增或更新的歌曲并入待写文件；返回 false 时调用方必须立即重写整份备份 */
internal fun appendPendingCatalogBackup(
    backupFile: File,
    rootKey: String,
    upserts: List<DownloadedSong>
): Boolean {
    if (!backupFile.isFile) return false
    val pendingFile = pendingCatalogBackupFile(backupFile)
    val cacheKey = pendingCatalogCacheKey(backupFile, rootKey)
    val merged = linkedMapOf<String, DownloadedSong>()
    // 读不出来时不能当成没有：接着写会盖掉里面还没并入完整备份的歌
    val retained = if (pendingFile.isFile) readManagedCatalogBackupFile(pendingFile, cacheKey) ?: return false else emptyList()
    (retained + upserts).forEach { song ->
        val key = downloadedSongCatalogEntryKey(song)
        // 先移除再放入，保证同一首歌最后写的一份排在最后
        merged.remove(key)
        merged[key] = song
    }
    return writeManagedCatalogBackupFile(pendingFile, cacheKey, merged.values.toList())
}

/** 整份重写备份；写不进去时恢复仍会读到旧备份和待写文件，所以待写文件要跟上 [songs] */
internal fun replaceManagedCatalogBackup(
    backupFile: File,
    rootKey: String,
    songs: List<DownloadedSong>
): Boolean {
    val written = writeManagedCatalogBackupFile(backupFile, rootKey, songs)
    if (written) {
        // 新备份已包含这些变化，删不掉也会因为标识不符而不再生效
        runCatching { pendingCatalogBackupFile(backupFile).delete() }
    } else {
        syncPendingCatalogBackup(backupFile, rootKey, songs)
    }
    return written
}

/**
 * 去掉待写文件里已经删除的歌，否则数据库打不开、只能靠文件恢复时它会重新出现
 *
 * 连这份小文件也改不了时保留原样：其他歌的完整信息只剩这一份，不能一起丢掉
 */
private fun syncPendingCatalogBackup(backupFile: File, rootKey: String, songs: List<DownloadedSong>) {
    val pending = readPendingCatalogBackup(backupFile, rootKey)
    if (pending.isEmpty()) return
    val currentByKey = songs.associateBy(::downloadedSongCatalogEntryKey)
    val current = pending.mapNotNull { song -> currentByKey[downloadedSongCatalogEntryKey(song)] }
    if (current == pending) return
    val pendingFile = pendingCatalogBackupFile(backupFile)
    if (current.isEmpty()) {
        runCatching { pendingFile.delete() }
    } else {
        writeManagedCatalogBackupFile(pendingFile, pendingCatalogCacheKey(backupFile, rootKey), current)
    }
}

/** 完整备份加上尚未补写的变化；进程在两次整份写入之间退出时靠它恢复完整信息 */
internal fun readManagedCatalogBackupWithPending(
    backupFile: File,
    rootKey: String
): List<DownloadedSong>? {
    val backupSongs = readManagedCatalogBackupFile(backupFile, rootKey) ?: return null
    return mergePendingCatalogBackup(backupFile, rootKey, backupSongs)
}

/** 待写文件单独成一份，完整备份读不出来时仍然可用 */
internal fun readPendingCatalogBackup(backupFile: File, rootKey: String): List<DownloadedSong> {
    if (!backupFile.isFile) return emptyList()
    return readManagedCatalogBackupFile(
        file = pendingCatalogBackupFile(backupFile),
        rootKey = pendingCatalogCacheKey(backupFile, rootKey)
    ).orEmpty()
}

/**
 * 用待写文件里的变化更新 [songs]
 *
 * 退回旧目录时也要并进来：接着会重写完整备份并删掉待写文件，没并入的记录就再也找不回来
 */
internal fun mergePendingCatalogBackup(
    backupFile: File,
    rootKey: String,
    songs: List<DownloadedSong>
): List<DownloadedSong> {
    val pendingByKey = readPendingCatalogBackup(backupFile, rootKey).associateBy(::downloadedSongCatalogEntryKey)
    if (pendingByKey.isEmpty()) return songs
    return songs
        .filterNot { song -> downloadedSongCatalogEntryKey(song) in pendingByKey }
        .plus(pendingByKey.values)
        .sortedWith(downloadedSongNewestFirstComparator)
}
