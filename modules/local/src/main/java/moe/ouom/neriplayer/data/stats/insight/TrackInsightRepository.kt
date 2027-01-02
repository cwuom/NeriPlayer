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
import moe.ouom.neriplayer.data.local.database.store.stats.toDomain
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightFusion
import moe.ouom.neriplayer.data.model.insight.InsightRevision
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackInsight
import moe.ouom.neriplayer.data.model.insight.coversAudio
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.toPlaybackStatsSongItem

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
    /** 升级时能留下的部分：平台的都留，本地只留高潮，情绪和节拍要重算 */
    fun reusableAt(targetRevision: Int): TrackInsightRecord? = when {
        revision == targetRevision -> this
        !keepsChorus(source, revision, targetRevision) -> null
        source == InsightSource.Netease -> copy(revision = targetRevision)
        else -> copy(revision = targetRevision, mood = null)
    }

    fun completedBy(known: TrackInsightRecord?): TrackInsightRecord {
        val previous = known?.reusableAt(revision) ?: return this
        if (!isContinuationOf(previous)) return this
        // 只写高潮时保留旧情绪及其版本，等情绪重算再升级
        if (source == InsightSource.Local && revision in 5..LOCAL_REVISION &&
            chorus != null && mood == null && known.mood != null
        ) {
            return copy(mood = known.mood, revision = known.revision)
        }
        // 只有高潮按时长过滤，补算情绪时沿用定位高潮的录音时长，避免容差逐次漂移
        val keepingChorus = chorus == null && previous.chorus != null
        val merged = copy(
            chorus = chorus ?: previous.chorus,
            mood = mood ?: previous.mood,
            audioMs = if (keepingChorus) previous.audioMs ?: audioMs else audioMs
        )
        if (source != InsightSource.Netease) return merged
        val keptEmptyChorus = chorus == null && previous.hasEmptyChorus
        val keptEmptyMood = mood == null && previous.hasEmptyMood
        if (!keptEmptyChorus && !keptEmptyMood) return merged
        // 同一行只有一个时间，补查另一项不能让旧空答案重新获得十四天有效期
        return if ((hasEmptyChorus || hasEmptyMood) && updatedAt - previous.updatedAt > EMPTY_ANSWER_TTL_MS) {
            // 两项都为空时只保留刚确认的一项，已到期的那项下次再问
            this
        } else {
            merged.copy(updatedAt = previous.updatedAt)
        }
    }

    private val hasEmptyChorus get() = chorus != null && chorus.value == null
    private val hasEmptyMood get() = mood != null && mood.value?.moods.isNullOrEmpty()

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

    internal fun isContinuationOf(known: TrackInsightRecord): Boolean =
        source == known.source && subject == known.subject && source.coversAudio(known.audioMs, audioMs)

    companion object {
        const val LOCAL_REVISION = InsightRevision.LOCAL
        const val EMPTY_ANSWER_TTL_MS = 14L * 24 * 60 * 60 * 1000

        /** 本地第 3 至 6 版共用高潮算法，平台的第 2 版只改了情绪 */
        internal fun keepsChorus(source: InsightSource, from: Int, to: Int): Boolean = from == to || when (source) {
            InsightSource.Netease -> from == 1 && to == 2
            InsightSource.Local -> from in 3 until to && to <= LOCAL_REVISION
        }
    }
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

    /** 所有分析过的歌的情绪与曲风，键是歌曲身份 */
    suspend fun readAllMoods(preferred: InsightSource): Map<String, TrackMood> = buildMap {
        for ((key, rows) in dao.findAllMoods().groupBy(TrackInsightEntity::identityKey)) {
            InsightFusion.mood(rows.mapNotNull { it.moodOrNull() }, preferred)?.let { put(key, it) }
        }
    }

    /** 听过又分析过的歌，连同各自的身份，最近听的在前 */
    suspend fun readPlayedWithMood(): List<Pair<String, SongItem>> =
        dao.findPlayedWithMood().map { it.identityKey to it.toDomain().toPlaybackStatsSongItem() }

    /** 订阅时发出一次，之后记录库每次写入都再发一次；值本身没有含义。 */
    fun observeChanges(): Flow<Int> = dao.observeChanges()

    suspend fun find(identityKey: String, source: InsightSource): TrackInsightRecord? =
        dao.find(identityKey, source.storageKey)?.toRecord(source)

    private fun TrackInsightEntity.toRecord(origin: InsightSource): TrackInsightRecord {
        val known = listOf(this).resolve(origin)
        return TrackInsightRecord(
            source = origin,
            chorus = chorus?.let { InsightAnswer(known.chorus) },
            mood = moods?.let { InsightAnswer(known.mood) },
            subject = subject,
            audioMs = audioMs,
            revision = revision,
            updatedAt = updatedAt
        )
    }

    /**
     * 换过或清除了匹配，旧曲目的平台结论作废。
     *
     * 留一行记着现在对应的 [subject]：其他设备上旧匹配的情绪同步过来时，靠它认出说的不是这首。
     */
    suspend fun rematch(identityKey: String, subject: String?, now: Long) = database().withTransaction {
        val stored = dao.find(identityKey, InsightSource.Netease.storageKey)
        val unasked = TrackInsightRecord(InsightSource.Netease, null, null, subject, revision = InsightRevision.NETEASE, updatedAt = now)
        dao.upsert(unasked.toEntity(identityKey))
        if (stored?.toSyncMood() != null) TrackMoodRevision.advance(database())
    }

    /**
     * 只写 [record] 里有的部分，为 null 的那一项保留库里原有的答案。
     *
     * 播放中的分析与充电时的后台分析可能同时处理同一首歌，各算各的一项，不能互相盖掉。
     * [overwrite] 为 false 时，库里已有另一版录音的结论就放弃写入。
     */
    suspend fun save(identityKey: String, record: TrackInsightRecord, overwrite: Boolean = true) =
        database().withTransaction {
            val stored = dao.find(identityKey, record.source.storageKey)
            val known = stored?.toRecord(record.source)
            if (record.source == InsightSource.Local && known != null && known.revision > record.revision) {
                return@withTransaction
            }
            val update = if (overwrite) record else record.asSupplementTo(known) ?: return@withTransaction
            val merged = update.completedBy(known)
            val entity = merged.toEntity(identityKey)
            // 情绪需要重试时，保留同一录音已有的曲风与速度
            val metadata = stored?.takeIf {
                merged.source == InsightSource.Netease && merged.mood == null && known != null && merged.isContinuationOf(known)
            }
            val updated = if (metadata == null) entity else entity.copy(tags = metadata.tags, bpm = metadata.bpm)
            dao.upsert(updated)
            if (updated.toSyncMood() != stored?.toSyncMood()) TrackMoodRevision.advance(database())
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
