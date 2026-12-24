package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.data.ltw.mapping.DefaultListenTogetherSongMapper
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModArtistLink
import moe.ouom.neriplayer.data.model.extension.ModBadge as GivenBadge
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.ShownLabels
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.model.SongBadge
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.together.RoomSongs

/**
 * 模组系统用安卓的歌曲结构，播放器和曲库用 [Song]，两边从这里来回换算。
 *
 * 安卓结构里没有歌手链接这些内容，换回来时从最近交出去过的歌里补
 */
internal class SongBridge(private val library: LibraryStore, private val dressed: (Song) -> Song = { it }) {
    /** 分新旧两代，新的记满就把上一代整个丢掉 */
    @Volatile
    private var recent = ConcurrentHashMap<String, Song>()

    @Volatile
    private var older = ConcurrentHashMap<String, Song>()
    private val rooms = DefaultListenTogetherSongMapper(isLocalSong = { it.channelId == ListenTogetherChannels.LOCAL }, localAlbumIdentity = "")

    fun item(song: Song): SongItem = shape(song).also { remember(identity(it), song) }

    private fun remember(identity: String, song: Song) {
        if (recent.size >= MAX_KNOWN) {
            older = recent
            recent = ConcurrentHashMap()
        }
        recent[identity] = song
    }

    private fun known(identity: String): Song? = recent[identity] ?: older[identity]?.also { recent[identity] = it }

    fun items(songs: List<Song>): List<SongItem> = songs.map(::item)

    /** 换算时按现在显示的样子写，模组改过的歌名也在里面。原来是什么样两边都记着，换过去以后也能改回来 */
    private fun shape(song: Song): SongItem {
        val original = ShownLabels.original(song)
        val item = RoomSongs.convert(original).let { if (song.platform == Platform.MOD) it.copy(modInfo = infoOf(original)) else it }
        if (original === song) return item
        val cover = song.coverUrl?.takeIf { it.startsWith("http") } ?: item.coverUrl
        return SongLabels.remember(item, item.copy(name = song.title, artist = song.artist, coverUrl = cover))
    }

    /** 本地文件只认得应用自己给出去过的，或者曲库里还有的 */
    suspend fun song(item: SongItem): Song? {
        val base = known(identity(item))
            ?: if (item.channelId == ListenTogetherChannels.LOCAL) library.localSongs().firstOrNull { it.key == item.audioId } ?: return null
            else RoomSongs.toSong(item)
        return shown(item, base)
    }

    suspend fun songs(items: List<SongItem>): List<Song> = items.mapNotNull { song(it) }

    /** [change] 只挑选、排序和改显示的名字。没有改动时原样返回 [songs]，界面不用重画 */
    suspend fun arranged(songs: List<Song>, change: suspend (List<SongItem>) -> List<SongItem>): List<Song> {
        val items = songs.map(::shape)
        val changed = change(items)
        if (changed === items) return songs
        val originals = HashMap<String, Song>(songs.size * 2)
        items.forEachIndexed { index, item -> originals.getOrPut(identity(item)) { songs[index] } }
        return changed.mapNotNull { item -> originals[identity(item)]?.let { shown(item, it) } }
    }

    private fun shown(item: SongItem, given: Song): Song {
        val before = shape(given)
        val base = if (item.modInfo == null || item.modInfo == before.modInfo) given else given.with(item)
        if (item.name == before.name && item.artist == before.artist && item.coverUrl == before.coverUrl) return base
        val cover = if (item.coverUrl == before.coverUrl) base.coverUrl else item.coverUrl ?: base.coverUrl
        val changed = dressed(base.copy(title = item.name, artist = item.artist, coverUrl = cover))
        // 自己音源的歌以模组这次给的为准；改别处来的歌只是换个样子显示，存下来的仍是原来的
        return if (SongLabels.original(item) === item) changed else ShownLabels.remember(base, changed)
    }

    /** [song] 现在的样子，不记下来。整个队列都要看一遍时用 */
    fun look(song: Song): SongItem = shape(song)

    /** [song] 显示成 [wanted] 的样子，和原来一样时就是原来那首 */
    fun relabeled(song: Song, wanted: SongItem): Song = shown(wanted, ShownLabels.original(song))

    /** 只凭平台编号还原一首歌，不联网 */
    fun rebuild(track: ListenTogetherTrack): SongItem = with(rooms) { track.toSongItem() }

    private fun identity(item: SongItem) = "${item.channelId}|${item.id}|${item.audioId}|${item.subAudioId}"

    private companion object {
        const val MAX_KNOWN = 5_000
    }
}

/** 模组自己给的编号前面带上模组的标识，和歌单、专辑页的写法一样，哪个模组的都不会弄混 */
internal fun modItemId(modId: String, id: String): String = "$modId:$id"

/** 模组标识里没有冒号，第一个冒号后面都是模组自己的编号 */
private fun ownId(id: String): String = id.substringAfter(':')

private fun infoOf(song: Song): ModSongInfo? = ModSongInfo(
    song.artists.map { ModArtistLink(ownId(it.id), it.name) }, song.albumId?.let(::ownId), song.badges.map { GivenBadge(it.text, it.tone) }, song.blockedReason
).orNull()

private fun Song.with(item: SongItem): Song {
    val info = item.modInfo ?: return this
    val modId = ModSongRef.from(item)?.modId ?: return this
    return copy(
        artists = info.artists.map { ArtistRef(modItemId(modId, it.id), it.name) }, albumId = info.albumId?.let { modItemId(modId, it) },
        badges = info.badges.map { SongBadge(it.text, it.tone) }, blockedReason = info.disabled
    )
}

private val address = Regex("https?://\\S+")

/** 模组系统只认得 IOException。说明会进模组的日志、交到脚本手里，地址里可能带着登录信息，一律去掉 */
internal suspend fun <T> forMods(request: suspend () -> T): T = try {
    request()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (refused: NeriException) {
    throw IOException(refused.message.orEmpty().replace(address, "").trim().ifEmpty { "the request failed" }, refused)
}
