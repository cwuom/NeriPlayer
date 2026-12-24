package moe.ouom.neriplayer.kmp.library

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncTrackMood
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.sync.merge.stats.SyncTrackMoodPolicy

/*
 * 情绪跟着收听统计同步，合并规则和安卓是同一份。
 *
 * 其他设备认出来的原样存在统计里，这台设备用得上的再记进 track_insights，和自己认出来的一起显示。
 */

/** 给准备同步出去的统计带上这台设备认出来的情绪。每一项是歌曲的键和它的统计 */
internal fun Database.Session.withOwnMoods(stats: List<Pair<String, SyncTrackStat>>): List<SyncTrackStat> {
    val own = storedMoods(stats.map { it.first })
    return stats.map { (key, stat) ->
        // 别的平台的歌自己不问网易云，那一条是同步来的，统计里已经有了
        val found = own[key].orEmpty().filter { it.source == InsightSource.Local.storageKey || it.subject != null }
        if (found.isEmpty()) stat else stat.copy(moods = SyncTrackMoodPolicy.merge(stat.moods, found))
    }
}

/** 从刚合并好的统计里，把这台设备还没有的情绪记下来。返回有没有记下新的 */
internal fun Database.Session.learnMoods(identities: List<String>, now: Long): Boolean {
    if (identities.isEmpty()) return false
    val offered = query("SELECT song_key, payload FROM track_stats WHERE identity IN (${places(identities)})", *identities.toTypedArray()) { row ->
        row.getText(0) to MoodsOnly.serializer().unpack(row.getBlob(1))?.moods.orEmpty()
    }.filter { it.second.isNotEmpty() }
    val own = storedMoods(offered.map { it.first })
    var learned = false
    for ((key, moods) in offered) {
        val subjects by lazy { neteaseSubjects(key) }
        val usable = moods.filter { it.source != InsightSource.Netease.storageKey || subjects.isEmpty() || it.subject in subjects }
        val known = own[key].orEmpty().map { mine -> mine.copy(subject = usable.firstOrNull { it.source == mine.source }?.subject) }
        for (mood in SyncTrackMoodPolicy.lessons(known, usable)) {
            save(key, mood, now)
            learned = true
        }
    }
    return learned
}

/** 高潮和写入时间保留原样，那是这台设备自己问来的 */
private fun Database.Session.save(songKey: String, mood: SyncTrackMood, now: Long) = execute(
    "INSERT INTO track_insights(song_key, source, moods, tags, bpm, audio_ms, revision, updated_at) VALUES (?, ?, ?, ?, ?, 0, ?, ?) " +
        "ON CONFLICT(song_key, source) DO UPDATE SET moods = excluded.moods, tags = excluded.tags, bpm = excluded.bpm, revision = excluded.revision " +
        // 更新的版本给出的空结论不带出去，上面比不到它，在这里挡住
        "WHERE excluded.revision >= track_insights.revision",
    songKey, mood.source, mood.moods, mood.tags, mood.bpm ?: 0, mood.revision, now
)

private fun Database.Session.storedMoods(songKeys: List<String>): Map<String, List<SyncTrackMood>> = if (songKeys.isEmpty()) emptyMap() else query(
    "SELECT song_key, source, moods, tags, bpm, revision FROM track_insights WHERE moods IS NOT NULL AND song_key IN (${places(songKeys)})", *songKeys.toTypedArray()
) { row ->
    val key = row.getText(0)
    val source = row.getText(1)
    key to SyncTrackMood(
        source, row.getText(2), row.getText(3), row.getLong(4).toInt().takeIf { it > 0 },
        subject = if (source == InsightSource.Netease.storageKey) neteaseId(key) else null, revision = row.getLong(5).toInt()
    )
}.groupBy({ it.first }, { it.second }).mapValues { SyncTrackMoodPolicy.normalize(it.value) }

private fun neteaseId(songKey: String): String? = songKey.removePrefix("netease:").takeIf { it != songKey }

/**
 * 这首歌现在对应着哪首网易云曲目，不知道时为空。
 *
 * 匹配和情绪各自合并，同步来的可能是新匹配配着旧匹配的情绪。同一首歌可能在几张歌单里，都算
 */
private fun Database.Session.neteaseSubjects(songKey: String): Set<String> {
    neteaseId(songKey)?.let { return setOf(it) }
    val edit = storedEdit(songKey)?.takeIf { it.lyricRevision > 0 }?.edit
    matchedId(edit?.lyricSource, edit?.lyricSongId)?.let { return setOf(it) }
    return query("SELECT sync FROM playlist_items WHERE song_key = ? UNION ALL SELECT sync FROM history WHERE song_key = ?", songKey, songKey) { row ->
        row.blobOrNull(0)?.let { SyncSong.serializer().unpack(it) }?.let { matchedId(it.matchedLyricSource, it.matchedSongId) }
    }.filterNotNull().toSet()
}

private fun matchedId(source: String?, id: String?): String? =
    id?.takeIf { source == MusicPlatform.CLOUD_MUSIC.name && (it.toLongOrNull() ?: 0L) > 0L }

private fun places(values: List<String>) = values.joinToString { "?" }

/** 只解出情绪这一项 */
@Serializable
private class MoodsOnly(@ProtoNumber(17) val moods: List<SyncTrackMood> = emptyList())
