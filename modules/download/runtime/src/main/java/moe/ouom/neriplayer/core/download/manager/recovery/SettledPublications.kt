package moe.ouom.neriplayer.core.download.manager.recovery

import android.content.Context
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.policy.commit.FINALIZED_PUBLICATION_RECOVERY_OPERATION_STATES
import moe.ouom.neriplayer.core.download.policy.publication.isFinalizedDownloadedMetadata
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

/**
 * 已经确定收尾完的歌，整库一次查出
 *
 * 正常的曲库里几乎每首歌都早已收尾。每次连上网络都逐首重读信息文件、查好几次数据库，
 * 几千首歌会让后台忙上几十秒，所以先排除确定不用处理的，拿不准的仍逐首细查
 */
internal class SettledPublications(
    private val finalizedStableKeys: Set<String>,
    private val unsettledOperationIds: Set<String>,
    private val unsettledStableKeys: Set<String>
) {
    fun contains(stableKey: String, metadata: DownloadedAudioMetadata): Boolean =
        isFinalizedDownloadedMetadata(metadata) &&
            stableKey in finalizedStableKeys &&
            stableKey !in unsettledStableKeys &&
            metadata.operationId?.trim() !in unsettledOperationIds

    companion object {
        val NONE = SettledPublications(emptySet(), emptySet(), emptySet())

        suspend fun read(
            context: Context,
            database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
        ): SettledPublications = try {
            val rootKey = ManagedDownloadStorage.currentSnapshotRootKey(context)
            val unsettled = database.downloadOperationDao().findIdentitiesByStates(
                FINALIZED_PUBLICATION_RECOVERY_OPERATION_STATES.toList()
            )
            SettledPublications(
                finalizedStableKeys = database.managedDownloadArtifactDao()
                    .findStableKeysByState(rootKey, ManagedDownloadArtifactState.FINALIZED.name)
                    .toHashSet(),
                unsettledOperationIds = unsettled.mapTo(hashSetOf()) { it.operationId },
                unsettledStableKeys = unsettled.mapTo(hashSetOf()) { it.stableKey }
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(DOWNLOAD_MANAGER_TAG, "读取整库收尾状态失败，改为逐首检查: ${error.message}", error)
            NONE
        }
    }
}
