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
    /** 情绪读不出来时照样交出统计，不能因此同步不了、备份不了。 */
    suspend fun attach(tracks: List<SyncTrackStat>): List<SyncTrackStat> {
        if (tracks.isEmpty()) return tracks
        return attempt("read the moods found on this device") { withMoods(tracks) } ?: tracks
    }

    private suspend fun withMoods(tracks: List<SyncTrackStat>): List<SyncTrackStat> {
        val known = moodsOf(database().trackInsightDao().findAll(tracks.map(SyncTrackStat::identityKey)))
        return tracks.map { track -> known[track.identityKey]?.let { track.copy(moods = it) } ?: track }
    }

    /** 统计已经写好了，情绪没记成不影响它，下次同步再记。 */
    suspend fun learn(source: SyncPlaybackSource, matches: TrackMatches) = attempt(LEARNING) {
        source.openTracks().use { cursor ->
            while (true) {
                val page = cursor.nextPage()
                if (page.isEmpty()) break
                learnPage(offeredBy(page), matches)
            }
        }
    }

    suspend fun learn(tracks: List<SyncTrackStat>, matches: TrackMatches) = learnAll(offeredBy(tracks), matches)

    /**
     * 恢复备份时统计只能读一遍，先把读到的情绪留着，[restore] 成功了才记下来。
     *
     * 统计没恢复成的话，已有的收听记录不能平白换上备份里的情绪。
     */
    suspend fun learnAfter(source: SyncPlaybackSource, matches: TrackMatches, restore: suspend (SyncPlaybackSource) -> Unit) {
        val offered = ArrayList<OfferedMoods>()
        restore(object : SyncPlaybackSource by source {
            override fun openTracks(): SyncPlaybackCursor<SyncTrackStat> {
                val cursor = source.openTracks()
                return object : SyncPlaybackCursor<SyncTrackStat> by cursor {
                    override suspend fun nextPage() = cursor.nextPage().also { offered += offeredBy(it) }
                }
            }
        })
        learnAll(offered, matches)
    }

    private suspend fun learnAll(offered: List<OfferedMoods>, matches: TrackMatches) =
        offered.chunked(SYNC_PLAYBACK_PAGE_RECORDS).forEach { attempt(LEARNING) { learnPage(it, matches) } }

    /** 只留要用的两项，几万首歌也不占多少内存 */
    private fun offeredBy(tracks: List<SyncTrackStat>): List<OfferedMoods> =
        tracks.filter { it.moods.isNotEmpty() }.map { OfferedMoods(it.identityKey, it.moods) }

    private class OfferedMoods(val identityKey: String, val moods: List<SyncTrackMood>)

    private suspend fun <T> attempt(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NPLogger.w("TrackMoodExchange", "Failed to $what", error)
        null
    }

    private suspend fun learnPage(offered: List<OfferedMoods>, matches: TrackMatches) {
        if (offered.isEmpty()) return
        val database = database()
        database.withTransaction {
            val stored = database.trackInsightDao().findAll(offered.map(OfferedMoods::identityKey))
            val updates = updates(offered, stored, matches)
            if (updates.isNotEmpty()) {
                database.trackInsightDao().upsertAll(updates)
                TrackMoodRevision.advance(database)
            }
        }
    }

    private fun updates(
        offered: List<OfferedMoods>, stored: List<TrackInsightEntity>, matches: TrackMatches
    ): List<TrackInsightEntity> {
        val rows = stored.associateBy { it.identityKey to it.source }
        val known = moodsOf(stored)
        return offered.flatMap { track ->
            SyncTrackMoodPolicy.lessons(known[track.identityKey].orEmpty(), track.moods)
                .filter { matches.accept(track.identityKey, it) }
                .mapNotNull { it.appliedTo(rows[track.identityKey to it.source], track.identityKey) }
        }
    }

    private fun moodsOf(rows: List<TrackInsightEntity>): Map<String, List<SyncTrackMood>> =
        rows.groupBy(TrackInsightEntity::identityKey).mapValues { (_, own) ->
            SyncTrackMoodPolicy.normalize(own.map(TrackInsightEntity::toSyncMood))
        }

    private companion object {
        const val LEARNING = "keep the moods found on other devices"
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
