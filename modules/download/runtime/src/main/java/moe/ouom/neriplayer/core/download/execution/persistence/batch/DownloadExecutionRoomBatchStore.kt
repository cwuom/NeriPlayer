package moe.ouom.neriplayer.core.download.execution.persistence.batch

import moe.ouom.neriplayer.core.download.execution.persistence.BatchMemberBinding
import moe.ouom.neriplayer.core.download.execution.persistence.BatchMemberMutation
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchRecoverySnapshot
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionNetworkPolicyCache
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomAccess
import moe.ouom.neriplayer.core.download.execution.persistence.SQLITE_IN_QUERY_CHUNK_SIZE
import moe.ouom.neriplayer.core.download.execution.persistence.nextPayloadUpdatedAt
import moe.ouom.neriplayer.core.download.execution.persistence.readSourceHintJson
import moe.ouom.neriplayer.core.download.execution.persistence.requestToJson
import moe.ouom.neriplayer.core.download.execution.persistence.toEntity
import android.content.Context
import androidx.room.withTransaction
import java.util.UUID
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.dao.DownloadBatchDao
import moe.ouom.neriplayer.data.local.database.dao.DownloadOperationDao
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchState
import moe.ouom.neriplayer.data.local.database.entity.DownloadOperationHeaderRow
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.normalizeDownloadOperationId
import moe.ouom.neriplayer.data.model.stableKey

internal class DownloadExecutionRoomBatchStore(
    private val access: DownloadExecutionRoomAccess,
    private val networkPolicyCache: DownloadExecutionNetworkPolicyCache
) {
    internal suspend fun createBatchSnapshotImpl(
        context: Context,
        songs: Collection<SongItem>,
        initiallyCompletedSongKeys: Set<String> = emptySet(),
        clearEpoch: Long = 0L,
        networkGeneration: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): DownloadBatchIdentity {
        val normalizedSongs = songs
            .map { song -> song to song.stableKey().trim() }
            .filter { (_, key) -> key.isNotBlank() }
            .distinctBy { (_, key) -> key }
            .map { (song, _) -> song }
        require(normalizedSongs.isNotEmpty()) { "songs must not be empty" }
        return database.withTransaction {
            val batchDao = database.downloadBatchDao()
            val previousGeneration = batchDao.findMaxGeneration() ?: 0L
            require(previousGeneration < Long.MAX_VALUE) {
                "download batch generation exhausted"
            }
            val identity = DownloadBatchIdentity(
                batchId = UUID.randomUUID().toString(),
                generation = (previousGeneration + 1L).coerceAtLeast(1L)
            )
            val completedKeys = initiallyCompletedSongKeys
                .map(String::trim)
                .filter(String::isNotBlank)
                .toSet()
            val members = normalizedSongs.mapIndexed { ordinal, song ->
                val stableKey = song.stableKey()
                val initiallyCompleted = stableKey in completedKeys
                DownloadBatchMemberEntity(
                    batchId = identity.batchId,
                    ordinal = ordinal,
                    stableKey = stableKey,
                    terminalBits = if (initiallyCompleted) {
                        DownloadBatchMemberTerminal.COMPLETED
                    } else {
                        DownloadBatchMemberTerminal.NONE
                    },
                    maxFractionMilli = if (initiallyCompleted) 1000 else 0,
                    initiallyCompleted = initiallyCompleted,
                    updatedAtMs = nowMs
                )
            }
            val batch = DownloadBatchEntity(
                batchId = identity.batchId,
                generation = identity.generation,
                totalCount = members.size,
                stateBits = DownloadBatchState.OPEN,
                clearEpoch = clearEpoch.coerceAtLeast(0L),
                networkGeneration = networkGeneration,
                updatedAtMs = nowMs,
                createdAtMs = nowMs
            )
            insertBatchSnapshotInTransaction(database, batch, members)
            if (members.all { member -> member.terminalBits != DownloadBatchMemberTerminal.NONE }) {
                batchDao.markCompletedIfAllMembersTerminal(
                    batchId = identity.batchId,
                    generation = identity.generation,
                    nowMs = nowMs
                )
            }
            identity
        }
    }

    internal suspend fun readOpenBatchSnapshotsImpl(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): List<DownloadBatchRecoverySnapshot> {
        val batchDao = database.downloadBatchDao()
        return database.withTransaction {
            batchDao.findOpenBatches().map { batch ->
                DownloadBatchRecoverySnapshot(
                    batch = batch,
                    members = batchDao.listMembers(batch.batchId)
                )
            }
        }
    }

    internal suspend fun findOpenBatchIdentitiesForStableKeysImpl(
        context: Context,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): List<DownloadBatchIdentity> {
        val keys = stableKeys.map(String::trim).filter(String::isNotBlank).toSet()
        if (keys.isEmpty()) return emptyList()
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            val batches = mutableListOf<DownloadBatchEntity>()
            for (keyChunk in keys.toList().chunked(SQLITE_IN_QUERY_CHUNK_SIZE)) {
                batches += dao.findOpenBatchesForStableKeys(keyChunk)
            }
            batches
                .distinctBy { batch -> batch.batchId to batch.generation }
                .map { batch ->
                    DownloadBatchIdentity(
                        batchId = batch.batchId,
                        generation = batch.generation
                    )
                }
        }
    }

    internal suspend fun findPendingStableKeysForOpenBatchesImpl(
        context: Context,
        identities: Collection<DownloadBatchIdentity>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Set<String> {
        val distinctIdentities = identities.distinct()
        if (distinctIdentities.isEmpty()) return emptySet()
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            buildSet {
                distinctIdentities.forEach { identity ->
                    addAll(
                        dao.listPendingStableKeysForOpenBatch(
                            batchId = identity.batchId,
                            generation = identity.generation
                        )
                    )
                }
            }
        }
    }

    internal suspend fun bindBatchMemberOperationsImpl(
        context: Context,
        identity: DownloadBatchIdentity,
        bindings: Collection<BatchMemberBinding>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val normalizedBindings = bindings.mapNotNull { binding ->
            val key = binding.stableKey.trim().takeIf(String::isNotBlank) ?: return@mapNotNull null
            val operationId = normalizeDownloadOperationId(binding.operationId)
                ?: return@mapNotNull null
            BatchMemberBinding(key, operationId, binding.attemptId?.takeIf { it > 0L })
        }.distinctBy { binding -> binding.stableKey }
        if (normalizedBindings.isEmpty()) return 0
        return database.withTransaction {
            val operationDao = database.downloadOperationDao()
            val batchDao = database.downloadBatchDao()
            if (batchDao.findBatch(identity.batchId, identity.generation) == null) {
                return@withTransaction 0
            }
            normalizedBindings.count { binding ->
                val header = operationDao.findHeader(binding.operationId)
                if (
                    header == null ||
                        header.stableKey != binding.stableKey ||
                        header.batchId != identity.batchId ||
                        header.batchGeneration != identity.generation
                ) {
                    false
                } else {
                    batchDao.bindMemberOperationCAS(
                        batchId = identity.batchId,
                        batchGeneration = identity.generation,
                        stableKey = binding.stableKey,
                        operationId = binding.operationId,
                        attemptId = binding.attemptId,
                        nowMs = nowMs
                    ) > 0
                }
            }
        }
    }

    internal suspend fun attachBatchIdentityImpl(
        context: Context,
        identity: DownloadBatchIdentity,
        requests: Collection<DownloadExecutionRequest>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val distinctRequests = requests
            .asSequence()
            .filter { request -> request.song.stableKey().isNotBlank() }
            .distinctBy(DownloadExecutionRequest::operationId)
            .toList()
        if (distinctRequests.isEmpty()) return 0
        val persistedNetworkPolicies = mutableListOf<Triple<String, Boolean, Long>>()
        val boundMemberCount = database.withTransaction {
            val operationDao = database.downloadOperationDao()
            val batchDao = database.downloadBatchDao()
            val batch = batchDao.findBatch(identity.batchId, identity.generation)
            if (batch == null || batch.stateBits and DownloadBatchState.OPEN == 0 ||
                batch.stateBits and (DownloadBatchState.CLEARING or DownloadBatchState.TERMINAL_MASK) != 0
            ) {
                return@withTransaction 0
            }
            val headers = distinctRequests.map(DownloadExecutionRequest::operationId)
                .chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
                .flatMap { operationIds -> operationDao.findAllHeadersByOperationIds(operationIds) }
                .associateBy(DownloadOperationHeaderRow::operationId)
            val members = distinctRequests.map { it.song.stableKey() }
                .chunked(SQLITE_IN_QUERY_CHUNK_SIZE)
                .flatMap { keys -> batchDao.findMembersByStableKeys(identity.batchId, keys) }
                .associateBy(DownloadBatchMemberEntity::stableKey)
                .toMutableMap()
            var boundMembers = 0
            distinctRequests.forEach { request ->
                val stableKey = request.song.stableKey()
                val header = headers[request.operationId] ?: return@forEach
                if (attachBatchMember(
                        operationDao, batchDao, identity, request, header, stableKey, members, persistedNetworkPolicies, nowMs
                    )
                ) {
                    boundMembers++
                }
            }
            boundMembers
        }
        persistedNetworkPolicies.forEach { (operationId, requiresWifiNetwork, updatedAtMs) ->
            networkPolicyCache.put(operationId, requiresWifiNetwork, updatedAtMs)
        }
        return boundMemberCount
    }

    private suspend fun attachBatchMember(
        operationDao: DownloadOperationDao,
        batchDao: DownloadBatchDao,
        identity: DownloadBatchIdentity,
        request: DownloadExecutionRequest,
        header: DownloadOperationHeaderRow,
        stableKey: String,
        members: MutableMap<String, DownloadBatchMemberEntity>,
        persistedNetworkPolicies: MutableList<Triple<String, Boolean, Long>>,
        nowMs: Long
    ): Boolean {
        if (header.stableKey != stableKey) return false
        val member = members[stableKey] ?: return false
        if (member.terminalBits != DownloadBatchMemberTerminal.NONE ||
            member.operationId != null && member.operationId != request.operationId
        ) {
            return false
        }
        if (header.batchId == identity.batchId && header.batchGeneration == identity.generation &&
            member.operationId == request.operationId &&
            (request.attemptId == null || request.attemptId == member.attemptId)
        ) {
            // 已绑定成员的重复确认只读身份，避免再次搬运歌词等完整载荷
            return true
        }
        val existingRequest = readSourceHintJson(operationDao, header)
            ?.let { sourceHintJson ->
                access.requestFromEntity(header.toEntity(sourceHintJson))
            }
        val effectiveAttemptId = (existingRequest?.attemptId ?: request.attemptId)
            ?.takeIf { it > 0L }
        if (member.attemptId != null && member.attemptId != effectiveAttemptId) {
            return false
        }
        val existingBatchId = existingRequest?.batchId ?: header.batchId
        val existingBatchGeneration =
            existingRequest?.batchGeneration ?: header.batchGeneration
        var operationIdentityWritten = false
        val operationBoundToTarget = when {
            existingBatchId == null && existingBatchGeneration == null -> {
                val payloadUpdatedAtMs = nextPayloadUpdatedAt(
                    previousUpdatedAtMs = header.updatedAtMs,
                    requestedAtMs = nowMs
                )
                val bound = operationDao.bindBatchIdentityIfUnbound(
                    operationId = request.operationId,
                    stableKey = stableKey,
                    batchId = identity.batchId,
                    batchGeneration = identity.generation,
                    sourceHintJson = requestToJson(
                        (existingRequest ?: request).copy(
                            batchId = identity.batchId,
                            batchGeneration = identity.generation
                        )
                    ).toString(),
                    updatedAtMs = payloadUpdatedAtMs
                ) > 0
                if (bound) {
                    operationIdentityWritten = true
                    persistedNetworkPolicies += Triple(
                        request.operationId,
                        (existingRequest ?: request).requiresWifiNetwork,
                        payloadUpdatedAtMs
                    )
                }
                bound
            }

            existingBatchId == identity.batchId &&
                existingBatchGeneration == identity.generation -> true

            else -> false
        }
        if (!operationBoundToTarget) {
            // 一个 operation 只能归属一个批次。不能把旧批次的 operation
            // 再挂到新批次，否则同一回调会同时推进两个批次
            return false
        }
        val changed = batchDao.bindMemberOperationCAS(
            batchId = identity.batchId,
            batchGeneration = identity.generation,
            stableKey = stableKey,
            operationId = request.operationId,
            attemptId = effectiveAttemptId,
            nowMs = nowMs
        )
        if (changed == 0) {
            check(!operationIdentityWritten) {
                "download operation lost its batch member during binding"
            }
            return false
        }
        members[stableKey] = member.copy(
            operationId = request.operationId,
            attemptId = effectiveAttemptId
        )
        return true
    }

    internal suspend fun prepareBatchMembersForTransferImpl(
        context: Context,
        identity: DownloadBatchIdentity,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val keys = stableKeys.map(String::trim).filter(String::isNotBlank).distinct()
        if (keys.isEmpty()) return 0
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            val batch = dao.findBatch(identity.batchId, identity.generation)
            if (
                batch == null ||
                    batch.stateBits and DownloadBatchState.OPEN == 0 ||
                    batch.stateBits and DownloadBatchState.CLEARING != 0 ||
                    batch.stateBits and DownloadBatchState.TERMINAL_MASK != 0
            ) {
                return@withTransaction 0
            }
            keys.sumOf { stableKey ->
                dao.clearInitialMemberCompletionCAS(
                    batchId = identity.batchId,
                    stableKey = stableKey,
                    nowMs = nowMs
                )
            }
        }
    }

    internal suspend fun markBatchMembersForOperationImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        attemptId: Long?,
        terminalBits: Int,
        fractionMilli: Int = 0,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        require(terminalBits in DownloadBatchMemberTerminal.VALID_BITS)
        require(terminalBits != DownloadBatchMemberTerminal.NONE)
        val normalizedOperationId = normalizeDownloadOperationId(operationId) ?: return 0
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return 0
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            val incomingAttemptId = attemptId?.takeIf { it > 0L }
            var changed = 0
            dao.findMembersByOperation(normalizedOperationId)
                .filter { member ->
                    member.stableKey == normalizedKey &&
                        (incomingAttemptId == null ||
                            member.attemptId == null ||
                            member.attemptId == incomingAttemptId)
                }
                .forEach { member ->
                    // operation 身份已经限定了批次边界；恢复回调缺少 attempt 时，
                    // 使用成员自身的 attempt 让 DAO 的 CAS 仍能命中旧版行
                    val effectiveAttemptId = member.attemptId ?: incomingAttemptId
                    changed += dao.markMemberTerminalCAS(
                        batchId = member.batchId,
                        stableKey = member.stableKey,
                        operationId = normalizedOperationId,
                        attemptId = effectiveAttemptId,
                        terminalBits = terminalBits,
                        fraction = if (terminalBits == DownloadBatchMemberTerminal.COMPLETED) {
                            1000
                        } else {
                            maxOf(member.maxFractionMilli, fractionMilli.coerceIn(0, 1000))
                        },
                        nowMs = nowMs
                    )
                    dao.findBatchById(member.batchId)?.let { batch ->
                        dao.markCompletedIfAllMembersTerminal(
                            batchId = batch.batchId,
                            generation = batch.generation,
                            nowMs = nowMs
                        )
                    }
                }
            changed
        }
    }

    internal suspend fun markBatchMemberTerminalImpl(
        context: Context,
        identity: DownloadBatchIdentity,
        stableKey: String,
        operationId: String,
        attemptId: Long?,
        terminalBits: Int,
        fractionMilli: Int = 1000,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): BatchMemberMutation {
        require(terminalBits in DownloadBatchMemberTerminal.VALID_BITS) {
            "invalid batch member terminal bits"
        }
        require(terminalBits != DownloadBatchMemberTerminal.NONE) {
            "terminal bits must not be NONE"
        }
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return BatchMemberMutation.STALE
        val normalizedOperationId = normalizeDownloadOperationId(operationId)
            ?: return BatchMemberMutation.STALE
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            if (dao.findBatch(identity.batchId, identity.generation) == null) {
                return@withTransaction BatchMemberMutation.MISSING
            }
            val normalizedAttemptId = attemptId?.takeIf { it > 0L }
            val updated = dao.markMemberTerminalCAS(
                batchId = identity.batchId,
                stableKey = normalizedKey,
                operationId = normalizedOperationId,
                attemptId = normalizedAttemptId,
                terminalBits = terminalBits,
                fraction = fractionMilli.coerceIn(0, 1000),
                nowMs = nowMs
            )
            val result = if (updated > 0) {
                BatchMemberMutation.APPLIED
            } else {
                val current = dao.findMember(identity.batchId, normalizedKey)
                if (
                    current?.operationId == normalizedOperationId &&
                        current.attemptId == normalizedAttemptId &&
                        current.terminalBits == terminalBits
                ) {
                    BatchMemberMutation.IDEMPOTENT
                } else {
                    BatchMemberMutation.STALE
                }
            }
            if (result == BatchMemberMutation.APPLIED || result == BatchMemberMutation.IDEMPOTENT) {
                dao.markCompletedIfAllMembersTerminal(
                    batchId = identity.batchId,
                    generation = identity.generation,
                    nowMs = nowMs
                )
            }
            result
        }
    }

    internal suspend fun insertBatchSnapshotInTransaction(
        database: NeriUserDataDatabase,
        batch: DownloadBatchEntity,
        members: List<DownloadBatchMemberEntity>
    ) {
        require(members.size == batch.totalCount) {
            "batch member count does not match total count"
        }
        require(members.map { member -> member.stableKey }.toSet().size == members.size) {
            "batch members must have unique stable keys"
        }
        require(members.map { member -> member.ordinal }.toSet().size == members.size) {
            "batch members must have unique ordinals"
        }
        require(members.map { member -> member.ordinal }.sorted() == members.indices.toList()) {
            "batch member ordinals must be contiguous"
        }
        require(members.all { member -> member.batchId == batch.batchId }) {
            "batch member belongs to a different batch"
        }
        database.downloadBatchDao().insertBatch(batch)
        database.downloadBatchDao().insertMembers(members)
    }

    internal suspend fun markMembersCompletedForOperationInTransaction(
        database: NeriUserDataDatabase,
        operationId: String,
        stableKey: String,
        attemptId: Long?
    ) {
        val dao = database.downloadBatchDao()
        val incomingAttemptId = attemptId?.takeIf { it > 0L }
        dao.findMembersByOperation(operationId)
            .filter { member ->
                member.stableKey == stableKey &&
                    (incomingAttemptId == null ||
                        member.attemptId == null ||
                        member.attemptId == incomingAttemptId)
            }
            .forEach { member ->
                val memberAttemptId = member.attemptId ?: incomingAttemptId
                dao.markMemberTerminalCAS(
                    batchId = member.batchId,
                    stableKey = member.stableKey,
                    operationId = operationId,
                    attemptId = memberAttemptId,
                    terminalBits = DownloadBatchMemberTerminal.COMPLETED,
                    fraction = 1000,
                    nowMs = System.currentTimeMillis()
                )
                dao.findBatchById(member.batchId)?.let { batch ->
                    dao.markCompletedIfAllMembersTerminal(
                        batchId = batch.batchId,
                        generation = batch.generation,
                        nowMs = System.currentTimeMillis()
                    )
                }
            }
    }

    /** Compatibility overload used by migration fixtures and focused tests. */
    suspend fun createBatchSnapshot(
        context: Context,
        batch: DownloadBatchEntity,
        members: List<DownloadBatchMemberEntity>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ) = database.withTransaction {
        insertBatchSnapshotInTransaction(database, batch, members)
    }
}
