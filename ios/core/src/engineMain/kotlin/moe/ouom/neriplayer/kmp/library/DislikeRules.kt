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
        val artistsOfSong = song.artists.ifEmpty {
            // 歌单和历史只剩名字，AC/DC 这样的名字不能再拆开
            val names = if (song.platform == Platform.NETEASE) song.artist.split(" / ") else listOf(song.artist)
            names.filter { it.isNotBlank() }.map { ArtistRef("", it) }
        }
        val marks = artistsOfSong.map { ArtistMark(it, song.platform) }
        val keys = marks.flatMapTo(LinkedHashSet()) { it.keys }
        if (song.artists.isEmpty()) {
            // 旧版按名字记下的条目也可能来自安卓，沿用原来的拆分规则
            song.artist.split('/').filter { it.isNotBlank() }.mapTo(keys, ::nameKey)
        }
        val direct = keys.flatMap { artists[it].orEmpty() }
        val names = marks.mapNotNull { it.fallback }.distinct()
        return direct + names.flatMap { artistsByName[it].orEmpty() }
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

    /** 菜单和播放队列都要认得旧的名字键，但不同平台的数字编号不能互通 */
    class ArtistMark(artist: ArtistRef, platform: Platform) {
        private val number = artist.id.toLongOrNull()?.takeIf { it > 0 }
        private val name = nameKey(artist.name)
        private val scopedName = scopedNameKey(platform, name)
        val key = when {
            number == null -> scopedName
            platform == Platform.NETEASE -> artistKey(artist)
            platform == Platform.BILIBILI -> "$BILI_PREFIX$number"
            else -> scopedName
        }
        val keys = setOf(key, scopedName, name)
        val fallback = scopedName.takeIf { number == null && artist.name.isNotBlank() }

        fun matches(entry: DislikeEntry): Boolean = entry.kind == DislikeKind.ARTIST &&
            (entry.key in keys || (fallback != null && entry.nameKey == fallback))
    }

    companion object {
        private const val BILI_PREFIX = "bili-artist:"

        private fun scopedNameKey(platform: Platform, key: String) =
            if (platform == Platform.NETEASE) key else "${platform.name.lowercase()}:$key"

        private fun nameKey(name: String): String = dislikeArtistKey(0L, name)

        // 老的数字键没有来源信息，不能猜它是哪个 UP 主，仍按网易云歌手处理
        private val DislikeEntry.nameKey: String?
            get() {
                val name = title?.takeIf { kind == DislikeKind.ARTIST && it.isNotBlank() } ?: return null
                return when {
                    key.startsWith("netease-artist:") -> nameKey(name)
                    key.startsWith(BILI_PREFIX) -> scopedNameKey(Platform.BILIBILI, nameKey(name))
                    else -> null
                }
            }

        fun artistKey(artist: ArtistRef): String = dislikeArtistKey(artist.id.toLongOrNull() ?: 0L, artist.name)
    }
}
