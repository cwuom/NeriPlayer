package moe.ouom.neriplayer.kmp.lan

import java.util.UUID
import moe.ouom.neriplayer.data.ltw.mapping.DefaultListenTogetherSongMapper
import moe.ouom.neriplayer.data.model.lan.lanSharedCoverUrl
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.kmp.crypto.Sha256
import moe.ouom.neriplayer.kmp.crypto.toHex
import moe.ouom.neriplayer.kmp.library.SongMapping
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.together.RoomSongs
import moe.ouom.neriplayer.lanltw.core.LanRoomPolicy

/**
 * 局域网房间里的歌和这台设备上的歌互相换算。
 *
 * 房间按编号认歌，同一首在一次房间里的编号不能变，所以换算过的都记着；自己手里有的优先用自己的那一份
 */
internal class LanSongs {
    private val mapper = DefaultListenTogetherSongMapper(isLocalSong = { it.channelId == ListenTogetherChannels.LOCAL }, localAlbumIdentity = "")

    /** 本机文件的编号只在这一次房间里有效，别的设备上碰巧同名的文件不会被当成同一首 */
    private val salt = UUID.randomUUID().toString()
    private val songs = LinkedHashMap<String, Song>()
    private val tracks = HashMap<String, ListenTogetherTrack>()

    /** 房间不认的歌返回空 */
    fun track(song: Song): ListenTogetherTrack? {
        tracks[song.key]?.let { return it }
        val track = when (song.platform) {
            Platform.LOCAL -> anonymous(ListenTogetherChannels.LOCAL, "$salt|${song.key}", song)
            // 电台没有长度，大家对不上时间
            Platform.SUBSONIC -> if (song.isStation) null else SongMapping.toSync(song)?.audioId?.let { anonymous(SERVER, it, song) }
            else -> with(mapper) { RoomSongs.convert(song).toListenTogetherTrackOrNull(includeLocal = false) }
        } ?: return null
        val clean = track.copy(
            streamUrl = null, streamUrls = emptyList(), mediaUri = null, name = track.name.shown(), artist = track.artist.shown(),
            album = track.album?.shown(), durationMs = track.durationMs.coerceAtLeast(0), coverUrl = lanSharedCoverUrl(track)
        )
        if (!LanRoomPolicy.validIdentity(clean) || !LanRoomPolicy.validMetadata(clean)) return null
        remember(song, clean)
        return clean
    }

    /** 别人只看得到一串算出来的编号，看不出文件在哪、服务器是哪台 */
    private fun anonymous(channel: String, reference: String, song: Song): ListenTogetherTrack {
        val id = Sha256.digest(reference.encodeToByteArray()).toHex()
        return ListenTogetherTrack("$channel:$id", channel, id, name = song.title, artist = song.artist, album = song.album, durationMs = song.durationMs)
    }

    fun song(track: ListenTogetherTrack): Song {
        songs[track.stableKey]?.let { return it }
        val song = if (track.channelId == ListenTogetherChannels.LOCAL || track.channelId == SERVER) borrowed(track) else RoomSongs.toSong(with(mapper) { track.toSongItem() })
        remember(song, track)
        return song
    }

    /** 这首在别人的手机或自建服务器里，只能跟着房间听 */
    private fun borrowed(track: ListenTogetherTrack) = Song(
        platform = Platform.LOCAL, id = Song.BORROWED + track.stableKey, title = track.name, artist = track.artist, album = track.album.orEmpty(), durationMs = track.durationMs
    )

    /** 歌名、歌手或封面后来才知道 */
    fun update(track: ListenTogetherTrack, change: (Song) -> Song): Boolean {
        val before = song(track)
        val after = change(before)
        if (after == before) return false
        songs[track.stableKey] = after
        return true
    }

    /** 自己这边改了歌名或封面，之后都用新的 */
    fun replace(song: Song) { tracks[song.key]?.stableKey?.let { if (it in songs) songs[it] = song } }

    private fun remember(song: Song, track: ListenTogetherTrack) {
        while (songs.size >= LIMIT) {
            val (key, oldest) = songs.entries.first()
            songs.remove(key)
            tracks.remove(oldest.key)
        }
        songs[track.stableKey] = song
        tracks[song.key] = track
    }

    private fun String.shown(): String = if (length <= MAX_TEXT) this else take(if (this[MAX_TEXT - 1].isHighSurrogate()) MAX_TEXT - 1 else MAX_TEXT)

    companion object {
        const val SERVER = "subsonic"
        private const val MAX_TEXT = 512
        private const val LIMIT = 6_000
    }
}
