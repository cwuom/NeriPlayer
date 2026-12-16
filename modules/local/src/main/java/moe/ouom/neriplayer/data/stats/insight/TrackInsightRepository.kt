package moe.ouom.neriplayer.data.stats.insight

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.dao.TrackInsightDao
import moe.ouom.neriplayer.data.local.database.entity.TrackInsightEntity
import moe.ouom.neriplayer.data.local.database.store.stats.readMoodListening
import moe.ouom.neriplayer.data.model.insight.InsightFusion
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.data.model.insight.coversAudio
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery

/** 问过之后得到的答案；[value] 为 null 表示该来源确认没有。 */
data class InsightAnswer<out T>(val value: T?)

/**
 * 某个来源对一首歌的记录。
 *
 * @property chorus null 表示还没问过，与“问过但没有”不同；[mood] 同理
 * @property subject 平台结论取自哪首曲目，本地分析为 null
 * @property audioMs 结论对应的录音时长
 */
data class TrackInsightRecord(
    val source: InsightSource,
    val chorus: InsightAnswer<TrackChorus>?,
    val mood: InsightAnswer<TrackMood>?,
    val subject: String? = null,
    val audioMs: Long? = null,
    val revision: Int,
    val updatedAt: Long
)

/**
 * 逐曲高潮与情绪记录。
 *
 * 两个来源各存一行，播放侧只管写，界面只管订阅；合成在读取时进行，切换来源立即生效。
 */
class TrackInsightRepository internal constructor(
    private val database: () -> NeriUserDataDatabase
) {
    private val dao: TrackInsightDao get() = database().trackInsightDao()

    /** [playingMs] 是实际播放的时长；高潮时间点只在录音版本一致时给出，null 表示不核对。 */
    fun observe(identityKey: String, preferred: InsightSource, playingMs: Long? = null): Flow<TrackInsight> =
        dao.observe(identityKey).map { rows -> rows.resolve(preferred, playingMs) }.distinctUntilChanged()

    /** 批量订阅列表可见行的情绪，没有记录的歌不出现在结果里。 */
    fun observeMoods(identityKeys: List<String>, preferred: InsightSource): Flow<Map<String, TrackMood>> {
        if (identityKeys.isEmpty()) return flowOf(emptyMap())
        return dao.observeAll(identityKeys.take(MAX_OBSERVED_KEYS)).map { rows ->
            buildMap {
                for ((key, candidates) in rows.groupBy(TrackInsightEntity::identityKey)) {
                    candidates.resolve(preferred).mood?.let { put(key, it) }
                }
            }
        }.distinctUntilChanged()
    }

    fun observeRevision(): Flow<Long> = dao.observeRevision().distinctUntilChanged()

    suspend fun find(identityKey: String, source: InsightSource): TrackInsightRecord? =
        dao.find(identityKey, source.storageKey)?.let { row ->
            val known = listOf(row).resolve(source)
            TrackInsightRecord(
                source = source,
                chorus = row.chorus?.let { InsightAnswer(known.chorus) },
                mood = row.moods?.let { InsightAnswer(known.mood) },
                subject = row.subject,
                audioMs = row.audioMs,
                revision = row.revision,
                updatedAt = row.updatedAt
            )
        }

    suspend fun forget(identityKey: String, source: InsightSource) = dao.delete(identityKey, source.storageKey)

    suspend fun save(identityKey: String, record: TrackInsightRecord) {
        val mood = record.mood?.value
        dao.upsert(
            TrackInsightEntity(
                identityKey = identityKey,
                source = record.source.storageKey,
                chorus = record.chorus?.let { TrackInsightCodec.encodeChorus(it.value) },
                moods = record.mood?.let { TrackInsightCodec.encodeMoods(mood?.moods.orEmpty()) },
                tags = TrackInsightCodec.encodeTags(mood?.tags.orEmpty()),
                bpm = mood?.bpm,
                subject = record.subject,
                audioMs = record.audioMs,
                revision = record.revision,
                updatedAt = record.updatedAt
            )
        )
    }

    suspend fun readMoodListening(query: PlaybackStatsQuery, preferred: InsightSource): MoodListeningInsights =
        database().readMoodListening(query, preferred, MOOD_TRACK_LIMIT)

    private fun List<TrackInsightEntity>.resolve(preferred: InsightSource, playingMs: Long? = null) = TrackInsight(
        chorus = InsightFusion.chorus(
            mapNotNull { it.chorusFor(playingMs) }, preferred, playingMs ?: firstNotNullOfOrNull { it.audioMs }
        ),
        mood = InsightFusion.mood(mapNotNull { it.moodOrNull() }, preferred)
    )

    private fun TrackInsightEntity.chorusFor(playingMs: Long?): TrackChorus? {
        val origin = sourceOrNull()?.takeIf { it.coversAudio(audioMs, playingMs) } ?: return null
        return TrackInsightCodec.decodeChorus(chorus.orEmpty(), origin)
    }

    private fun TrackInsightEntity.moodOrNull(): TrackMood? = sourceOrNull()?.let { origin ->
        TrackMood(TrackInsightCodec.decodeMoods(moods.orEmpty()), TrackInsightCodec.decodeTags(tags), bpm, origin)
    }

    private fun TrackInsightEntity.sourceOrNull(): InsightSource? = InsightSource.fromStorageKey(source)

    companion object {
        /** SQLite 单条语句的变量上限之内，列表同屏也远用不到这么多。 */
        private const val MAX_OBSERVED_KEYS = 500
        private const val MOOD_TRACK_LIMIT = 30

        @Volatile
        private var instance: TrackInsightRepository? = null

        fun getInstance(context: Context): TrackInsightRepository = instance ?: synchronized(this) {
            instance ?: context.applicationContext.let { app ->
                TrackInsightRepository({ NeriUserDataDatabase.getInstance(app) }).also { instance = it }
            }
        }
    }
}
