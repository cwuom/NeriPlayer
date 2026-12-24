package moe.ouom.neriplayer.data.local.database.dao

/** 安卓那边是 Room 的查询结果，这里由曲库查询自己填 */
data class TrackMoodListeningRow(
    val identityKey: String,
    val source: String,
    val moods: String,
    val tags: String,
    val listenMs: Long
)
