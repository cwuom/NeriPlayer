package moe.ouom.neriplayer.core.player.queue.heartbeat

import moe.ouom.neriplayer.data.model.DISLIKE_ARTIST_ID_PREFIX
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.dislikeArtistKey

/**
 * 播放队列判定所需的条目字段，由 runtime 从存储模型映射
 */
interface DislikeBlockingRule {
    val key: String
    val target: DislikeTarget

    /** 标记时记下的歌手名。歌曲条目没有 */
    val artistName: String?
    val suppressCount: Int?
    val suppressUsed: Int
    val blockUntilMs: Long?
    val permanent: Boolean
}

enum class DislikeTarget {
    SONG,
    ARTIST,
}

/** 与模型层 DislikeEntry 使用同一判定规则，缺省策略持续拦截 */
fun DislikeBlockingRule.isBlockingAt(nowMs: Long): Boolean {
    if (permanent) return true
    val withinCount = suppressCount?.let { suppressUsed < it } ?: true
    val withinDate = blockUntilMs?.let { nowMs < it } ?: true
    return withinCount && withinDate
}

/**
 * 按身份键建好索引的名单，判定一首歌要不要拦都从这里走
 *
 * 名单可以有上千条，队列也可以有上万首，逐条比对整个队列会卡住主线程。
 * 一首歌命中好几条时，先后顺序与传入的规则相同
 */
class DislikeRuleIndex<T : DislikeBlockingRule>(rules: List<T>) {
    private val songs = rules.indexFor(DislikeTarget.SONG)
    private val artists = rules.indexFor(DislikeTarget.ARTIST)

    /** 按网易云歌手编号记的规则，再按名字查一份 */
    private val numberedArtists = rules.withIndex().filter { (_, rule) ->
        rule.target == DislikeTarget.ARTIST && rule.key.startsWith(DISLIKE_ARTIST_ID_PREFIX) && !rule.artistName.isNullOrBlank()
    }.groupBy { dislikeArtistKey(0L, it.value.artistName.orEmpty()) }
    private val deadlines = rules.mapNotNull { it.blockUntilMs }

    val isEmpty: Boolean get() = songs.isEmpty() && artists.isEmpty()

    /** 说的是这首歌或者它某位歌手的规则，不管还生不生效 */
    fun matching(song: SongItem): List<T> {
        val bySong = if (songs.isEmpty()) emptyList() else songs[HeartbeatSongIdentity.identityKey(song)].orEmpty()
        val byArtist = if (artists.isEmpty()) emptyList() else ofArtistsOf(song)
        return (bySong + byArtist).sortedBy { it.index }.map { it.value }
    }

    /** 恢复的播放队列和播放历史里，网易云的歌只剩歌手名，没有编号可对，这时按名字找 */
    private fun ofArtistsOf(song: SongItem): List<IndexedValue<T>> {
        val keys = song.dislikeArtistKeys()
        val byKey = keys.flatMap { artists[it].orEmpty() }
        if (numberedArtists.isEmpty() || !song.neteaseArtists.isNullOrEmpty() || !song.isNeteaseSource()) return byKey
        // 几位歌手之间是带空格的斜杠，AC/DC 这样的名字自己也有斜杠
        val names = keys + song.artist.split(" / ").map { dislikeArtistKey(0L, it) }
        return byKey + names.flatMap { numberedArtists[it].orEmpty() }
    }

    /** [nowMs] 之后最早有规则到期的时刻，之前的判定都不会变。没有就是 [Long.MAX_VALUE] */
    fun nextDeadline(nowMs: Long): Long = deadlines.filter { it > nowMs }.minOrNull() ?: Long.MAX_VALUE

    /** 正拦着这首歌的第一条规则 */
    fun blocking(song: SongItem, nowMs: Long): T? = matching(song).firstOrNull { it.isBlockingAt(nowMs) }
}

private fun <T : DislikeBlockingRule> List<T>.indexFor(target: DislikeTarget): Map<String, List<IndexedValue<T>>> =
    withIndex().filter { it.value.target == target }.groupBy { it.value.key }
