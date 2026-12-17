package moe.ouom.neriplayer.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/**
 * 一首歌在某个来源下的高潮与情绪记录。
 *
 * 每个来源各占一行：切换首选来源时不必重算，来源没有收录时也留下一行空结果，避免反复请求。
 * 不对 playback_stat 建外键，统计在恢复备份时会整表重写。
 */
@Entity(
    tableName = "track_insight",
    primaryKeys = ["identity_key", "source"],
    indices = [Index(value = ["updated_at"], name = "index_track_insight_updated_at")]
)
data class TrackInsightEntity(
    @ColumnInfo(name = "identity_key") val identityKey: String,
    val source: String,
    /** 编码后的高潮分段，主高潮在首位；空串表示确认没有，null 表示还没问过 */
    val chorus: String?,
    /** 编码后的情绪及占比，按占比降序；空串与 null 的区别同 [chorus] */
    val moods: String?,
    /** 换行分隔的原文标签 */
    val tags: String,
    val bpm: Int?,
    /** 平台结论取自哪首曲目；用户更换匹配后据此作废 */
    val subject: String?,
    /** 结论对应的录音时长，换了版本的音频不能沿用其中的时间点 */
    @ColumnInfo(name = "audio_ms") val audioMs: Long?,
    /** 产出这一行的算法或解析版本，落后时允许重算 */
    val revision: Int,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)
