package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.manager.facade.matchesExpectedDownloadFileNameImpl
import moe.ouom.neriplayer.core.download.manager.runtime.isMetadataOwnedBySong
import android.content.Context
import androidx.room.withTransaction
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.BatchDownloadSession
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.BatchMemberBinding
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.HOST_ADMISSION_HANDOFF_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.SQLITE_IN_QUERY_CHUNK_SIZE
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.execution.persistence.currentLibraryId
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.batch.presentation.DownloadBatchMemberPersistence
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.policy.publication.isFinalizedDownloadedAudioEntry
import moe.ouom.neriplayer.core.download.presentation.downloadProgressFraction
import moe.ouom.neriplayer.core.download.presentation.hasRecoveryBlockingDownloadOperations
import moe.ouom.neriplayer.core.download.presentation.resumeBatchDownloadPresentationForRetry
import moe.ouom.neriplayer.core.download.quality.changeQueuedDownloadQuality
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.BatchDownloadPresentationState
import moe.ouom.neriplayer.data.model.download.BatchDownloadTerminalState
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection

/** 首次选择只对有限索引窗口做同步 Present 校验，余量交给共享泵对账 */
internal const val BATCH_FAST_COMPLETION_PROBE_CHUNK_SIZE = 64
internal const val DOWNLOAD_TASK_COMPLETED_RETENTION_MS = 800L
internal const val DOWNLOAD_RECOVERY_QUEUE_ATTACH_GRACE_MS = 300L
internal const val DOWNLOAD_RECOVERY_QUEUE_ATTACH_POLL_MS = 50L

internal fun isUsableInitialDownloadedAudio(
    audio: StoredEntry
): Boolean {
    return !audio.isPendingAudioWrite &&
        (audio.sizeBytes > 0L || !audio.sizeKnown) &&
        ManagedDownloadStorage.resolveStoredEntryPlaybackUri(audio) != null
}

internal data class DownloadBatchSnapshotSelection(
    val identity: DownloadBatchIdentity?,
    val songs: List<SongItem>,
    val reusedRequests: List<DownloadExecutionRequest> = emptyList()
)

internal class DownloadBatchPresentation(
    private val scope: CoroutineScope,
    private val batchPresentations: DownloadBatchPresentationRegistry,
    private val taskStore: DownloadTaskStore,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val members: DownloadBatchMemberPersistence,
    private val applicationContext: () -> Context,
    private val currentNetworkGeneration: () -> Long,
    private val port: DownloadBatchPresentationPort
) {
    suspend fun ensureDurableBatchSnapshot(
        context: Context,
        presentationId: Long,
        songs: Collection<SongItem>,
        initiallyCompletedSongKeys: Set<String> = emptySet(),
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        excludedOperationIds: Set<String> = emptySet(),
        chosenAudioQuality: DownloadAudioQualitySelection? = null
    ): DownloadBatchSnapshotSelection? {
        if (presentationId <= 0L || songs.isEmpty()) return null
        batchPresentations.durableIdentity(presentationId)?.let { identity ->
            return DownloadBatchSnapshotSelection(identity, songs.distinctBy(SongItem::stableKey))
        }
        val appContext = context.applicationContext
        val prepared = try {
            database.withTransaction {
                val selectedSongs = songs.distinctBy(SongItem::stableKey)
                val states = HOST_ADMISSION_HANDOFF_STATES +
                    WAITING_STORAGE_MUTATION_OPERATION_STATE
                val libraryId = currentLibraryId(appContext)
                // 先查归属小字段，首次大批下载没有旧 owner 时不读取任何歌曲载荷
                val ownedIds = selectedSongs.map(SongItem::stableKey)
                    .filterNot(downloadCancellation::requiresForceNew)
                    .chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
                    .flatMap { keys ->
                        database.downloadBatchDao().findOpenOwnedOperationIds(libraryId, keys, states)
                    }.filterNot(excludedOperationIds::contains)
                val ownedSnapshots = DownloadExecutionRoomStore.readOperationSnapshots(
                    appContext, ownedIds, database
                )
                val ownedHeaders = DownloadExecutionRoomStore.readOperationHeaders(appContext, ownedIds, database)
                val reusedRequests = ownedIds.mapNotNull(ownedSnapshots::get)
                    .map { it.request }.distinctBy { it.song.stableKey() }
                    .filter { request ->
                        ownedHeaders[request.operationId]?.libraryId == libraryId ||
                            DownloadExecutionRoomStore.rehomeOperationToCurrentLibrary(
                                appContext, request.operationId, request.song.stableKey(), states, database
                            )
                    }
                    .map { request -> chosenAudioQuality?.let { changeQueuedDownloadQuality(database, request, it) } ?: request }
                val reusedKeys = reusedRequests.mapTo(hashSetOf()) { it.song.stableKey() }
                val newSongs = selectedSongs.filterNot { it.stableKey() in reusedKeys }
                val identity = if (newSongs.isEmpty()) null else {
                    DownloadExecutionRoomStore.createBatchSnapshot(
                        context = appContext,
                        songs = newSongs,
                        initiallyCompletedSongKeys = initiallyCompletedSongKeys,
                        clearEpoch = PersistentDownloadClearFenceStore.currentEpoch(appContext),
                        networkGeneration = currentNetworkGeneration(),
                        database = database
                    )
                }
                DownloadBatchSnapshotSelection(identity, newSongs, reusedRequests)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "创建持久下载批次失败，保留请求等待显式重试: " +
                    "presentationId=$presentationId, songs=${songs.size}, error=${error.message}",
                error
            )
            return null
        }
        val identity = prepared.identity ?: return prepared
        val storedIdentity = batchPresentations.bindDurableIdentityIfAbsent(
            presentationId,
            identity
        ) ?: identity
        batchPresentations.update { presentations ->
            val presentation = presentations[presentationId] ?: return@update presentations
            presentations + (
                presentationId to presentation.copy(
                    batchId = storedIdentity.batchId,
                    batchGeneration = storedIdentity.generation
                )
            )
        }
        return prepared.copy(identity = storedIdentity)
    }

    fun beginBatchDownloadPresentation(
        songs: Collection<SongItem>,
        batchId: Long = batchPresentations.nextPresentationId()
    ): Long {
        val activeAttemptIdsBySongKey = taskStore.currentTasks()
            .associate { task -> task.song.stableKey() to task.attemptId }
        val memberAttemptIds = songs
            .asSequence()
            .map(SongItem::stableKey)
            .filter(String::isNotBlank)
            .distinct()
            .associateWith { songKey ->
                activeAttemptIdsBySongKey[songKey]
                    ?.takeIf { attemptId -> attemptId > 0L }
            }
        val durableIdentity = batchPresentations.durableIdentity(batchId)
        batchPresentations.update { presentations ->
            presentations + (
                batchId to BatchDownloadPresentationState(
                    id = batchId,
                    memberAttemptIds = memberAttemptIds,
                    batchId = durableIdentity?.batchId,
                    batchGeneration = durableIdentity?.generation
                )
            )
        }
        return batchId
    }

    fun seedInitialBatchDownloadPresentation(
        context: Context,
        batchId: Long,
        songs: Collection<SongItem>,
        snapshot: DownloadLibrarySnapshot? = null,
        knownCompletedSongKeys: Set<String> = emptySet()
    ) {
        if (batchId <= 0L || songs.isEmpty() || isDownloadClearFenceActive(context)) {
            return
        }
        val currentSnapshot = snapshot?.takeIf { it.rootEntriesComplete }
        val activeTaskSongKeys = taskStore.currentTasks()
            .asSequence()
            .filter { task ->
                task.status == DownloadStatus.DOWNLOADING ||
                    task.status == DownloadStatus.WAITING_NETWORK
            }
            .mapTo(linkedSetOf()) { task -> task.song.stableKey() }
        val completedSongKeys = findStrictlyCompletedBatchSongKeys(
            songs = songs,
            snapshot = currentSnapshot
        ).filterTo(linkedSetOf()) { songKey ->
            songKey !in activeTaskSongKeys &&
                !isDownloadClearFenceActive(context, stableKey = songKey)
        }
        val explicitlyKnownCompletedKeys = knownCompletedSongKeys
            .map(String::trim)
            .filter(String::isNotBlank)
            // 这些 key 已经过 artifact/catalog 的可读性预检；旧 task 行不能
            // 把已经提交的音频重新伪装成未完成，否则尾项会一直被重试
            .filter { songKey -> !isDownloadClearFenceActive(context, stableKey = songKey) }
            .toSet()
        val allCompletedSongKeys = completedSongKeys + explicitlyKnownCompletedKeys
        if (allCompletedSongKeys.isEmpty()) {
            return
        }
        batchPresentations.update { presentations ->
            val presentation = presentations[batchId] ?: return@update presentations
            val newlyCompletedKeys = allCompletedSongKeys.filter { songKey ->
                songKey in presentation.memberAttemptIds &&
                    presentation.terminalStates[songKey] == null
            }
            if (newlyCompletedKeys.isEmpty()) {
                return@update presentations
            }
            val completedStates = newlyCompletedKeys.associateWith {
                BatchDownloadTerminalState.COMPLETED
            }
            val completedFractions = newlyCompletedKeys.associateWith { 1f }
            presentations + (
                batchId to presentation.copy(
                    terminalStates = presentation.terminalStates + completedStates,
                    maximumObservedFractions =
                        presentation.maximumObservedFractions + completedFractions,
                    initiallyCompletedSongKeys =
                        presentation.initiallyCompletedSongKeys + newlyCompletedKeys
                )
            )
        }
        members.persistInitialBatchMemberCompletion(
            context = context,
            presentationId = batchId,
            stableKeys = allCompletedSongKeys
        )
        NPLogger.d(
            TAG,
            "批量下载复用已存在音频的初始进度: " +
                "completed=${allCompletedSongKeys.size}, total=${songs.size}"
        )
    }

    suspend fun findFastCompletedBatchSongKeys(
        context: Context,
        songs: Collection<SongItem>,
        alreadyCompletedSongKeys: Set<String> = emptySet(),
        catalogIndex: DownloadedSongCatalogIndex = downloadedSongCatalog.index,
        preflightProbe: BatchDownloadPreflightProbe = BatchDownloadPreflightProbe { reference ->
            ManagedDownloadReferenceLookup.inspectWithSize(context, reference)
        }
    ): Set<String> {
        val coroutineContext = currentCoroutineContext()
        coroutineContext.ensureActive()
        val activeTaskSongKeys = taskStore.currentTasks()
            .asSequence()
            .filter { task -> task.status != DownloadStatus.COMPLETED }
            .mapTo(linkedSetOf()) { task -> task.song.stableKey() }
        val candidates = songs
            .asSequence()
            .filter { song -> song.stableKey() !in alreadyCompletedSongKeys }
            .toList()
        if (candidates.isEmpty()) return emptySet()
        val catalogCompleted = linkedSetOf<String>()
        val catalogCandidates = candidates
            .asSequence()
            .filter { song -> song.stableKey() !in activeTaskSongKeys }
            .filter { song -> catalogIndex.find(song) != null }
        val observeReference: (String) -> ManagedDownloadReferenceLookup.Observation? = { reference ->
            coroutineContext.ensureActive()
            preflightProbe.observe(reference)
        }
        for ((index, song) in catalogCandidates.withIndex()) {
            coroutineContext.ensureActive()
            if (preflightProbe.isExhausted) break
            port.findFastCachedDownloadedSong(
                context = context,
                song = song,
                catalogIndex = catalogIndex,
                observeReference = observeReference
            )?.let {
                song.stableKey().takeIf(String::isNotBlank)?.let(catalogCompleted::add)
            }
            if ((index + 1) % BATCH_FAST_COMPLETION_PROBE_CHUNK_SIZE == 0) {
                yield()
            }
        }
        coroutineContext.ensureActive()
        val artifactCompleted = runCatching {
            managedDownloadArtifactCoordinator.findReadableCompletedStableKeys(
                context = context,
                stableKeys = candidates.map(SongItem::stableKey).filterNot(catalogCompleted::contains),
                observeReference = observeReference
            )
        }.onFailure { error ->
            if (error is CancellationException) throw error
            NPLogger.w(
                TAG,
                "批量预检读取 artifact 完成索引失败，保留常规准备路径: ${error.message}",
                error
            )
        }.getOrDefault(emptySet())
        return catalogCompleted + artifactCompleted
    }

    fun findStrictlyCompletedBatchSongKeys(
        songs: Collection<SongItem>,
        snapshot: DownloadLibrarySnapshot?
    ): Set<String> {
        val currentSnapshot = snapshot?.takeIf { it.rootEntriesComplete } ?: return emptySet()
        return songs.mapNotNull { song ->
            val songKey = song.stableKey().trim().takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            val audio = ManagedDownloadStorage.findDownloadedAudioIncludingMetadataLess(
                snapshot = currentSnapshot,
                song = song
            ) ?: return@mapNotNull null
            if (!isUsableInitialDownloadedAudio(audio)) return@mapNotNull null
            val metadata = metadataForAudioEntry(
                snapshot = currentSnapshot,
                audio = audio
            )
            if (metadata == null) {
                // metadata-less 但正式、可播放且文件名与歌曲唯一匹配的音频
                // 仍是已完成内容；后续只需补写 metadata，不应再次传输
                songKey.takeIf { matchesExpectedDownloadFileNameImpl(song, audio) }
            } else if (
                isFinalizedDownloadedAudioEntry(
                    rootEntriesComplete = true,
                    isPendingAudioWrite = audio.isPendingAudioWrite,
                    metadata = metadata
                ) && isMetadataOwnedBySong(metadata, song)
            ) {
                songKey
            } else {
                null
            }
        }.toSet()
    }

    suspend fun bindBatchDownloadPresentationAttempts(
        batchId: Long,
        attemptIdsBySongKey: Map<String, Long>,
        operationIdsBySongKey: Map<String, String> = emptyMap()
    ) {
        if (attemptIdsBySongKey.isEmpty()) {
            return
        }
        val presentation = batchPresentations.presentations.value[batchId] ?: return
        val newlyBoundKeys = attemptIdsBySongKey
            .filter { (songKey, attemptId) ->
                attemptId > 0L && presentation.memberAttemptIds[songKey] != attemptId
            }
            .keys
        val updatedMemberAttemptIds = presentation.memberAttemptIds.mapValues { (songKey, attemptId) ->
            attemptIdsBySongKey[songKey]
                ?.takeIf { candidate -> candidate > 0L }
                ?: attemptId
        }
        val updatedMemberOperationIds = presentation.memberOperationIds +
            operationIdsBySongKey.filterValues(String::isNotBlank)
        val reboundKeys = attemptIdsBySongKey.keys.filter { songKey ->
            val oldAttempt = presentation.memberAttemptIds[songKey]
            val newAttempt = attemptIdsBySongKey[songKey]
            val oldOperation = presentation.memberOperationIds[songKey]
            val newOperation = operationIdsBySongKey[songKey]
            (newAttempt != null && newAttempt != oldAttempt) ||
                (newOperation != null && newOperation != oldOperation)
        }.toSet()
        val updatedPresentation = presentation.copy(
            memberAttemptIds = updatedMemberAttemptIds,
            memberOperationIds = updatedMemberOperationIds,
            terminalStates = presentation.terminalStates.filterKeys { songKey ->
                songKey !in newlyBoundKeys || songKey in presentation.initiallyCompletedSongKeys
            },
            maximumObservedFractions = presentation.maximumObservedFractions
                .filterKeys { songKey -> songKey !in reboundKeys },
            initiallyCompletedSongKeys = presentation.initiallyCompletedSongKeys
                .filter { songKey -> songKey !in reboundKeys }
                .toSet()
        )
        if (updatedPresentation == presentation) {
            return
        }
        val identity = presentation.batchId?.let { durableBatchId ->
            presentation.batchGeneration?.let { generation ->
                DownloadBatchIdentity(durableBatchId, generation)
            }
        }
        if (identity != null) {
            val operationBindings = attemptIdsBySongKey.mapNotNull { (songKey, attemptId) ->
                val operationId = operationIdsBySongKey[songKey]
                    ?.takeIf(String::isNotBlank)
                    ?: presentation.memberOperationIds[songKey]
                    ?: return@mapNotNull null
                BatchMemberBinding(
                    stableKey = songKey,
                    operationId = operationId,
                    attemptId = attemptId
                )
            }
            if (operationBindings.isNotEmpty()) {
                val boundCount = runCatching {
                    DownloadExecutionRoomStore.bindBatchMemberOperations(
                        context = applicationContext(),
                        identity = identity,
                        bindings = operationBindings
                    )
                }.getOrElse { error ->
                    NPLogger.w(
                        TAG,
                        "批量展示绑定 Room 失败，保留旧展示身份: batchId=$batchId, " +
                            "error=${error.message}",
                        error
                    )
                    return
                }
                if (boundCount < operationBindings.size) {
                    NPLogger.w(
                        TAG,
                        "批量展示绑定 Room 不完整，保留旧展示身份: batchId=$batchId, " +
                            "bound=$boundCount, expected=${operationBindings.size}"
                    )
                    return
                }
            }
        }
        batchPresentations.update { presentations ->
            if (presentations[batchId] != presentation) {
                presentations
            } else {
                presentations + (batchId to updatedPresentation)
            }
        }
    }

    fun updateBatchDownloadPresentationProgress(
        progress: DownloadProgress
    ) {
        val songKey = progress.songKey
        val fraction = downloadProgressFraction(progress)
        batchPresentations.update { presentations ->
            var changed = false
            val updatedPresentations = presentations.mapValues { (_, presentation) ->
                val expectedAttemptId = presentation.memberAttemptIds[songKey]
                val expectedOperationId = presentation.memberOperationIds[songKey]
                val hasDurableIdentity = presentation.batchId != null &&
                    presentation.batchGeneration != null
                if (
                    songKey !in presentation.memberAttemptIds ||
                        (hasDurableIdentity &&
                            (expectedAttemptId == null || expectedOperationId == null)) ||
                        (expectedAttemptId != null && expectedAttemptId != progress.attemptId) ||
                        (expectedOperationId != null && expectedOperationId != progress.operationId)
                ) {
                    return@mapValues presentation
                }
                val retainedFraction = presentation.maximumObservedFractions[songKey] ?: 0f
                if (fraction <= retainedFraction) {
                    return@mapValues presentation
                }
                changed = true
                val updatedOperationIds = progress.operationId
                    ?.takeIf { operationId -> operationId.isNotBlank() && operationId != expectedOperationId }
                    ?.let { operationId -> presentation.memberOperationIds + (songKey to operationId) }
                    ?: presentation.memberOperationIds
                presentation.copy(
                    memberOperationIds = updatedOperationIds,
                    maximumObservedFractions = presentation.maximumObservedFractions +
                        (songKey to fraction)
                )
            }
            if (changed) updatedPresentations else presentations
        }
    }

    fun markBatchDownloadPresentationTerminal(
        songKey: String,
        attemptId: Long?,
        terminalState: BatchDownloadTerminalState,
        operationId: String? = null
    ) {
        val normalizedAttemptId = attemptId?.takeIf { it > 0L }
        if (normalizedAttemptId == null && operationId.isNullOrBlank()) {
            return
        }
        val completedBatchIds = linkedSetOf<Long>()
        val persistedTargets = linkedMapOf<
            DownloadBatchIdentity,
            String
        >()
        var observedFractionMilli = 0
        batchPresentations.update { presentations ->
            var changed = false
            val updatedPresentations = presentations.mapValues { (presentationId, presentation) ->
                val memberAttemptId = presentation.memberAttemptIds[songKey]
                val memberOperationId = presentation.memberOperationIds[songKey]
                val normalizedOperationId = operationId?.takeIf(String::isNotBlank)
                val effectiveOperationId = normalizedOperationId ?: memberOperationId
                val effectiveAttemptId = normalizedAttemptId ?: memberAttemptId
                val hasDurableIdentity = presentation.batchId != null &&
                    presentation.batchGeneration != null
                val initialCompletion = songKey in presentation.initiallyCompletedSongKeys &&
                    presentation.terminalStates[songKey] ==
                    BatchDownloadTerminalState.COMPLETED
                if (
                    songKey !in presentation.memberAttemptIds ||
                        (hasDurableIdentity &&
                            effectiveOperationId == null) ||
                        (memberAttemptId != null && normalizedAttemptId != null &&
                            memberAttemptId != normalizedAttemptId) ||
                        (memberOperationId != null && normalizedOperationId != null &&
                            memberOperationId != normalizedOperationId) ||
                        (presentation.terminalStates[songKey] != null && !initialCompletion)
                ) {
                    return@mapValues presentation
                }
                val updatedMemberAttemptIds = if (memberAttemptId == null) {
                    effectiveAttemptId?.let { value ->
                        presentation.memberAttemptIds + (songKey to value)
                    } ?: presentation.memberAttemptIds
                } else {
                    presentation.memberAttemptIds
                }
                val updatedMemberOperationIds = if (
                    normalizedOperationId != null
                ) {
                    presentation.memberOperationIds + (songKey to normalizedOperationId)
                } else {
                    presentation.memberOperationIds
                }
                val updatedTerminalStates = presentation.terminalStates +
                    (songKey to terminalState)
                if (hasDurableIdentity) {
                    persistedTargets[DownloadBatchIdentity(
                        batchId = checkNotNull(presentation.batchId),
                        generation = checkNotNull(presentation.batchGeneration)
                    )] = checkNotNull(effectiveOperationId)
                    observedFractionMilli = maxOf(
                        observedFractionMilli,
                        ((presentation.maximumObservedFractions[songKey] ?: 0f) * 1_000f)
                            .toInt()
                            .coerceIn(0, 1_000)
                    )
                }
                val updatedPresentation = presentation.copy(
                    memberAttemptIds = updatedMemberAttemptIds,
                    memberOperationIds = updatedMemberOperationIds,
                    terminalStates = updatedTerminalStates,
                    initiallyCompletedSongKeys =
                        presentation.initiallyCompletedSongKeys - songKey
                )
                if (updatedTerminalStates.size == updatedMemberAttemptIds.size) {
                    completedBatchIds += presentationId
                }
                changed = true
                updatedPresentation
            }
            if (changed) updatedPresentations else presentations
        }
        completedBatchIds.forEach(::scheduleCompletedBatchDownloadPresentationRemoval)
        members.persistBatchMemberTerminal(
            context = applicationContext(),
            songKey = songKey,
            attemptId = normalizedAttemptId,
            terminalState = terminalState,
            operationId = operationId,
            capturedTargets = persistedTargets,
            observedFractionMilli = observedFractionMilli
        )
    }

    fun resumeBatchDownloadPresentationOnRetry(
        songKey: String,
        attemptId: Long
    ) {
        batchPresentations.update { presentations ->
            var changed = false
            val updatedPresentations = presentations.mapValues { (_, presentation) ->
                val updatedPresentation = resumeBatchDownloadPresentationForRetry(
                    presentation = presentation,
                    songKey = songKey,
                    attemptId = attemptId
                )
                if (updatedPresentation != presentation) {
                    changed = true
                }
                updatedPresentation
            }
            if (changed) updatedPresentations else presentations
        }
    }

    fun clearInitialBatchDownloadPresentationOnTransferStart(
        songKey: String,
        attemptId: Long,
        operationId: String?
    ) {
        batchPresentations.update { presentations ->
            var changed = false
            val updatedPresentations = presentations.mapValues { (_, presentation) ->
                val expectedAttemptId = presentation.memberAttemptIds[songKey]
                val expectedOperationId = presentation.memberOperationIds[songKey]
                val hasDurableIdentity = presentation.batchId != null &&
                    presentation.batchGeneration != null
                if (
                    songKey !in presentation.initiallyCompletedSongKeys ||
                        (hasDurableIdentity &&
                            (expectedAttemptId == null || expectedOperationId == null)) ||
                        (expectedAttemptId != null && expectedAttemptId != attemptId)
                        || (expectedOperationId != null && expectedOperationId != operationId)
                ) {
                    return@mapValues presentation
                }
                changed = true
                presentation.copy(
                    terminalStates = presentation.terminalStates - songKey,
                    maximumObservedFractions =
                        presentation.maximumObservedFractions - songKey,
                    initiallyCompletedSongKeys =
                        presentation.initiallyCompletedSongKeys - songKey
                )
            }
            if (changed) updatedPresentations else presentations
        }
    }

    fun scheduleCompletedBatchDownloadPresentationRemoval(batchId: Long) {
        scope.launch {
            delay(DOWNLOAD_TASK_COMPLETED_RETENTION_MS.milliseconds)
            var removed = false
            batchPresentations.update { presentations ->
                val presentation = presentations[batchId] ?: return@update presentations
                if (presentation.terminalStates.size == presentation.memberAttemptIds.size) {
                    removed = true
                    presentations - batchId
                } else {
                    presentations
                }
            }
            if (removed) {
                batchPresentations.forgetDurableIdentity(batchId)
            }
        }
    }

    fun clearBatchDownloadPresentationWithoutOutstandingWork(
        session: BatchDownloadSession
    ) {
        if (
            session.pendingSongs.isNotEmpty() ||
                session.settledSongKeys.isNotEmpty() ||
                session.handedOffSongKeys.isNotEmpty()
        ) {
            return
        }
        batchPresentations.clearBatchDownloadPresentation(session.batchPresentationId)
    }

    suspend fun cancelBatchDownloadPresentationMembers(
        batchId: Long,
        songKeys: Collection<String>,
        identity: DownloadBatchIdentity
    ) {
        val keys = songKeys.map(String::trim).filter(String::isNotBlank).toSet()
        if (keys.isEmpty()) return
        DownloadExecutionRoomStore.markBatchMembersCancelled(
            context = applicationContext(),
            identity = identity,
            stableKeys = keys
        )
        var becameComplete = false
        batchPresentations.update { presentations ->
            val presentation = presentations[batchId] ?: return@update presentations
            val terminalStates = presentation.terminalStates + keys.associateWith {
                BatchDownloadTerminalState.CANCELLED
            }
            becameComplete = terminalStates.keys.containsAll(presentation.memberAttemptIds.keys)
            presentations + (
                batchId to presentation.copy(terminalStates = terminalStates)
            )
        }
        if (becameComplete) {
            scheduleCompletedBatchDownloadPresentationRemoval(batchId)
        }
    }

    suspend fun waitForActiveDownloadJobsToSettle() {
        repeat(20) {
            if (!batchPresentations.hasActiveJobs) {
                return
            }
            delay(100L.milliseconds)
        }
    }

    suspend fun waitForQueuedTasksToAttachToBatch() {
        val pollCount = (
            DOWNLOAD_RECOVERY_QUEUE_ATTACH_GRACE_MS /
                DOWNLOAD_RECOVERY_QUEUE_ATTACH_POLL_MS
            ).coerceAtLeast(1)
        repeat(pollCount.toInt()) {
            if (batchPresentations.hasActiveJobs) {
                return
            }
            val currentTasks = taskStore.currentTasks()
            val hasQueuedTask = currentTasks.any { task ->
                task.status == DownloadStatus.QUEUED
            }
            val hasDownloadingTask = currentTasks.any { task ->
                task.status == DownloadStatus.DOWNLOADING
            }
            if (!hasQueuedTask || hasDownloadingTask) {
                return
            }
            delay(DOWNLOAD_RECOVERY_QUEUE_ATTACH_POLL_MS.milliseconds)
        }
    }

    fun hasBlockingActiveDownloadOperationsForRecovery(): Boolean {
        return hasRecoveryBlockingDownloadOperations(
            tasks = taskStore.currentTasks(),
            isSingleDownloading = taskStore.isSingleDownloading,
            hasActiveBatchJobs = batchPresentations.hasActiveJobs
        )
    }
}

internal interface DownloadBatchPresentationPort {
    fun findFastCachedDownloadedSong(
        context: Context,
        song: SongItem,
        catalogIndex: DownloadedSongCatalogIndex,
        observeReference: (String) -> ManagedDownloadReferenceLookup.Observation?
    ): DownloadedSong?
}
