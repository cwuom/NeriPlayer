package moe.ouom.neriplayer.core.download.storage.snapshot

import android.content.Context
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity
import moe.ouom.neriplayer.common.io.writeUtf8Atomically
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot

/**
 * Compatibility adapter for code that still names the old Room store.
 *
 * 数据库到写标记时才打开：打不开也会抛异常，而这里在后台保存，没人接得住，索引可以重建，不能让它带走进程
 */
internal class ManagedDownloadSnapshotRoomStore(
    private val context: Context,
    private val openDatabase: () -> NeriUserDataDatabase = { NeriUserDataDatabase.getInstance(context) }
) : ManagedDownloadSnapshotPersistenceStore {
    constructor(context: Context, database: NeriUserDataDatabase) : this(context, { database })

    override suspend fun restore(
        expectedKey: String?
    ): Pair<String, DownloadLibrarySnapshot>? {
        val restored = ManagedDownloadSnapshotDiskCache.restore(
            context.applicationContext,
            expectedKey
        ) ?: return null
        try {
            markDiskPrimary(restored.first)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 存储空间不足时标记写不进去，已经读出来的索引照样能用
            NPLogger.w(TAG, "更新下载索引标记失败: ${error.message}", error)
        }
        return restored
    }

    override suspend fun persist(
        cacheKey: String,
        snapshot: DownloadLibrarySnapshot
    ): Boolean {
        val appContext = context.applicationContext
        val cacheFile = ManagedDownloadSnapshotDiskCache.cacheFile(appContext)
        val parent = cacheFile.parentFile
        if (
            parent != null &&
            !parent.isDirectory &&
            !parent.mkdirs() &&
            !parent.isDirectory
        ) {
            NPLogger.w(TAG, "无法创建下载索引缓存目录: ${parent.absolutePath}")
            return false
        }
        return try {
            // 先纠正旧提升标记，避免清理器把唯一的新快照当作可删除的旧 JSON
            markDiskPrimary(cacheKey)
            cacheFile.writeUtf8Atomically { writer ->
                ManagedDownloadSnapshotJsonCodec.write(writer, cacheKey, snapshot)
            }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 数据库写满抛的是运行时异常，索引可以重建，不能让它带走进程
            NPLogger.w(TAG, "写入下载索引缓存失败: ${error.message}", error)
            false
        }
    }

    override suspend fun clear(): Boolean = ManagedDownloadSnapshotDiskCache.delete(context.applicationContext)

    private suspend fun markDiskPrimary(rootKey: String) {
        val nowMs = System.currentTimeMillis()
        val metadata = openDatabase().syncMetadataDao()
        metadata.upsertMigrationMetadata(
            MigrationMetadataEntity(
                key = CUTOVER_STATE_METADATA_KEY,
                value = DISK_PRIMARY_STATE,
                updatedAt = nowMs
            )
        )
        metadata.upsertMigrationMetadata(
            MigrationMetadataEntity(
                key = ROOT_KEY_METADATA_KEY,
                value = rootKey,
                updatedAt = nowMs
            )
        )
    }

    companion object {
        private const val TAG = "ManagedDownloadStorage"
        const val CUTOVER_STATE_METADATA_KEY = "managed_download_snapshot_cutover_state"
        const val ROOT_KEY_METADATA_KEY = "managed_download_snapshot_root_key"
        const val ROOM_PRIMARY_STATE = "room_primary"
        const val DISK_PRIMARY_STATE = "disk_primary"
    }
}
