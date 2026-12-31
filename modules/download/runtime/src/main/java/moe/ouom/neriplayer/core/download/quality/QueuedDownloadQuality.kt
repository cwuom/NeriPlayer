package moe.ouom.neriplayer.core.download.quality

import android.content.Context
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.execution.persistence.nextPayloadUpdatedAt
import moe.ouom.neriplayer.core.download.execution.persistence.requestToJson
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection

/**
 * 重新点下载会接着用已有的任务，不改它存的音质，用户刚选的就白选了
 *
 * 只能在决定复用的同一个事务里、复用之前调用。早改的话，用户后来在流量提醒上取消，原来的任务也已经变了
 * 挑选的条件要和复用时一致：正在传输的、用户停掉的、[excludedOperationIds] 里的都不会被复用
 */
internal suspend fun changeReusedDownloadQuality(
    context: Context, database: NeriUserDataDatabase, songKeys: Collection<String>,
    quality: DownloadAudioQualitySelection, excludedOperationIds: Collection<String>
) {
    suspend fun reused(keys: Collection<String>, states: List<String>): Map<String, DownloadExecutionRequest> =
        DownloadExecutionRoomStore.findReadableOperationsBySongKeys(
            context, keys, states, excludeUserStoppedOperations = true, excludedOperationIds = excludedOperationIds, database = database
        )

    val queued = reused(songKeys, REUSABLE_OPERATION_STATES)
    val waiting = reused(songKeys - queued.keys, listOf(WAITING_STORAGE_MUTATION_OPERATION_STATE))
    (queued.values + waiting.values).forEach { changeQueuedDownloadQuality(database, it, quality) }
}

/** 任务还没开始传输才改，返回之后要用的请求。和 [changeReusedDownloadQuality] 一样，要在决定复用的事务里调用 */
internal suspend fun changeQueuedDownloadQuality(
    database: NeriUserDataDatabase, request: DownloadExecutionRequest, quality: DownloadAudioQualitySelection
): DownloadExecutionRequest {
    if (request.downloadAudioQuality == quality) return request
    val dao = database.downloadOperationDao()
    val header = dao.findHeader(request.operationId)?.takeIf { it.state in CHANGEABLE_STATES } ?: return request
    val changed = request.copy(downloadAudioQuality = quality)
    val stored = dao.updateRequestPayload(
        header.operationId, header.stableKey, requestToJson(changed).toString(), nextPayloadUpdatedAt(header.updatedAtMs)
    )
    return if (stored > 0) changed else request
}

private val CHANGEABLE_STATES = REUSABLE_OPERATION_STATES + WAITING_STORAGE_MUTATION_OPERATION_STATE
