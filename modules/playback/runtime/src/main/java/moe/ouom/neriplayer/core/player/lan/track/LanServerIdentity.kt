package moe.ouom.neriplayer.core.player.lan.track

import java.security.MessageDigest
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.model.server.isServerSong

internal fun isLanTemporaryServerSong(song: SongItem): Boolean =
    song.channelId == ServerSongRef.CHANNEL && song.sourceStableKey?.startsWith("lan-session:subsonic:") == true

/** 服务器和模组的歌别人的设备上没有，房间里只给一个看不出来源的编号，声音由主控转发 */
internal fun lanServerTrack(song: SongItem): ListenTogetherTrack? {
    val id = if (isLanTemporaryServerSong(song)) {
        song.audioId ?: return null
    } else {
        MessageDigest.getInstance("SHA-256").digest((ownIdOf(song) ?: return null).toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
    return ListenTogetherTrack("subsonic:$id", ServerSongRef.CHANNEL, id, name = song.displayName(),
        artist = song.displayArtist(), album = song.album, durationMs = song.durationMs)
}

private fun ownIdOf(song: SongItem): String? =
    if (song.isServerSong()) ServerSongRef.from(song)?.audioId else ModSongRef.from(song)?.audioId
