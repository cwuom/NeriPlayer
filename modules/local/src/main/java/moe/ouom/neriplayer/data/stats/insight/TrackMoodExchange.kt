package moe.ouom.neriplayer.data.stats.insight

import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity
import moe.ouom.neriplayer.data.local.database.entity.TrackInsightEntity
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.sync.SyncTrackMood
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.sync.merge.stats.SyncTrackMoodPolicy
import moe.ouom.neriplayer.data.sync.runtime.dataset.SYNC_PLAYBACK_PAGE_RECORDS
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackCursor
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackSource

/** 情绪跟着收听统计同步：带上这台设备认出来的，记下其他设备认出来的。 */
internal class TrackMoodExchange(private val database: () -> NeriUserDataDatabase) {
    suspend fun attach(tracks: List<SyncTrackStat>): List<SyncTrackStat> {
        if (tracks.isEmpty()) return tracks
        val known = moodsOf(database().trackInsightDao().findAll(tracks.map(SyncTrackStat::identityKey)))
        return tracks.map { track -> known[track.identityKey]?.let { track.copy(moods = it) } ?: track }
    }

    /** 统计已经写好了，情绪没记成不影响它，下次同步再记。 */
    suspend fun learn(source: SyncPlaybackSource) = attempt {
        source.openTracks().use { cursor ->
            while (true) {
                val page = cursor.nextPage()
                if (page.isEmpty()) break
                learnPage(page)
            }
        }
    }

    suspend fun learn(tracks: List<SyncTrackStat>) = tracks.chunked(SYNC_PLAYBACK_PAGE_RECORDS).forEach { attempt { learnPage(it) } }

    /** 恢复备份时统计只能读一遍，读到哪里就记到哪里。 */
    fun learning(source: SyncPlaybackSource): SyncPlaybackSource = object : SyncPlaybackSource by source {
        override fun openTracks(): SyncPlaybackCursor<SyncTrackStat> {
            val cursor = source.openTracks()
            return object : SyncPlaybackCursor<SyncTrackStat> by cursor {
                override suspend fun nextPage() = cursor.nextPage().also { learn(it) }
            }
        }
    }

    private suspend fun attempt(block: suspend () -> Unit) = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NPLogger.w("TrackMoodExchange", "Failed to keep the moods found on other devices", error)
    }

    private suspend fun learnPage(tracks: List<SyncTrackStat>) {
        val offered = tracks.filter { it.moods.isNotEmpty() }
        if (offered.isEmpty()) return
        val database = database()
        database.withTransaction {
            val stored = database.trackInsightDao().findAll(offered.map(SyncTrackStat::identityKey))
            val updates = updates(offered, stored)
            if (updates.isNotEmpty()) {
                database.trackInsightDao().upsertAll(updates)
                TrackMoodRevision.advance(database)
            }
        }
    }

    private fun updates(offered: List<SyncTrackStat>, stored: List<TrackInsightEntity>): List<TrackInsightEntity> {
        val rows = stored.associateBy { it.identityKey to it.source }
        val known = moodsOf(stored)
        return offered.flatMap { track ->
            SyncTrackMoodPolicy.lessons(known[track.identityKey].orEmpty(), track.moods)
                .mapNotNull { it.appliedTo(rows[track.identityKey to it.source], track.identityKey) }
        }
    }

    private fun moodsOf(rows: List<TrackInsightEntity>): Map<String, List<SyncTrackMood>> =
        rows.groupBy(TrackInsightEntity::identityKey).mapValues { (_, own) ->
            SyncTrackMoodPolicy.normalize(own.map(TrackInsightEntity::toSyncMood))
        }
}

/** 问过但没有、或还没问过的，都不带出去。 */
internal fun TrackInsightEntity.toSyncMood(): SyncTrackMood? =
    moods?.let { SyncTrackMood(source, it, tags, bpm, subject, revision) }?.takeIf(SyncTrackMoodPolicy::isAnswered)

/** 写入时间保留原样，空答案的有效期不能因此延长；换过匹配的、或者已经更新的那一行不动。 */
private fun SyncTrackMood.appliedTo(row: TrackInsightEntity?, identityKey: String): TrackInsightEntity? = when {
    row == null -> TrackInsightEntity(
        identityKey, source, chorus = null, moods, tags, bpm, subject, audioMs = null, revision, System.currentTimeMillis()
    )
    row.subject != subject || row.revision > revision -> null
    else -> row.keepingChorusAt(revision).copy(moods = moods, tags = tags, bpm = bpm, revision = revision)
}

/** 高潮不跟着同步。旧算法找的不能算成这一版的，留空就会重新找 */
private fun TrackInsightEntity.keepingChorusAt(target: Int): TrackInsightEntity {
    val origin = InsightSource.fromStorageKey(source)
    val kept = origin != null && TrackInsightRecord.keepsChorus(origin, revision, target)
    return if (kept) this else copy(chorus = null, audioMs = null)
}

/** 情绪每变一次就加一；同步前截取的统计带着情绪，靠它判断上次截取的还能不能用。 */
internal object TrackMoodRevision {
    private const val KEY = "track_insight_mood_revision"

    suspend fun read(database: NeriUserDataDatabase): Long =
        database.syncMetadataDao().getMigrationMetadata(KEY)?.value?.toLongOrNull() ?: 0L

    suspend fun advance(database: NeriUserDataDatabase) = database.syncMetadataDao().upsertMigrationMetadata(
        MigrationMetadataEntity(KEY, (read(database) + 1).toString(), System.currentTimeMillis())
    )
}
