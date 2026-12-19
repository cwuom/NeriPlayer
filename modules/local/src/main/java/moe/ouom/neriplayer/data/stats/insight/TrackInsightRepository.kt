package moe.ouom.neriplayer.data.stats.insight

import android.content.Context
import androidx.room.withTransaction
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
) {
    /** 本地第 3 至 5 版共用高潮算法，升级时只重算情绪和节拍 */
    fun reusableAt(targetRevision: Int): TrackInsightRecord? = when {
        revision == targetRevision -> this
        source == InsightSource.Netease && revision == 1 && targetRevision == 2 -> copy(revision = targetRevision)
        source == InsightSource.Local && revision in 3 until targetRevision && targetRevision <= 5 ->
            copy(revision = targetRevision, mood = null)
        else -> null
    }

    fun completedBy(known: TrackInsightRecord?): TrackInsightRecord {
        val previous = known?.reusableAt(revision) ?: return this
        if (!isContinuationOf(previous)) return this
        // 第 5 版只写高潮时保留旧情绪及其版本，即使后台刚补过高潮也要等情绪重算再升级
        if (source == InsightSource.Local && revision == 5 && chorus != null && mood == null && known.mood != null) {
            return copy(mood = known.mood, revision = known.revision)
        }
        // 只有高潮按时长过滤，补算情绪时沿用定位高潮的录音时长，避免容差逐次漂移
        val keepingChorus = chorus == null && previous.chorus != null
        return copy(
            chorus = chorus ?: previous.chorus,
            mood = mood ?: previous.mood,
            audioMs = if (keepingChorus) previous.audioMs ?: audioMs else audioMs
        )
    }

    /** 分析期间可能已有新答案写入，后台只补事务开始时仍缺的部分 */
    internal fun asSupplementTo(known: TrackInsightRecord?): TrackInsightRecord? {
        if (known == null) return this
        val previous = known.reusableAt(revision) ?: return takeIf { revision > known.revision }
        if (!isContinuationOf(previous)) return null
        if (source != InsightSource.Local) return this
        val newChorus = chorus.takeIf { previous.chorus == null }
        val newMood = mood.takeIf { previous.mood == null }
        if (newChorus == null && newMood == null) return null
        return copy(chorus = newChorus, mood = newMood)
    }

    private fun isContinuationOf(known: TrackInsightRecord): Boolean =
        source == known.source && subject == known.subject && source.coversAudio(known.audioMs, audioMs)
}

/**
 * 逐曲高潮与情绪记录。
 *
 * 两个来源各存一行，播放侧只管写，界面只管订阅；合成在读取时进行，切换来源立即生效。
 */
class TrackInsightRepository internal constructor(
    private val database: () -> NeriUserDataDatabase
) {
    private val dao: TrackInsightDao get() = database().trackInsightDao()

    /**
     * [subject] 是这首歌此刻对应的平台曲目，取自别的曲目的平台结论不会出现；
     * 用户刚更换或清除匹配时，旧的那一行还在库里。
     *
     * [playingMs] 是实际播放的时长；高潮时间点只在录音版本一致时给出，null 表示不核对。
     */
    fun observe(
        identityKey: String,
        preferred: InsightSource,
        subject: String? = null,
        playingMs: Long? = null
    ): Flow<TrackInsight> = dao.observe(identityKey).map { rows ->
        rows.filter { it.sourceOrNull() != InsightSource.Netease || it.subject == subject }.resolve(preferred, playingMs)
    }.distinctUntilChanged()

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

    /** 订阅时发出一次，之后记录库每次写入都再发一次；值本身没有含义。 */
    fun observeChanges(): Flow<Int> = dao.observeChanges()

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

    /**
     * 只写 [record] 里有的部分，为 null 的那一项保留库里原有的答案。
     *
     * 播放中的分析与充电时的后台分析可能同时处理同一首歌，各算各的一项，不能互相盖掉。
     * [overwrite] 为 false 时，库里已有另一版录音的结论就放弃写入。
     */
    suspend fun save(identityKey: String, record: TrackInsightRecord, overwrite: Boolean = true) =
        database().withTransaction {
            val known = find(identityKey, record.source)
            if (record.source == InsightSource.Local && known != null && known.revision > record.revision) {
                return@withTransaction
            }
            val update = if (overwrite) record else record.asSupplementTo(known) ?: return@withTransaction
            dao.upsert(update.completedBy(known).toEntity(identityKey))
        }

    private fun TrackInsightRecord.toEntity(identityKey: String) = TrackInsightEntity(
        identityKey = identityKey,
        source = source.storageKey,
        chorus = chorus?.let { TrackInsightCodec.encodeChorus(it.value) },
        moods = mood?.let { TrackInsightCodec.encodeMoods(it.value?.moods.orEmpty()) },
        tags = TrackInsightCodec.encodeTags(mood?.value?.tags.orEmpty()),
        bpm = mood?.value?.bpm,
        subject = subject,
        audioMs = audioMs,
        revision = revision,
        updatedAt = updatedAt
    )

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
