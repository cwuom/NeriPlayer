package moe.ouom.neriplayer.core.startup.legacy

import moe.ouom.neriplayer.data.local.database.dao.SyncMetadataDao
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity

/**
 * 旧下载载荷已结清、但目录扫描持续无法发布时，限制升级横幅停留的启动次数
 *
 * 升级状态会挡住下载目录切换，Provider 长期列举不全或 metadata 不可读时用户无法自行脱困；
 * 重建途中被系统或用户结束进程也算一次，否则曲库大的用户每次启动都会重来
 */
internal class LegacyDownloadRebuildBudget(
    private val dao: SyncMetadataDao,
    private val counter: LegacyUpgradeLaunchCounter = LegacyUpgradeLaunchCounter()
) {
    /** 重建前调用，记下本次启动已尝试；返回 true 表示前几次启动都没有发布成功，应结束升级状态 */
    suspend fun recordAttemptAndCheckExhausted(operationId: String): Boolean {
        val key = KEY_PREFIX + operationId
        val persisted = dao.getMigrationMetadata(key)?.value
        if (counter.failedLaunchesBeforeThisProcess(persisted) >= FINISH_AFTER_FAILED_LAUNCHES) return true
        counter.recordFailure(persisted)?.let { next ->
            dao.upsertMigrationMetadata(
                MigrationMetadataEntity(key = key, value = next, updatedAt = System.currentTimeMillis())
            )
        }
        return false
    }

    suspend fun forget(operationId: String) {
        dao.deleteMigrationMetadata(listOf(KEY_PREFIX + operationId))
    }

    private companion object {
        const val KEY_PREFIX = "legacy_download_upgrade_rebuild_failures:"
        const val FINISH_AFTER_FAILED_LAUNCHES = 2
    }
}
