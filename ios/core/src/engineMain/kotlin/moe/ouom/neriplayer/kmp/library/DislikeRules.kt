package moe.ouom.neriplayer.kmp.library

import moe.ouom.neriplayer.data.model.dislikeArtistKey
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/** 建好索引的名单，一首歌要不要拦都从这里判。名单可以有上千条，队列可以有上万首，逐条比对会卡住主线程 */
internal class DislikeRules(val entries: List<DislikeEntry>) {
    /** 永久的排在前面：同时命中永久和按次数的，不该用掉那条的次数。其余照名单里的先后，算在哪一条头上和安卓一样 */
    private val ordered = entries.sortedByDescending { it.permanent }.withIndex()
    private val songs = ordered.filter { it.value.kind == DislikeKind.SONG }.groupBy { it.value.key }
    private val artists = ordered.filter { it.value.kind == DislikeKind.ARTIST }.groupBy { it.value.key }

    /** 按标记时记下的歌手名再查一份 */
    private val artistsByName = ordered.filter { it.value.nameKey != null }.groupBy { it.value.nameKey }

    val isEmpty: Boolean get() = entries.isEmpty()

    /** 说的是这首歌或者它某位歌手的条目，不管还拦不拦 */
    fun matching(song: Song): List<DislikeEntry> {
        val byArtist = if (artists.isEmpty()) emptyList() else ofArtistsOf(ShownLabels.original(song))
        return (songs[song.key].orEmpty() + byArtist).sortedBy { it.index }.map { it.value }
    }

    private fun ofArtistsOf(song: Song): List<IndexedValue<DislikeEntry>> {
        val names = if (song.artists.isEmpty()) song.artist.split('/') else song.artists.map { it.name }
        // 名单里记的是网易云的歌手编号，B 站 UP 主的编号会碰巧一样，不能拿去比
        val numbered = song.artists.filter { song.platform == Platform.NETEASE && it.hasNumber }
        val keys = (numbered.map(::artistKey) + names.filter { it.isNotBlank() }.map(::nameKey)).distinct()
        val byKey = keys.flatMap { artists[it].orEmpty() }
        if (song.platform != Platform.NETEASE || numbered.isNotEmpty()) return byKey
        // 历史、歌单和同步来的歌只存了歌手名，没有编号可对。几位歌手之间是带空格的斜杠，AC/DC 这样的名字不能再拆，不然会对上名叫 DC 的另一位
        return byKey + song.artist.split(" / ").map(::nameKey).distinct().flatMap { artistsByName[it].orEmpty() }
    }

    /** 正拦着这首歌的那一条 */
    fun blocking(song: Song, now: Long): DislikeEntry? = matching(song).firstOrNull { it.isBlockingAt(now) }

    /**
     * 正拦着的歌和歌手。歌手另有一个名字键：没有编号的歌按它对，名字一变，拦着的歌也就变了。
     * 它和直接按名字记的条目要分得开，那种条目拦得更多，有编号的歌也拦
     */
    fun blockingKeys(now: Long): Set<Pair<DislikeKind, String>> = entries.filter { it.isBlockingAt(now) }
        .flatMapTo(HashSet()) { entry -> listOfNotNull(entry.key, entry.nameKey?.let { "title:$it" }).map { entry.kind to it } }

    /** [now] 之后最早有条目按天数到期的时刻，之前的判定都不会变 */
    fun nextDeadline(now: Long): Long = entries.mapNotNull { it.blockUntilMs }.filter { it > now }.minOrNull() ?: Long.MAX_VALUE

    companion object {
        private val ArtistRef.hasNumber: Boolean get() = (id.toLongOrNull() ?: 0L) > 0L

        private fun nameKey(name: String): String = dislikeArtistKey(0L, name)

        /** 用标记时记下的歌手名算出的键 */
        private val DislikeEntry.nameKey: String? get() = title?.takeIf { kind == DislikeKind.ARTIST && it.isNotBlank() }?.let(::nameKey)

        fun artistKey(artist: ArtistRef): String = dislikeArtistKey(artist.id.toLongOrNull() ?: 0L, artist.name)
    }
}
