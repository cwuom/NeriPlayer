package moe.ouom.neriplayer.data.local.database.store.stats


import java.time.Instant
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.UUID
import moe.ouom.neriplayer.data.stats.listeningDayStart
import moe.ouom.neriplayer.data.stats.recordedZone
import moe.ouom.neriplayer.data.stats.PlaybackStatsDeltaPolicy
import java.io.IOException
import java.security.MessageDigest
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsSnapshotEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsPendingDeltaEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatsEventReceiptEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackListeningIntervalEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.toEntity
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.PlaybackStatsPage
import moe.ouom.neriplayer.data.stats.PlaybackStatsSummary
import moe.ouom.neriplayer.data.stats.PlaybackStatsCursor
import moe.ouom.neriplayer.data.stats.playbackListeningHours
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.dao.stats.PlaybackBucketHoursRow
import moe.ouom.neriplayer.data.local.database.dao.stats.PlaybackStatsSnapshotDao
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatBucketEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatCounterShardEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatDailyCounterShardEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatEntity
import moe.ouom.neriplayer.data.model.stats.PlaybackStatBucket
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsSyncCounterSnapshot
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackCounterShard
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackHours
import moe.ouom.neriplayer.data.stats.insight.TrackMoodRevision

internal data class PlaybackStatsRoomSnapshot(
    val stats: List<TrackStat>,
    val dailyStats: List<PlaybackStatBucket>,
    val counterSnapshot: PlaybackStatsSyncCounterSnapshot,
    val counterEpochStartedAt: Long,
    val clearedAt: Long
)

internal data class PlaybackStatsCaptureStamp(
    val state: PlaybackStatsRoomState,
    val journalSequence: Long,
    val databaseInstance: String,
    val moodRevision: Long = 0L
)

internal class PlaybackStatsRoomStore(
    internal val database: NeriUserDataDatabase
) {
    suspend fun readIfRoomPrimary(): PlaybackStatsRoomSnapshot? {
        return database.withTransaction {
            if (database.syncMetadataDao()
                .getMigrationMetadata(CUTOVER_STATE_METADATA_KEY)
                ?.value != ROOM_PRIMARY_STATE
            ) {
                null
            } else {
                readSnapshot()
            }
        }
    }

    suspend fun importLegacyAndPromote(
        stats: List<TrackStat>,
        dailyStats: List<PlaybackStatBucket>,
        counterSnapshot: PlaybackStatsSyncCounterSnapshot,
        counterEpochStartedAt: Long,
        clearedAt: Long,
        now: Long = System.currentTimeMillis()
    ) {
        replaceAll(
            stats = stats,
            dailyStats = dailyStats,
            counterSnapshot = counterSnapshot,
            counterEpochStartedAt = counterEpochStartedAt,
            clearedAt = clearedAt,
            now = now
        )
    }

    suspend fun replaceAll(
        stats: List<TrackStat>,
        dailyStats: List<PlaybackStatBucket>,
        counterSnapshot: PlaybackStatsSyncCounterSnapshot,
        counterEpochStartedAt: Long,
        clearedAt: Long,
        now: Long = System.currentTimeMillis()
    ) {
        database.withTransaction {
            val dao = database.playbackStatsDao()
            val storedHours = dao.storedBucketHours().associateBy { it.dayStartAt to it.identityKey }
            dao.deleteAllDailyCounterShards()
            dao.deleteAllCounterShards()
            dao.deleteAllBuckets()
            dao.deleteAllStats()
            insertAll(
                stats = stats,
                dailyStats = dailyStats,
                counterSnapshot = counterSnapshot,
                storedHours = storedHours,
                clearedAt = clearedAt
            )
            markRoomPrimary(
                clearedAt = clearedAt,
                counterEpochStartedAt = counterEpochStartedAt,
                now = now
            )
        }
    }

    suspend fun writeIncremental(
        previousStats: List<TrackStat>,
        nextStats: List<TrackStat>,
        previousDailyStats: List<PlaybackStatBucket>,
        nextDailyStats: List<PlaybackStatBucket>,
        previousCounterSnapshot: PlaybackStatsSyncCounterSnapshot,
        counterSnapshot: PlaybackStatsSyncCounterSnapshot,
        counterEpochStartedAt: Long,
        clearedAt: Long,
        now: Long = System.currentTimeMillis()
    ) {
        val previousByKey = previousStats.associateBy(TrackStat::identityKey)
        val nextByKey = nextStats.associateBy(TrackStat::identityKey)
        val previousDailyByKey = previousDailyStats.groupBy(PlaybackStatBucket::identityKey)
        val nextDailyByKey = nextDailyStats.groupBy(PlaybackStatBucket::identityKey)
        val counterChangedKeys = changedCounterIdentityKeys(previousCounterSnapshot, counterSnapshot)
        val changedKeys = (previousByKey.keys + nextByKey.keys +
            previousDailyByKey.keys + nextDailyByKey.keys + counterChangedKeys)
            .filter { key ->
                previousByKey[key] != nextByKey[key] ||
                    previousDailyByKey[key] != nextDailyByKey[key] ||
                    key in counterChangedKeys
            }
            .toSet()

        database.withTransaction {
            val dao = database.playbackStatsDao()
            val storedHours = mutableMapOf<Pair<Long, String>, PlaybackBucketHoursRow>()
            changedKeys.asSequence().writeBatches { chunk ->
                dao.storedBucketHoursForTracks(chunk).associateByTo(storedHours) { it.dayStartAt to it.identityKey }
                dao.deleteDailyCounterShards(chunk)
                dao.deleteCounterShards(chunk)
                dao.deleteBuckets(chunk)
                dao.deleteStats(chunk.filter { it !in nextByKey })
            }
            changedKeys
                .asSequence()
                .filter { it in nextByKey }
                .chunked(PLAYBACK_STATS_WRITE_BATCH_SIZE)
                .forEach { chunk ->
                    val chunkBuckets = chunk.asSequence().flatMap { nextDailyByKey[it].orEmpty().asSequence() }
                    chunk.asSequence().mapNotNull(nextByKey::get)
                        .map(TrackStat::toEntity)
                        .writeBatches(dao::upsertStats)
                    chunkBuckets.map { it.toEntity(storedHours[it.dayStartAt to it.identityKey], clearedAt) }
                        .writeBatches(dao::upsertBuckets)
                    chunk.asSequence()
                        .flatMap { key ->
                            counterSnapshot.trackShards(key).asSequence().map { shard ->
                                shard.toTrackEntity(key)
                            }
                        }
                        .writeBatches(dao::upsertCounterShards)
                    chunkBuckets
                        .flatMap { bucket ->
                            counterSnapshot.dailyShards(
                                dayStartAt = bucket.dayStartAt,
                                identityKey = bucket.identityKey
                            ).asSequence().map { shard ->
                                shard.toDailyEntity(
                                    dayStartAt = bucket.dayStartAt,
                                    identityKey = bucket.identityKey
                                )
                            }
                        }
                        .writeBatches(dao::upsertDailyCounterShards)
                }
            markRoomPrimary(
                clearedAt = clearedAt,
                counterEpochStartedAt = counterEpochStartedAt,
                now = now
            )
        }
    }

    suspend fun commitLegacyFallback(writeSnapshot: () -> Boolean): Boolean {
        return database.withTransaction {
            if (!writeSnapshot()) return@withTransaction false
            currentCoroutineContext().ensureActive()
            markLegacyJsonPrimary()
            true
        }
    }

    suspend fun markLegacyJsonPrimary(now: Long = System.currentTimeMillis()) {
        database.syncMetadataDao().upsertMigrationMetadata(
            metadata(CUTOVER_STATE_METADATA_KEY, LEGACY_JSON_STATE, now)
        )
    }

    private suspend fun readSnapshot(): PlaybackStatsRoomSnapshot {
        val dao = database.playbackStatsDao()
        val stats = dao.getStats().map(PlaybackStatEntity::toDomain)
        val buckets = dao.getBuckets().map(PlaybackStatBucketEntity::toDomain)
        val trackShards = dao.getCounterShards()
            .groupBy(PlaybackStatCounterShardEntity::identityKey)
            .mapValues { (_, shards) ->
                shards.map(PlaybackStatCounterShardEntity::toDomain)
            }
        val dailyShards = dao.getDailyCounterShards()
            .groupBy { it.dayStartAt to it.identityKey }
            .mapKeys { (key, _) ->
                PlaybackStatsSyncCounterSnapshot.dailyCounterKey(
                    dayStartAt = key.first,
                    identityKey = key.second
                )
            }
            .mapValues { (_, shards) ->
                shards.map(PlaybackStatDailyCounterShardEntity::toDomain)
            }
        val clearedAt = database.syncMetadataDao()
            .getMigrationMetadata(CLEARED_AT_METADATA_KEY)
            ?.value
            ?.toLongOrNull()
            ?.coerceAtLeast(0L)
            ?: 0L
        val counterEpochStartedAt = database.syncMetadataDao()
            .getMigrationMetadata(COUNTER_EPOCH_METADATA_KEY)
            ?.value
            ?.toLongOrNull()
            ?.coerceAtLeast(0L)
            ?: clearedAt
        return PlaybackStatsRoomSnapshot(
            stats = stats,
            dailyStats = buckets,
            counterSnapshot = PlaybackStatsSyncCounterSnapshot(
                trackShardsByIdentity = trackShards,
                dailyShardsByBucketKey = dailyShards
            ),
            counterEpochStartedAt = counterEpochStartedAt,
            clearedAt = clearedAt
        )
    }

    private suspend fun insertAll(
        stats: List<TrackStat>,
        dailyStats: List<PlaybackStatBucket>,
        counterSnapshot: PlaybackStatsSyncCounterSnapshot,
        storedHours: Map<Pair<Long, String>, PlaybackBucketHoursRow>,
        clearedAt: Long
    ) {
        val statKeys = stats.mapTo(mutableSetOf(), TrackStat::identityKey)
        val validBuckets = dailyStats.asSequence().filter { it.identityKey in statKeys }
        val dao = database.playbackStatsDao()
        stats.asSequence().map(TrackStat::toEntity).writeBatches(dao::upsertStats)
        validBuckets.map { it.toEntity(storedHours[it.dayStartAt to it.identityKey], clearedAt) }
            .writeBatches(dao::upsertBuckets)
        stats.asSequence()
            .flatMap { stat ->
                counterSnapshot.trackShards(stat.identityKey).asSequence().map { shard ->
                    shard.toTrackEntity(stat.identityKey)
                }
            }
            .writeBatches(dao::upsertCounterShards)
        validBuckets
            .flatMap { bucket ->
                counterSnapshot.dailyShards(
                    dayStartAt = bucket.dayStartAt,
                    identityKey = bucket.identityKey
                ).asSequence().map { shard ->
                    shard.toDailyEntity(
                        dayStartAt = bucket.dayStartAt,
                        identityKey = bucket.identityKey
                    )
                }
            }
            .writeBatches(dao::upsertDailyCounterShards)
    }

    private suspend fun markRoomPrimary(
        clearedAt: Long,
        counterEpochStartedAt: Long,
        now: Long
    ) {
        val stats = database.playbackStatsDao()
        if (clearedAt > readLong(CLEARED_AT_METADATA_KEY)) {
            stats.clearHoursBeforeEpoch(clearedAt)
            stats.clearIntervalsBeforeEpoch(clearedAt)
        }
        stats.deleteOrphanHours()
        stats.deleteOrphanIntervals()
        database.syncMetadataDao().upsertMigrationMetadata(
            metadata(CUTOVER_STATE_METADATA_KEY, ROOM_PRIMARY_STATE, now)
        )
        database.syncMetadataDao().upsertMigrationMetadata(
            metadata(IMPORT_SCHEMA_METADATA_KEY, "1", now)
        )
        database.syncMetadataDao().upsertMigrationMetadata(
            metadata(CLEARED_AT_METADATA_KEY, clearedAt.coerceAtLeast(0L).toString(), now)
        )
        database.syncMetadataDao().upsertMigrationMetadata(
            metadata(
                COUNTER_EPOCH_METADATA_KEY,
                counterEpochStartedAt.coerceAtLeast(0L).toString(),
                now
            )
        )
        advanceRevision(now)
    }

    private fun metadata(key: String, value: String, now: Long) =
        moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity(
            key = key,
            value = value,
            updatedAt = now
        )

    // 播放进度等也写这张元数据表，每写一次 Room 都会重发，版本没变就不必让统计页重算
    val revisionFlow: Flow<Long> = database.playbackStatsDao().observeRevision()
        .map { it?.toLongOrNull() ?: 0L }.distinctUntilChanged()

    val clearedAtFlow: Flow<Long> = database.playbackStatsDao().observeClearedAt()
        .distinctUntilChanged().map { stored ->
            if (stored == null) 0L else stored.toLongOrNull()?.takeIf { it >= 0 }
                ?: throw IOException("Invalid playback statistics clear metadata")
        }

    suspend fun readPrimaryState(): PlaybackStatsRoomState? = database.withTransaction {
        when (val marker = database.syncMetadataDao().getMigrationMetadata(CUTOVER_STATE_METADATA_KEY)?.value) {
            ROOM_PRIMARY_STATE -> readState()
            null, LEGACY_JSON_STATE -> null
            else -> throw IOException("Unknown playback statistics primary marker: $marker")
        }
    }

    suspend fun readConfirmedCaptureStamp(): PlaybackStatsCaptureStamp = database.withTransaction {
        val state = readPrimaryState() ?: throw IOException("Playback capture requires the Room primary store")
        if (database.playbackStatsSnapshotDao().pendingDeltaCount() != 0L) {
            throw IOException("Playback capture contains pending journal entries")
        }
        val stored = database.syncMetadataDao().getMigrationMetadata(CAPTURE_DATABASE_INSTANCE_KEY)?.value
        val instance = stored ?: UUID.randomUUID().toString().also {
            database.syncMetadataDao().upsertMigrationMetadata(metadata(CAPTURE_DATABASE_INSTANCE_KEY, it, System.currentTimeMillis()))
        }
        if (runCatching { UUID.fromString(instance).toString() }.getOrNull() != instance) {
            throw IOException("Invalid playback capture database instance")
        }
        PlaybackStatsCaptureStamp(state, readLong(JOURNAL_SEQUENCE_METADATA_KEY), instance, TrackMoodRevision.read(database))
    }

    private suspend fun readState(): PlaybackStatsRoomState {
        val clearedAt = readLong(CLEARED_AT_METADATA_KEY)
        return PlaybackStatsRoomState(readLong(REVISION_METADATA_KEY), clearedAt, readLong(COUNTER_EPOCH_METADATA_KEY, clearedAt))
    }

    private suspend fun readLong(key: String, default: Long = 0): Long {
        val stored = database.syncMetadataDao().getMigrationMetadata(key)?.value ?: return default
        return stored.toLongOrNull()?.takeIf { it >= 0 } ?: throw IOException("Invalid playback statistics metadata: $key")
    }

    private suspend fun advanceRevision(now: Long = System.currentTimeMillis()) {
        val previous = readLong(REVISION_METADATA_KEY)
        check(previous < Long.MAX_VALUE) { "Playback statistics revision exhausted" }
        database.syncMetadataDao().upsertMigrationMetadata(metadata(REVISION_METADATA_KEY, (previous + 1).toString(), now))
    }

    suspend fun beginLegacyImport(): PlaybackStatsSnapshotEntity {
        val id = UUID.randomUUID().toString()
        return createOwnedSnapshot(id) {
            val state = readState()
            PlaybackStatsSnapshotEntity(id, state.revision, 0, 0, System.currentTimeMillis(), false, snapshotOwnerProcessId)
        }
    }

    suspend fun readTrack(identityKey: String): TrackStat? = database.playbackStatsDao().getTrack(identityKey)?.toDomain()

    /** 分批查询，避免长歌单超过 SQLite 绑定参数上限 */
    suspend fun readTracks(identityKeys: Collection<String>): Map<String, TrackStat> {
        if (identityKeys.isEmpty()) return emptyMap()
        val dao = database.playbackStatsDao()
        return identityKeys.distinct().chunked(TRACK_LOOKUP_CHUNK_SIZE)
            .flatMap { dao.tracksByKeys(it) }
            .associate { it.identityKey to it.toDomain() }
    }

    suspend fun checkCapturedRevision(expectedRevision: Long): Boolean = database.withTransaction {
        val state = checkNotNull(readPrimaryState()) { "Playback statistics are unavailable" }
        state.revision == expectedRevision && database.playbackStatsSnapshotDao().pendingDeltaCount() == 0L
    }

    suspend fun freezeSnapshot(): PlaybackStatsSnapshotEntity {
        val id = UUID.randomUUID().toString()
        return createOwnedSnapshot(id, copyPrimary = true) {
            val state = checkNotNull(readPrimaryState()) { "Playback statistics are not initialized" }
            check(database.playbackStatsSnapshotDao().pendingDeltaCount() == 0L) { "Playback statistics have pending deltas" }
            PlaybackStatsSnapshotEntity(id, state.revision, state.clearedAt, state.counterEpochStartedAt, System.currentTimeMillis(), true, snapshotOwnerProcessId)
        }
    }

    suspend fun beginDiffSnapshot(clearedAt: Long): PlaybackStatsSnapshotEntity {
        val id = UUID.randomUUID().toString()
        return createOwnedSnapshot(id) {
            val state = checkNotNull(readPrimaryState()) { "Playback statistics are not initialized" }
            check(database.playbackStatsSnapshotDao().pendingDeltaCount() == 0L) { "Playback statistics have pending deltas" }
            val barrier = maxOf(state.clearedAt, clearedAt)
            PlaybackStatsSnapshotEntity(id, state.revision, barrier, maxOf(state.counterEpochStartedAt, barrier),
                System.currentTimeMillis(), false, snapshotOwnerProcessId, isDiff = true)
        }
    }

    private suspend fun createOwnedSnapshot(id: String, copyPrimary: Boolean = false, create: suspend () -> PlaybackStatsSnapshotEntity): PlaybackStatsSnapshotEntity {
        try {
            return database.withTransaction {
                val snapshot = create()
                val dao = database.playbackStatsSnapshotDao()
                dao.upsertSnapshot(snapshot)
                if (copyPrimary) {
                    dao.freezeTrack(id)
                    dao.freezeBucket(id)
                    dao.freezeCounter(id)
                    dao.freezeDailyCounter(id)
                }
                snapshot
            }
        } catch (error: Exception) {
            // 事务已经提交但返回前取消时，仍知道自己创建的副本身份
            withContext(NonCancellable) {
                try { releaseSnapshot(id) } catch (cleanup: Exception) { error.addSuppressed(cleanup) }
            }
            throw error
        }
    }

    suspend fun cleanupAbandonedSnapshots() {
        while (true) {
            val ids = database.playbackStatsSnapshotDao().abandonedSnapshotIds(snapshotOwnerProcessId, 32)
            if (ids.isEmpty()) return
            ids.forEach { releaseSnapshot(it) }
        }
    }

    suspend fun readFrozenTracks(id: String, after: String?, limit: Int): List<TrackStat> {
        require(limit in 1..256)
        return database.playbackStatsSnapshotDao().trackPage(id, after, limit).map { it.stat.toEntity().toDomain() }
    }

    suspend fun commitFrozenSnapshot(id: String, expectedRevision: Long): Boolean = database.withTransaction {
        val snapshot = checkNotNull(database.playbackStatsSnapshotDao().getSnapshot(id)) { "Playback snapshot no longer exists" }
        check(!snapshot.isDiff) { "A playback diff cannot replace the complete primary store" }
        check(snapshot.sealed) { "Playback snapshot is incomplete" }
        if (readState().revision != expectedRevision || database.playbackStatsSnapshotDao().pendingDeltaCount() != 0L) return@withTransaction false
        val dao = database.playbackStatsDao()
        dao.deleteAllDailyCounterShards()
        dao.deleteAllCounterShards()
        dao.deleteAllBuckets()
        dao.deleteAllStats()
        val staged = database.playbackStatsSnapshotDao()
        staged.publishTrack(id)
        staged.publishBucket(id)
        staged.publishCounter(id)
        staged.publishDailyCounter(id)
        markRoomPrimary(snapshot.clearedAt, snapshot.counterEpochStartedAt, System.currentTimeMillis())
        true
    }

    suspend fun commitDiffSnapshot(id: String, expectedRevision: Long): Boolean = database.withTransaction {
        val staged = database.playbackStatsSnapshotDao()
        val snapshot = requireSealedDiff(staged, id)
        val current = checkNotNull(readPrimaryState()) { "Playback statistics are unavailable" }
        if (current.revision != expectedRevision || staged.pendingDeltaCount() != 0L) return@withTransaction false
        if (!snapshot.movesBarrierOf(current) && !staged.hasDiffRows(id)) return@withTransaction true
        publishDiff(staged, id)
        markRoomPrimary(snapshot.clearedAt, snapshot.counterEpochStartedAt, System.currentTimeMillis())
        true
    }

    private suspend fun requireSealedDiff(staged: PlaybackStatsSnapshotDao, id: String): PlaybackStatsSnapshotEntity {
        val snapshot = checkNotNull(staged.getSnapshot(id)) { "Playback diff no longer exists" }
        check(snapshot.isDiff && snapshot.sealed) { "Playback diff is incomplete" }
        return snapshot
    }

    private fun PlaybackStatsSnapshotEntity.movesBarrierOf(state: PlaybackStatsRoomState): Boolean =
        clearedAt != state.clearedAt || counterEpochStartedAt != state.counterEpochStartedAt

    private suspend fun publishDiff(staged: PlaybackStatsSnapshotDao, id: String) {
        staged.applyBucketTombstones(id)
        staged.applyTrackTombstones(id)
        staged.deleteReplacedDailyCounters(id)
        staged.deleteReplacedCounters(id)
        staged.updateDiffTracks(id)
        staged.insertDiffTracks(id)
        staged.updateDiffBuckets(id)
        staged.insertDiffBuckets(id)
        staged.publishCounter(id)
        staged.publishDailyCounter(id)
    }

    suspend fun releaseSnapshot(id: String) = database.withTransaction {
        val dao = database.playbackStatsSnapshotDao()
        dao.deleteBucketTombstones(id)
        dao.deleteTrackTombstones(id)
        dao.deleteDailyCounter(id)
        dao.deleteCounter(id)
        dao.deleteBucket(id)
        dao.deleteTrack(id)
        dao.deleteSnapshot(id)
    }

    suspend fun enqueueDelta(eventId: String, trackJson: String, listenedMs: Long, playCountIncrement: Int?, playedAt: Long,
        deviceId: String, observedClearedAt: Long? = null, observeCurrentClear: Boolean = false,
        playedZone: String? = null): Boolean = database.withTransaction {
        require(observedClearedAt == null || observedClearedAt >= 0)
        val payloadHash = playbackDeltaPayloadHash(trackJson, listenedMs, playCountIncrement, playedAt, observedClearedAt, playedZone)
        if (isRecordedEvent(eventId, payloadHash)) return@withTransaction false
        val state = checkNotNull(readPrimaryState()) { "Playback statistics are unavailable" }
        val sequence = readLong(JOURNAL_SEQUENCE_METADATA_KEY)
        check(sequence < Long.MAX_VALUE) { "Playback journal sequence exhausted" }
        val admission = admitPlaybackDelta(state.clearedAt, playedAt, observedClearedAt, observeCurrentClear)
        val delta = PlaybackStatsPendingDeltaEntity(eventId, sequence + 1, trackJson, listenedMs, playCountIncrement,
            playedAt, admission.epochStartedAt, deviceId, playedZone)
        database.playbackStatsSnapshotDao().insertReceipt(PlaybackStatsEventReceiptEntity(eventId, playedAt, payloadHash))
        if (admission.accepted) database.playbackStatsSnapshotDao().insertPendingDelta(delta)
        database.syncMetadataDao().upsertMigrationMetadata(metadata(JOURNAL_SEQUENCE_METADATA_KEY, delta.sequence.toString(), playedAt))
        pruneEventReceipts()
        true
    }

    private suspend fun isRecordedEvent(eventId: String, payloadHash: String): Boolean {
        val receipt = database.playbackStatsSnapshotDao().receipt(eventId) ?: return false
        if (receipt.payloadHash != payloadHash) throw IOException("Playback event identity reused with different content")
        return true
    }

    private suspend fun pruneEventReceipts() {
        database.playbackStatsSnapshotDao().pruneCompletedReceipts(RETAINED_EVENT_RECEIPTS)
    }

    suspend fun pendingDeltas(): List<PlaybackStatsPendingDeltaEntity> = database.playbackStatsSnapshotDao().pendingDeltas(32)
    suspend fun pendingDeltaCount(): Long = database.playbackStatsSnapshotDao().pendingDeltaCount()

    suspend fun applyDelta(delta: PlaybackStatsPendingDeltaEntity, identityKey: String, update: (PlaybackStatsDeltaRows) -> PlaybackStatsDeltaRows) = database.withTransaction {
        if (database.playbackStatsSnapshotDao().pendingDelta(delta.id) == null) return@withTransaction
        val dao = database.playbackStatsDao()
        val state = readState()
        if (delta.epochStartedAt < state.clearedAt) {
            database.playbackStatsSnapshotDao().deletePendingDelta(delta.id)
            pruneEventReceipts()
            return@withTransaction
        }
        val zone = delta.recordedZone()
        val day = listeningDayStart(delta.playedAt, zone)
        val current = PlaybackStatsDeltaRows(
            dao.getTrack(identityKey), dao.getBucket(day, identityKey),
            dao.getOwnedCounter(identityKey, delta.deviceId, delta.epochStartedAt),
            dao.getOwnedDailyCounter(day, identityKey, delta.deviceId, delta.epochStartedAt)
        )
        val rows = update(current)
        val track = checkNotNull(rows.track)
        val bucket = checkNotNull(rows.bucket)
        val daily = checkNotNull(rows.dailyCounter)
        dao.upsertStats(listOf(track))
        dao.upsertCounterShards(listOf(checkNotNull(rows.counter)))
        // a flush at midnight may have time only on the previous day and no play count on the new day
        if (zone == null || delta.playedAt > day || daily.playCount > (current.dailyCounter?.playCount ?: 0)) {
            dao.upsertBuckets(listOf(bucket))
            dao.upsertDailyCounterShards(listOf(daily))
        }
        if (zone != null) {
            val start = delta.playedAt - delta.listenedMs
            var boundary = day
            while (boundary > start) {
                val lastPlayed = boundary - 1
                val previousDay = listeningDayStart(lastPlayed, zone)
                val duration = boundary - maxOf(start, previousDay)
                val (earlierBucket, earlierDaily) = PlaybackStatsDeltaPolicy.dailyRows(
                    delta, track, previousDay, duration, 0, lastPlayed,
                    dao.getBucket(previousDay, identityKey),
                    dao.getOwnedDailyCounter(previousDay, identityKey, delta.deviceId, delta.epochStartedAt)
                )
                dao.upsertBuckets(listOf(earlierBucket))
                dao.upsertDailyCounterShards(listOf(earlierDaily))
                boundary = previousDay
            }
            for (hour in playbackListeningHours(delta.playedAt, delta.listenedMs, zone)) {
                dao.appendListeningInterval(PlaybackListeningIntervalEntity(
                    identityKey = identityKey, startAt = hour.startAt, endAt = hour.startAt + hour.durationMs,
                    localHour = hour.localHour, epochStartedAt = delta.epochStartedAt,
                    recordedLocalDate = Instant.ofEpochMilli(hour.startAt).atZone(zone).toLocalDate().toString()
                ))
            }
        }
        database.playbackStatsSnapshotDao().deletePendingDelta(delta.id)
        pruneEventReceipts()
        advanceRevision(delta.playedAt)
    }

    suspend fun clear(now: Long): PlaybackStatsRoomState = database.withTransaction {
        val previous = readState()
        check(previous.clearedAt < Long.MAX_VALUE) { "Playback clear clock exhausted" }
        val barrier = maxOf(now, previous.clearedAt + 1)
        val dao = database.playbackStatsDao()
        database.playbackStatsSnapshotDao().deleteAllPendingDeltas()
        pruneEventReceipts()
        dao.deleteAllStats()
        markRoomPrimary(barrier, barrier, now)
        readState()
    }

    suspend fun removeTracks(keys: Set<String>) = database.withTransaction {
        val dao = database.playbackStatsDao()
        keys.asSequence().chunked(500).forEach {
            dao.deleteTrackHours(it)
            dao.deleteTrackIntervals(it)
            dao.deleteStats(it)
        }
        if (keys.isNotEmpty()) advanceRevision()
    }

    suspend fun readHourlyListening(query: PlaybackStatsQuery): List<Long> = database.withTransaction {
        val dao = database.playbackStatsDao()
        val sql = PlaybackStatsSqlQuery(query, dao.hasBuckets())
        val hours = LongArray(24)
        dao.queryHourlyListening(sql.hourlyListening()).forEach { hours[it.localHour] = it.listenedMs }
        addSyncedHourTotals(sql, hours)
        hours.toList()
    }

    suspend fun readSummary(query: PlaybackStatsQuery): PlaybackStatsSummary {
        return database.withTransaction {
            val hasBuckets = database.playbackStatsDao().hasBuckets()
            val hasStats = database.playbackStatsDao().hasStats()
            val sql = PlaybackStatsSqlQuery(query, hasBuckets, database.playbackStatsDao().hasLegacyStats())
            val totals = database.playbackStatsDao().querySummary(sql.summary())
            PlaybackStatsSummary(totals.trackCount, totals.totalPlayCount, totals.totalListenMs, sql.usesLegacyBreakdown && hasStats, hasStats)
        }
    }

    suspend fun readPage(query: PlaybackStatsQuery, after: PlaybackStatsCursor?, limit: Int, before: Boolean = false): PlaybackStatsPage {
        require(limit in 1..256)
        return database.withTransaction {
            val sql = PlaybackStatsSqlQuery(query, database.playbackStatsDao().hasBuckets())
            val rows = database.playbackStatsDao().queryStats(sql.page(after, limit + 1, before)).map(PlaybackStatEntity::toDomain)
            if (before) sql.pageBefore(rows, after, limit) else sql.pageAfter(rows, after, limit)
        }
    }

    /** [rows] holds one extra row past [limit] when another page exists in the read direction. */
    private fun PlaybackStatsSqlQuery.pageAfter(rows: List<TrackStat>, after: PlaybackStatsCursor?, limit: Int): PlaybackStatsPage {
        val page = rows.take(limit)
        return PlaybackStatsPage(page, cursorIf(rows.size > limit, page.lastOrNull()), cursorIf(after != null, page.firstOrNull()))
    }

    private fun PlaybackStatsSqlQuery.pageBefore(rows: List<TrackStat>, before: PlaybackStatsCursor?, limit: Int): PlaybackStatsPage {
        val page = rows.take(limit).asReversed()
        return PlaybackStatsPage(page, cursorIf(before != null, page.lastOrNull()), cursorIf(rows.size > limit, page.firstOrNull()))
    }

    private fun PlaybackStatsSqlQuery.cursorIf(present: Boolean, stat: TrackStat?): PlaybackStatsCursor? =
        if (present) stat?.let(::cursor) else null

    companion object {
        // 播放器按顺序重试最早未确认事件，后续事件不能越过它；持久待处理增量另外保留全部回执
        const val RETAINED_EVENT_RECEIPTS = 256
        const val REVISION_METADATA_KEY = "playback_stats_revision"
        const val JOURNAL_SEQUENCE_METADATA_KEY = "playback_stats_journal_sequence"
        const val CUTOVER_STATE_METADATA_KEY = "playback_stats_cutover_state"
        const val IMPORT_SCHEMA_METADATA_KEY = "playback_stats_import_schema"
        const val CLEARED_AT_METADATA_KEY = "playback_stats_cleared_at"
        const val COUNTER_EPOCH_METADATA_KEY = "playback_stats_counter_epoch"
        const val CAPTURE_DATABASE_INSTANCE_KEY = "playback_stats_capture_database_instance"
        const val ROOM_PRIMARY_STATE = "room_primary"
        const val LEGACY_JSON_STATE = "legacy_json"
    }
}

private const val PLAYBACK_STATS_WRITE_BATCH_SIZE = 500
private const val TRACK_LOOKUP_CHUNK_SIZE = 500

internal data class PlaybackDeltaAdmission(val accepted: Boolean, val epochStartedAt: Long)

internal fun admitPlaybackDelta(clearedAt: Long, playedAt: Long, observedClearedAt: Long?, observeCurrentClear: Boolean): PlaybackDeltaAdmission {
    // 新事件以已观察代次判断先后；没有代次的旧导入仍按原始时间保守处理
    val eventEpoch = observedClearedAt ?: clearedAt.takeIf { observeCurrentClear }
    return PlaybackDeltaAdmission((eventEpoch ?: playedAt) >= clearedAt, maxOf(clearedAt, eventEpoch ?: 0))
}

private fun playbackDeltaPayloadHash(trackJson: String, listenedMs: Long, playCountIncrement: Int?, playedAt: Long,
    observedClearedAt: Long?, playedZone: String?): String {
    val original = "$trackJson|$listenedMs|$playCountIncrement|$playedAt|$observedClearedAt"
    val payload = if (playedZone == null) original else "$original|$playedZone"
    return MessageDigest.getInstance("SHA-256")
        .digest(payload.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

private suspend fun <T> Sequence<T>.writeBatches(write: suspend (List<T>) -> Unit) {
    // 按数据库行分批，单曲的日桶或因果分片也不能一次展开到内存
    chunked(PLAYBACK_STATS_WRITE_BATCH_SIZE).forEach { batch ->
        currentCoroutineContext().ensureActive()
        write(batch)
    }
}

private fun identityKeyFromDailyCounterKey(key: String): String {
    return key.substringAfter('|', missingDelimiterValue = key)
}

private fun changedCounterIdentityKeys(
    previous: PlaybackStatsSyncCounterSnapshot,
    next: PlaybackStatsSyncCounterSnapshot
): Set<String> = linkedSetOf<String>().apply {
    (previous.trackShardsByIdentity.keys.asSequence() + next.trackShardsByIdentity.keys.asSequence()).forEach { key ->
        if (previous.trackShards(key) != next.trackShards(key)) add(key)
    }
    // 直接比较每个桶键，避免为每首曲目重新过滤全部日桶
    (previous.dailyShardsByBucketKey.keys.asSequence() + next.dailyShardsByBucketKey.keys.asSequence()).forEach { key ->
        if (previous.dailyShardsByBucketKey[key] != next.dailyShardsByBucketKey[key]) add(identityKeyFromDailyCounterKey(key))
    }
}

internal fun PlaybackStatEntity.toDomain(): TrackStat {
    return TrackStat(
        id = id,
        name = name,
        artist = artist,
        album = album,
        albumId = albumId,
        coverUrl = coverUrl,
        durationMs = durationMs,
        totalListenMs = totalListenMs,
        playCount = playCount,
        lastPlayedAt = lastPlayedAt,
        firstPlayedAt = firstPlayedAt,
        mediaUri = mediaUri,
        localFilePath = localFilePath,
        localFileName = localFileName,
        customName = customName,
        customArtist = customArtist,
        customCoverUrl = customCoverUrl,
        identityKey = identityKey
    )
}

private fun PlaybackStatBucket.toEntity(previous: PlaybackBucketHoursRow?, clearedAt: Long): PlaybackStatBucketEntity =
    toEntity().copy(
        hourlyTotals = SyncPlaybackHours.merge(previous?.hourlyTotals, hourlyTotals, clearedAt),
        localHourlyTotals = SyncPlaybackHours.merge(previous?.localHourlyTotals, clearedAt = clearedAt)
    )

internal fun PlaybackStatBucketEntity.toDomain(): PlaybackStatBucket {
    return PlaybackStatBucket(
        dayStartAt = dayStartAt,
        recordedLocalDate = recordedLocalDate,
        hourlyTotals = hourlyTotals,
        id = id,
        name = name,
        artist = artist,
        album = album,
        albumId = albumId,
        coverUrl = coverUrl,
        durationMs = durationMs,
        totalListenMs = totalListenMs,
        playCount = playCount,
        lastPlayedAt = lastPlayedAt,
        firstPlayedAt = firstPlayedAt,
        mediaUri = mediaUri,
        localFilePath = localFilePath,
        localFileName = localFileName,
        customName = customName,
        customArtist = customArtist,
        customCoverUrl = customCoverUrl,
        identityKey = identityKey
    )
}

internal fun PlaybackStatCounterShardEntity.toDomain(): SyncPlaybackCounterShard {
    return SyncPlaybackCounterShard(
        deviceId = deviceId,
        epochStartedAt = epochStartedAt,
        totalListenMs = totalListenMs,
        playCount = playCount,
        firstPlayedAt = firstPlayedAt,
        lastPlayedAt = lastPlayedAt
    )
}

internal fun PlaybackStatDailyCounterShardEntity.toDomain(): SyncPlaybackCounterShard {
    return SyncPlaybackCounterShard(
        deviceId = deviceId,
        recordedLocalDate = recordedLocalDate,
        epochStartedAt = epochStartedAt,
        totalListenMs = totalListenMs,
        playCount = playCount,
        firstPlayedAt = firstPlayedAt,
        lastPlayedAt = lastPlayedAt
    )
}

internal fun SyncPlaybackCounterShard.toTrackEntity(
    identityKey: String
): PlaybackStatCounterShardEntity {
    return PlaybackStatCounterShardEntity(
        identityKey = identityKey,
        deviceId = deviceId,
        epochStartedAt = epochStartedAt,
        totalListenMs = totalListenMs,
        playCount = playCount,
        firstPlayedAt = firstPlayedAt,
        lastPlayedAt = lastPlayedAt
    )
}

internal fun SyncPlaybackCounterShard.toDailyEntity(
    dayStartAt: Long,
    identityKey: String
): PlaybackStatDailyCounterShardEntity {
    return PlaybackStatDailyCounterShardEntity(
        dayStartAt = dayStartAt,
        recordedLocalDate = recordedLocalDate,
        identityKey = identityKey,
        deviceId = deviceId,
        epochStartedAt = epochStartedAt,
        totalListenMs = totalListenMs,
        playCount = playCount,
        firstPlayedAt = firstPlayedAt,
        lastPlayedAt = lastPlayedAt
    )
}

private val snapshotOwnerProcessId = UUID.randomUUID().toString()
