package moe.ouom.neriplayer.core.download.execution.persistence

import android.content.Context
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

/**
 * 供拆分后的 Room 读写边界使用的窄适配层
 *
 * 保留 payload 解码和状态常量的单一所有权，避免 facade 拆分后出现两套规则
 */
internal class DownloadExecutionRoomAccess(
    private val networkPolicyCache: DownloadExecutionNetworkPolicyCache
) {
    internal val ACTIVE_OPERATION_STATES: List<String>
        get() = moe.ouom.neriplayer.core.download.execution.persistence.ACTIVE_OPERATION_STATES
    internal val OPERATION_QUERY_PAGE_SIZE: Int
        get() = moe.ouom.neriplayer.core.download.execution.persistence.OPERATION_QUERY_PAGE_SIZE
    internal val CANCELLATION_QUERY_PAGE_SIZE: Int
        get() = moe.ouom.neriplayer.core.download.execution.persistence.CANCELLATION_QUERY_PAGE_SIZE
    internal val PUMP_QUERY_MAX_ITEMS: Int
        get() = moe.ouom.neriplayer.core.download.execution.persistence.PUMP_QUERY_MAX_ITEMS
    internal val SQLITE_IN_QUERY_CHUNK_SIZE: Int
        get() = moe.ouom.neriplayer.core.download.execution.persistence.SQLITE_IN_QUERY_CHUNK_SIZE
    internal val TERMINAL_STATES: List<String>
        get() = moe.ouom.neriplayer.core.download.execution.persistence.TERMINAL_STATES
    internal val CANCELLATION_CANDIDATE_OPERATION_STATES: List<String>
        get() = moe.ouom.neriplayer.core.download.execution.persistence.CANCELLATION_CANDIDATE_OPERATION_STATES
    internal val ROOT_REHOME_OPERATION_STATES: List<String>
        get() = moe.ouom.neriplayer.core.download.execution.persistence.ROOT_REHOME_OPERATION_STATES
    internal val PROGRESS_CHECKPOINT_OPERATION_STATES: List<String>
        get() = moe.ouom.neriplayer.core.download.execution.persistence.PROGRESS_CHECKPOINT_OPERATION_STATES
    internal val REUSABLE_OPERATION_STATES: List<String>
        get() = moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
    internal val DIRECT_CACHED_COMPLETION_SOURCE_STATES: List<String>
        get() = moe.ouom.neriplayer.core.download.execution.persistence.DIRECT_CACHED_COMPLETION_SOURCE_STATES
    internal val PUMP_OPERATION_STATES: List<String>
        get() = moe.ouom.neriplayer.core.download.execution.persistence.PUMP_OPERATION_STATES

    internal fun requestToJson(request: DownloadExecutionRequest): JSONObject {
        return moe.ouom.neriplayer.core.download.execution.persistence.requestToJson(request)
    }

    internal fun isSupportedJournalPayload(root: JSONObject): Boolean {
        return moe.ouom.neriplayer.core.download.execution.persistence.isSupportedJournalPayload(root)
    }

    internal fun isFutureJournalPayload(root: JSONObject): Boolean {
        return moe.ouom.neriplayer.core.download.execution.persistence.isFutureJournalPayload(root)
    }

    internal fun nextPayloadUpdatedAt(
        previousUpdatedAtMs: Long?,
        requestedAtMs: Long = System.currentTimeMillis()
    ): Long {
        return moe.ouom.neriplayer.core.download.execution.persistence.nextPayloadUpdatedAt(
            previousUpdatedAtMs,
            requestedAtMs
        )
    }

    internal suspend fun readSourceHintJson(
        dao: DownloadOperationDao,
        header: DownloadOperationHeaderRow
    ): String? {
        return moe.ouom.neriplayer.core.download.execution.persistence.readSourceHintJson(dao, header)
    }

    internal suspend fun invalidateMalformedPayload(
        database: NeriUserDataDatabase,
        header: DownloadOperationHeaderRow
    ) {
        moe.ouom.neriplayer.core.download.execution.persistence.invalidateMalformedPayload(database, header)
    }

    internal suspend fun invalidateMalformedPayloadInTransaction(
        database: NeriUserDataDatabase,
        header: DownloadOperationHeaderRow
    ) {
        moe.ouom.neriplayer.core.download.execution.persistence.invalidateMalformedPayloadInTransaction(database, header)
    }

    internal fun currentLibraryId(context: Context): String {
        return moe.ouom.neriplayer.core.download.execution.persistence.currentLibraryId(context)
    }

    internal fun requiresDirectCancellation(
        header: DownloadOperationHeaderRow
    ): Boolean {
        return moe.ouom.neriplayer.core.download.execution.persistence.requiresDirectCancellation(header)
    }

    internal fun requiresCommitBoundaryCancellation(
        header: DownloadOperationHeaderRow
    ): Boolean {
        return moe.ouom.neriplayer.core.download.execution.persistence.requiresCommitBoundaryCancellation(header)
    }

    internal suspend fun deleteOperationsWithAdmissions(
        database: NeriUserDataDatabase,
        operationIds: Collection<String>
    ): Int {
        return moe.ouom.neriplayer.core.download.execution.persistence.deleteOperationsWithAdmissions(
            database,
            operationIds
        )
    }
    internal fun requestFromEntity(
        entity: DownloadOperationEntity
    ): DownloadExecutionRequest? {
        val root = parseJournalRoot(entity) ?: return null
        return requestFromJournalRoot(entity, root)
    }

    private fun parseJournalRoot(entity: DownloadOperationEntity): JSONObject? {
        return runCatching { JSONObject(entity.sourceHintJson) }
            .onFailure { error ->
                logDecodeFailure(entity, "invalid_json", error)
            }
            .getOrNull()
    }

    private fun requestFromJournalRoot(
        entity: DownloadOperationEntity,
        root: JSONObject
    ): DownloadExecutionRequest? {
        if (!isSupportedJournalPayload(root)) {
            logDecodeFailure(entity, "schema_version=${journalPayloadSchemaVersion(root)}")
            return null
        }
        val songJson = root.optJSONObject("song") ?: run {
            logDecodeFailure(entity, "missing_song")
            return null
        }
        val parsedSong = runCatching {
            ManagedDownloadStorageJsonCodec.workingResumeMetadataSongFromJson(
                songJson.toString()
            )
        }.onFailure { error ->
            logDecodeFailure(entity, "song_decode", error)
        }.getOrNull() ?: run {
            logDecodeFailure(entity, "song_decode_null")
            return null
        }
        val song = parsedSong.copy(
            sourceStableKey = root.optString("sourceStableKey")
                .takeIf { root.has("sourceStableKey") && !root.isNull("sourceStableKey") }
                ?.takeIf(String::isNotBlank)
        )
        if (song.stableKey() != entity.stableKey) {
            logDecodeFailure(
                entity,
                "stable_key_mismatch parsed=${song.stableKey()} entity=${entity.stableKey}"
            )
            return null
        }
        val request = runCatching {
            DownloadExecutionRequest(
                operationId = entity.operationId,
                song = song,
                preserveStaging = root.optBoolean("preserveStaging", false),
                requiresFreshTransfer = root.optBoolean("requiresFreshTransfer", false),
                wifiOnly = root.optBoolean("wifiOnly", false),
                requiresWifiNetwork = if (root.has("requiresWifiNetwork")) {
                    root.optBoolean("requiresWifiNetwork", true)
                } else {
                    true
                },
                attemptId = root.optLong("attemptId", 0L).takeIf { it > 0L },
                artifactLeaseId = root.optString("artifactLeaseId")
                    .takeIf(String::isNotBlank)
                    ?: entity.operationId,
                userInitiated = if (root.has("userInitiated")) {
                    root.optBoolean("userInitiated", false)
                } else {
                    false
                },
                downloadAudioQuality = root.optJSONObject("downloadAudioQuality")?.let { quality ->
                    DownloadAudioQualitySelection.normalized(
                        neteaseQuality = quality.optString("neteaseQuality"),
                        youtubeQuality = quality.optString("youtubeQuality"),
                        biliQuality = quality.optString("biliQuality")
                    )
                },
                batchId = root.optString("batchId").takeIf(String::isNotBlank) ?: entity.batchId,
                batchGeneration = root.optLong("batchGeneration", 0L).takeIf { it > 0L } ?: entity.batchGeneration
            )
        }.onFailure { error ->
            logDecodeFailure(entity, "request_decode", error)
        }.getOrNull()
        request?.let { decodedRequest ->
            networkPolicyCache.put(
                operationId = entity.operationId,
                requiresWifiNetwork = decodedRequest.requiresWifiNetwork,
                updatedAtMs = entity.updatedAtMs
            )
        }
        return request
    }

    /** source_hint_json 可能包含完整歌词，必须分段读取以避开 CursorWindow 上限 */
    internal suspend fun readRequestFromHeader(
        dao: DownloadOperationDao,
        header: DownloadOperationHeaderRow
    ): HeaderRequestRead {
        val sourceHintJson = readSourceHintJson(dao, header)
            ?: return HeaderRequestRead(request = null, payloadWasRead = false)
        val entity = header.toEntity(sourceHintJson)
        val root = parseJournalRoot(entity)
            ?: return HeaderRequestRead(request = null, payloadWasRead = true)
        if (isFutureJournalPayload(root)) {
            logDecodeFailure(
                entity,
                "newer_schema_version=${journalPayloadSchemaVersion(root)} kept_for_upgrade"
            )
            return HeaderRequestRead(request = null, payloadWasRead = false)
        }
        return HeaderRequestRead(
            request = requestFromJournalRoot(entity, root),
            payloadWasRead = true
        )
    }

    internal suspend fun hasOtherValidWaitingStorageMutation(
        database: NeriUserDataDatabase,
        target: DownloadOperationHeaderRow
    ): Boolean {
        return this.hasOtherValidWaitingStorageMutation(
            database = database,
            targetOperationId = target.operationId,
            targetLibraryId = target.libraryId,
            targetStableKey = target.stableKey
        )
    }

    internal suspend fun hasOtherValidWaitingStorageMutation(
        database: NeriUserDataDatabase,
        targetOperationId: String,
        targetLibraryId: String,
        targetStableKey: String
    ): Boolean {
        val dao = database.downloadOperationDao()
        val candidates = dao.findAllHeadersByStableKey(
            libraryId = targetLibraryId,
            stableKey = targetStableKey,
            states = listOf(WAITING_STORAGE_MUTATION_OPERATION_STATE)
        )
        for (header in candidates) {
            if (
                header.operationId == targetOperationId ||
                    header.stopRequestedByUser
            ) {
                continue
            }
            val decoded = readRequestFromHeader(dao, header)
            val request = decoded.request
            if (request == null || request.song.stableKey() != header.stableKey) {
                if (decoded.payloadWasRead) {
                    invalidateMalformedPayloadInTransaction(database, header)
                }
                continue
            }
            return true
        }
        return false
    }
}
