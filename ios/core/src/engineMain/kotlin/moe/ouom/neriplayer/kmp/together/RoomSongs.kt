package moe.ouom.neriplayer.kmp.together

import kotlin.concurrent.Volatile
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.kmp.library.SongMapping
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/**
 * 房间里的歌（安卓的结构）和 iOS 的歌互相换算。
 *
 * 房间认歌要求每一段编号都一样，来回换算可能丢掉歌单上下文，所以房间给过的歌都原样记着
 */
internal class RoomSongs {
    @Volatile
    private var received: Map<String, SongItem> = emptyMap()

    @Volatile
    private var converted: Pair<List<Song>, List<SongItem>> = emptyList<Song>() to emptyList()

    fun receive(items: List<SongItem>): List<Song> {
        val songs = items.map(::toSong)
        received = songs.indices.associate { songs[it].key to items[it] }
        converted = emptyList<Song>() to emptyList()
        return songs
    }

    fun forget() {
        received = emptyMap()
        converted = emptyList<Song>() to emptyList()
    }

    /** 队列对象没变就不重算，几千首的队列每秒要被问好几次 */
    fun items(songs: List<Song>): List<SongItem> {
        converted.let { (from, items) -> if (from === songs) return items }
        return songs.map(::item).also { converted = songs to it }
    }

    fun item(song: Song): SongItem = received[song.key] ?: convert(song)

    companion object {
        /** 房间里只能放大家都找得到的歌 */
        fun isShareable(song: Song): Boolean = song.platform != Platform.LOCAL && song.platform != Platform.SUBSONIC && song.platform != Platform.MOD

        fun toSong(item: SongItem): Song = SongMapping.toSong(
            SyncSong(
                id = item.id, name = item.customName ?: item.name, artist = item.customArtist ?: item.artist, album = item.album, albumId = item.albumId,
                durationMs = item.durationMs, coverUrl = item.customCoverUrl ?: item.coverUrl, mediaUri = item.mediaUri,
                channelId = if (item.channelId == ListenTogetherChannels.YOUTUBE_MUSIC) SYNC_YOUTUBE else item.channelId,
                audioId = item.audioId, subAudioId = item.subAudioId
            )
        )

        fun convert(song: Song): SongItem {
            val sync = SongMapping.toSync(song) ?: return SongItem(
                id = song.key.hashCode().toLong(), name = song.title, artist = song.artist, album = song.album, albumId = 0L,
                durationMs = song.durationMs, coverUrl = null, channelId = ListenTogetherChannels.LOCAL, audioId = song.key
            )
            return SongItem(
                id = sync.id, name = sync.name, artist = sync.artist, album = sync.album, albumId = sync.albumId, durationMs = sync.durationMs,
                coverUrl = sync.coverUrl, mediaUri = sync.mediaUri,
                channelId = if (sync.channelId == SYNC_YOUTUBE) ListenTogetherChannels.YOUTUBE_MUSIC else sync.channelId,
                audioId = sync.audioId, subAudioId = sync.subAudioId
            )
        }

        private const val SYNC_YOUTUBE = "youtube_music"
    }
}
