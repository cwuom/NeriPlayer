package moe.ouom.neriplayer.core.download.execution.persistence

import android.content.Context
import androidx.room.withTransaction
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.dao.DownloadOperationDao
import moe.ouom.neriplayer.data.local.database.entity.DownloadOperationEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadOperationHeaderRow
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.settings.download.normalized
import org.json.JSONObject

internal fun requestToJson(request: DownloadExecutionRequest): JSONObject {
    return JSONObject().apply {
        put("schemaVersion", JOURNAL_PAYLOAD_VERSION)
        put(
            "song",
            ManagedDownloadStorageJsonCodec.workingResumeMetadataToJson(
                song = request.song,
                operationId = request.operationId
            )
        )
        // 持久化实体真正使用的身份，不能只保存可选的来源元数据
        put("sourceStableKey", request.song.stableKey())
        put("preserveStaging", request.preserveStaging)
        put("requiresFreshTransfer", request.requiresFreshTransfer)
        put("requiresWifiNetwork", request.requiresWifiNetwork)
        // findWifiOnlyStableKeys 靠前后逗号匹配，不能放在首尾
        if (request.wifiOnly) put("wifiOnly", true)
        put("userInitiated", request.userInitiated)
        request.attemptId?.let { attemptId -> put("attemptId", attemptId) }
        put("artifactLeaseId", request.artifactLeaseId)
        request.batchId?.let { put("batchId", it) }
        request.batchGeneration?.let { put("batchGeneration", it) }
        request.downloadAudioQuality?.let { quality -> put("downloadAudioQuality", quality.toJournalJson()) }
    }
}

internal fun DownloadAudioQualitySelection.toJournalJson(): JSONObject = JSONObject().apply {
    put("neteaseQuality", neteaseQuality)
    put("youtubeQuality", youtubeQuality)
    put("biliQuality", biliQuality)
    if (modQualities.isNotEmpty()) put("modQualities", JSONObject(modQualities))
}

internal fun journalDownloadAudioQuality(root: JSONObject): DownloadAudioQualitySelection? {
    val quality = root.optJSONObject("downloadAudioQuality") ?: return null
    val mods = quality.optJSONObject("modQualities")
    return DownloadAudioQualitySelection.normalized(
        neteaseQuality = quality.optString("neteaseQuality"),
        youtubeQuality = quality.optString("youtubeQuality"),
        biliQuality = quality.optString("biliQuality"),
        modQualities = mods?.keys()?.asSequence()?.associateWith(mods::optString).orEmpty()
    )
}

/** 缺少 schemaVersion 的载荷按 1 读取 */
internal fun journalPayloadSchemaVersion(root: JSONObject): Int {
    return root.optInt("schemaVersion", 0).takeIf { it != 0 } ?: 1
}

internal fun isSupportedJournalPayload(root: JSONObject): Boolean {
    return journalPayloadSchemaVersion(root) in 1..JOURNAL_PAYLOAD_VERSION
}

/** 更新版本写入的载荷当前进程无法解码，但升级后仍要能恢复，不能判为损坏 */
internal fun isFutureJournalPayload(root: JSONObject): Boolean {
    return journalPayloadSchemaVersion(root) > JOURNAL_PAYLOAD_VERSION
}

internal suspend fun readSourceHintJson(
    dao: DownloadOperationDao,
    header: DownloadOperationHeaderRow
): String? {
    val payloadLength = dao.findSourceHintJsonLength(
        operationId = header.operationId,
        updatedAtMs = header.updatedAtMs
    ) ?: return null
    if (payloadLength < 0) return null
    if (payloadLength == 0) return ""
    val payload = StringBuilder(payloadLength)
    var startOffset = 1
    var readCharacterCount = 0
    while (readCharacterCount < payloadLength) {
        val chunk = dao.findSourceHintJsonChunk(
            operationId = header.operationId,
            startOffset = startOffset,
            chunkLength = SOURCE_HINT_JSON_CHUNK_LENGTH,
            updatedAtMs = header.updatedAtMs
        ) ?: return null
        if (chunk.isEmpty()) return null
        payload.append(chunk)
        readCharacterCount += chunk.codePointCount(0, chunk.length)
        if (readCharacterCount > payloadLength) return null
        startOffset = readCharacterCount + 1
    }
    return payload.toString()
}

internal suspend fun readResumeJson(
    dao: DownloadOperationDao,
    header: DownloadOperationHeaderRow?
): String? {
    if (header == null) return null
    val payloadLength = dao.findResumeJsonLength(
        operationId = header.operationId,
        updatedAtMs = header.updatedAtMs
    ) ?: return null
    if (payloadLength < 0) return null
    if (payloadLength == 0) return ""
    val payload = StringBuilder(payloadLength)
    var startOffset = 1
    var readCharacterCount = 0
    while (readCharacterCount < payloadLength) {
        val chunk = dao.findResumeJsonChunk(
            operationId = header.operationId,
            startOffset = startOffset,
            chunkLength = SOURCE_HINT_JSON_CHUNK_LENGTH,
            updatedAtMs = header.updatedAtMs
        ) ?: return null
        if (chunk.isEmpty()) return null
        payload.append(chunk)
        readCharacterCount += chunk.codePointCount(0, chunk.length)
        if (readCharacterCount > payloadLength) return null
        startOffset = readCharacterCount + 1
    }
    return payload.toString()
}

internal fun DownloadOperationHeaderRow.toEntity(
    sourceHintJson: String
): DownloadOperationEntity {
    return DownloadOperationEntity(
        operationId = operationId,
        stableKey = stableKey,
        libraryId = libraryId,
        state = state,
        queueOrder = queueOrder,
        sourceHintJson = sourceHintJson,
        stagingDirName = stagingDirName,
        bytesWritten = bytesWritten,
        totalBytes = totalBytes,
        resumeJson = null,
        retryCount = retryCount,
        nextRetryAtMs = nextRetryAtMs,
        lastErrorCode = lastErrorCode,
        stopRequestedByUser = stopRequestedByUser,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
        hostProcessToken = hostProcessToken,
        hostAdmittedAtMs = hostAdmittedAtMs,
        batchId = batchId,
        batchGeneration = batchGeneration
    )
}

internal fun logDecodeFailure(
    entity: DownloadOperationEntity,
    reason: String,
    error: Throwable? = null
) {
    moe.ouom.neriplayer.common.logging.NPLogger.w(
        "DownloadExecutionRoomStore",
        "operation payload decode failed: " +
            "operationId=${entity.operationId}, state=${entity.state}, " +
            "entityStableKey=${entity.stableKey}, reason=$reason",
        error
    )
}

internal suspend fun invalidateMalformedPayload(
    database: NeriUserDataDatabase,
    header: DownloadOperationHeaderRow
) {
    database.withTransaction {
        invalidateMalformedPayloadInTransaction(database, header)
    }
}

internal suspend fun invalidateMalformedPayloadInTransaction(
    database: NeriUserDataDatabase,
    header: DownloadOperationHeaderRow
) {
    val dao = database.downloadOperationDao()
    val updated = dao.invalidateMalformedPayloadAtVersion(
        operationId = header.operationId,
        expectedState = header.state,
        expectedUpdatedAtMs = header.updatedAtMs,
        invalidatedAtMs = System.currentTimeMillis()
    )
    if (updated > 0) {
        dao.deleteHostAdmission(header.operationId)
    }
}

internal fun requiresDirectCancellation(header: DownloadOperationHeaderRow): Boolean {
    return moe.ouom.neriplayer.core.download.execution.persistence.requiresDirectCancellation(
        state = header.state,
        stopRequestedByUser = header.stopRequestedByUser
    )
}

internal fun requiresDirectCancellation(
    state: String,
    stopRequestedByUser: Boolean
): Boolean {
    return when (state) {
        "PENDING_QUEUE",
        "QUEUED",
        WAITING_STORAGE_MUTATION_OPERATION_STATE,
        "RUNNING",
        "RETRYABLE" -> !stopRequestedByUser

        "STOPPED" -> true
        else -> false
    }
}

internal fun requiresCommitBoundaryCancellation(header: DownloadOperationHeaderRow): Boolean {
    return moe.ouom.neriplayer.core.download.execution.persistence.requiresCommitBoundaryCancellation(
        state = header.state,
        stopRequestedByUser = header.stopRequestedByUser
    )
}

internal fun requiresCommitBoundaryCancellation(
    state: String,
    stopRequestedByUser: Boolean
): Boolean {
    return state in COMMIT_BOUNDARY_CANCEL_STATES && !stopRequestedByUser
}

internal suspend fun deleteOperationsWithAdmissions(
    database: NeriUserDataDatabase,
    operationIds: Collection<String>
): Int {
    val ids = operationIds.map(String::trim).filter(String::isNotBlank).distinct()
    if (ids.isEmpty()) return 0
    return ids.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).sumOf { chunk ->
        database.withTransaction {
            val dao = database.downloadOperationDao()
            dao.deleteHostAdmissions(chunk)
            dao.deleteOperations(chunk)
        }
    }
}

internal fun currentLibraryId(context: Context): String {
    return ManagedDownloadStorage.currentSnapshotCacheKey(context.applicationContext)
}

internal fun nextPayloadUpdatedAt(
    previousUpdatedAtMs: Long?,
    requestedAtMs: Long = System.currentTimeMillis()
): Long {
    val previous = previousUpdatedAtMs ?: return requestedAtMs
    if (previous == Long.MAX_VALUE) return previous
    return maxOf(requestedAtMs, previous + 1L)
}
