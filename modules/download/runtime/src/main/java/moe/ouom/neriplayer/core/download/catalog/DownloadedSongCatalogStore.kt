package moe.ouom.neriplayer.core.download.catalog

import android.content.Context
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import java.io.File
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.io.writeUtf8Atomically

internal class DownloadedSongCatalogStore(
    private val cacheFileName: String,
    private val snapshotCacheKeyProvider: (Context) -> String,
    private val loggerTag: String,
    private val backupPace: DownloadedSongCatalogBackupPace = DownloadedSongCatalogBackupPace()
) {
    fun restore(context: Context): List<DownloadedSong>? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            NPLogger.d(loggerTag, "主线程跳过下载歌曲目录阻塞恢复，等待后台预热")
            return null
        }
        val startedAtMs = System.currentTimeMillis()
        val roomRestored = runCatching {
            runBlocking(Dispatchers.IO) {
                roomStore(context).restore()
            }
        }.onFailure { error ->
            NPLogger.w(loggerTag, "读取 Room 下载歌曲目录失败，尝试旧 JSON: ${error.message}", error)
        }.getOrNull()
        val restored = roomRestored ?: restoreDurableOrLegacyCatalog(context)
        NPLogger.i(
            loggerTag,
            "已下载歌曲列表恢复: source=${if (roomRestored != null) "room" else "file"}, " +
                "songs=${restored?.size}, elapsedMs=${System.currentTimeMillis() - startedAtMs}"
        )
        return restored
    }

    fun persist(context: Context, songs: List<DownloadedSong>): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            NPLogger.w(loggerTag, "主线程拒绝同步写入下载歌曲目录")
            return false
        }
        return runCatching {
            runBlocking(Dispatchers.IO) {
                persistDownloadedSongCatalogWithFallback(
                    store = roomStore(context),
                    songs = songs,
                    onRoomFailure = { error ->
                        NPLogger.e(
                            loggerTag,
                            "写入 Room 下载歌曲目录失败，降级写旧 JSON",
                            error
                        )
                    }
                )
            }
        }.map { true }.getOrElse { error ->
            NPLogger.e(loggerTag, "写入 Room 下载歌曲目录失败，直接写旧 JSON", error)
            runCatching { writeLegacyCatalog(context, songs) }
                .onFailure { fallbackError ->
                    NPLogger.e(loggerTag, "写入旧下载歌曲目录也失败", fallbackError)
                }
                .isSuccess
        }
    }

    /**
     * 增量写入 catalog；Room 失败时使用同一份完整快照走既有 fallback
     */
    fun persistDelta(
        context: Context,
        delta: DownloadedSongCatalogDelta,
        snapshot: List<DownloadedSong>
    ): Boolean {
        if (delta.isEmpty) return true
        if (Looper.myLooper() == Looper.getMainLooper()) {
            NPLogger.w(loggerTag, "主线程拒绝同步写入下载歌曲目录增量")
            return false
        }
        return runCatching {
            runBlocking(Dispatchers.IO) {
                persistDownloadedSongCatalogDeltaWithFallback(
                    store = roomStore(context),
                    delta = delta,
                    snapshot = snapshot,
                    onRoomFailure = { error ->
                        NPLogger.e(
                            loggerTag,
                            "写入 Room 下载歌曲目录增量失败，降级完整目录",
                            error
                        )
                    }
                )
            }
        }.map { true }.getOrElse { error ->
            NPLogger.e(loggerTag, "写入下载歌曲目录增量失败", error)
            false
        }
    }

    /** 距离补写完整备份还有多久，没有待写内容时为 null */
    fun pendingBackupDelayMs(): Long? = backupPace.pendingDelayMs()

    fun flushPendingBackup(context: Context) {
        runCatching {
            runBlocking(Dispatchers.IO) { roomStore(context).flushPendingBackup() }
        }.onFailure { error ->
            // 待写文件仍在，下次启动照样能恢复，下一次变化会重写整份备份
            NPLogger.e(loggerTag, "补写完整下载目录备份失败", error)
        }
    }

    /** 有增量被丢弃时调用，下一次落盘直接重写整份备份 */
    fun requireFullBackup() = backupPace.requireFullBackup()

    fun persistConfirmedEmpty(context: Context): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            NPLogger.w(loggerTag, "主线程拒绝同步写入空下载歌曲目录")
            return false
        }
        return runCatching {
            runBlocking(Dispatchers.IO) {
                roomStore(context).persistConfirmedEmpty()
            }
        }.onFailure { error ->
            NPLogger.e(loggerTag, "写入 Room 确认空目录失败，降级写旧 JSON", error)
        }.map { true }.getOrElse {
            runCatching {
                val appContext = context.applicationContext
                val rootKey = snapshotCacheKeyProvider(appContext)
                writeLegacyCatalog(appContext, emptyList())
                File(
                    appContext.filesDir,
                    "$cacheFileName$CONFIRMED_EMPTY_CATALOG_MARKER_SUFFIX"
                ).writeTextAtomically(rootKey)
            }
                .onFailure { fallbackError ->
                    NPLogger.e(loggerTag, "写入空下载目录旧 JSON 也失败", fallbackError)
                }
                .isSuccess
        }
    }

    private fun restoreDurableOrLegacyCatalog(context: Context): List<DownloadedSong>? {
        val appContext = context.applicationContext
        val rootKey = snapshotCacheKeyProvider(appContext)
        val backupFile = File(
            appContext.filesDir,
            "$cacheFileName$MANAGED_LIBRARY_CATALOG_BACKUP_SUFFIX"
        )
        if (backupFile.isFile) {
            readManagedCatalogBackupWithPending(backupFile, rootKey)?.let { return it }
            NPLogger.w(loggerTag, "完整下载目录备份无效，回退旧下载歌曲目录: ${backupFile.name}")
        }
        return restoreLegacyCatalog(appContext, rootKey)
            ?.let { songs -> mergePendingCatalogBackup(backupFile, rootKey, songs) }
    }

    private fun restoreLegacyCatalog(
        context: Context,
        rootKey: String = snapshotCacheKeyProvider(context.applicationContext)
    ): List<DownloadedSong>? {
        val file = File(context.applicationContext.filesDir, cacheFileName)
        if (!file.exists()) return null
        return runCatching {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                readDownloadedSongsCatalog(reader, rootKey, includeOriginalLyrics = true)
            }
        }.onFailure { error ->
            NPLogger.w(loggerTag, "读取或解析旧下载歌曲目录失败: ${error.message}", error)
        }.getOrNull()
    }

    private fun writeLegacyCatalog(context: Context, songs: List<DownloadedSong>) {
        val appContext = context.applicationContext
        val rootKey = snapshotCacheKeyProvider(appContext)
        File(appContext.filesDir, cacheFileName).writeUtf8Atomically { writer ->
            writeDownloadedSongsCatalog(writer, rootKey, songs)
        }
        val backupFile = File(
            appContext.filesDir,
            "$cacheFileName$MANAGED_LIBRARY_CATALOG_BACKUP_SUFFIX"
        )
        val backupWritten = writeManagedCatalogBackupFile(backupFile, rootKey, songs)
        // 这里绕过了 Room 仓库，要丢掉更早的待写快照，免得它稍后盖回来
        backupPace.onBackupWritten(rootKey, backupWritten)
        if (!backupWritten) {
            NPLogger.w(
                loggerTag,
                "写入完整下载目录备份失败，保留旧下载歌曲目录: ${backupFile.name}"
            )
        }
    }

    private fun roomStore(context: Context): DownloadedSongCatalogRoomStore {
        val appContext = context.applicationContext
        return DownloadedSongCatalogRoomStore(
            context = appContext,
            database = NeriUserDataDatabase.getInstance(appContext),
            cacheFileName = cacheFileName,
            snapshotCacheKeyProvider = snapshotCacheKeyProvider,
            loggerTag = loggerTag,
            backupPace = backupPace
        )
    }
}

internal enum class DownloadedSongCatalogPersistTarget {
    ROOM,
    LEGACY_JSON
}

internal interface DownloadedSongCatalogPersistenceStore {
    suspend fun persistCatalog(songs: List<DownloadedSong>)

    suspend fun persistCatalogDelta(
        delta: DownloadedSongCatalogDelta,
        snapshot: List<DownloadedSong>
    ) {
        // 旧实现没有增量入口时仍以完整快照保持正确性
        persistCatalog(snapshot)
    }

    suspend fun persistLegacyFallback(songs: List<DownloadedSong>)
}

internal suspend fun persistDownloadedSongCatalogWithFallback(
    store: DownloadedSongCatalogPersistenceStore,
    songs: List<DownloadedSong>,
    onRoomFailure: (Throwable) -> Unit = {}
): DownloadedSongCatalogPersistTarget {
    return runCatching {
        store.persistCatalog(songs)
        DownloadedSongCatalogPersistTarget.ROOM
    }.getOrElse { error ->
        onRoomFailure(error)
        store.persistLegacyFallback(songs)
        DownloadedSongCatalogPersistTarget.LEGACY_JSON
    }
}

internal suspend fun persistDownloadedSongCatalogDeltaWithFallback(
    store: DownloadedSongCatalogPersistenceStore,
    delta: DownloadedSongCatalogDelta,
    snapshot: List<DownloadedSong>,
    onRoomFailure: (Throwable) -> Unit = {}
): DownloadedSongCatalogPersistTarget {
    return runCatching {
        store.persistCatalogDelta(delta, snapshot)
        DownloadedSongCatalogPersistTarget.ROOM
    }.getOrElse { error ->
        onRoomFailure(error)
        store.persistLegacyFallback(snapshot)
        DownloadedSongCatalogPersistTarget.LEGACY_JSON
    }
}
