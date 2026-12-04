package moe.ouom.neriplayer.core.player.ltw

import moe.ouom.neriplayer.core.player.url.hasUsableListenTogetherLocalDirectStream
import moe.ouom.neriplayer.core.player.url.resolve.ShareableListenTogetherStreamResolution
import moe.ouom.neriplayer.data.ltw.playback.normalizedDirectStreamUrl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherStreamResolution
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack

internal interface ListenTogetherStreamPlayerHost {
    fun currentSong(): SongItem?
    fun currentMediaUrl(): String?
    fun currentCandidateIsPreview(): Boolean?
    suspend fun resolveShareableStream(song: SongItem): ShareableListenTogetherStreamResolution
}

internal class ListenTogetherStreamAccess(private val host: ListenTogetherStreamPlayerHost) {
    fun stableKey(song: SongItem): String? =
        with(PlayerListenTogetherSongMapper) { song.toListenTogetherTrackOrNull()?.stableKey }

    suspend fun resolveShareableStreamUrls(song: SongItem): ListenTogetherStreamResolution {
        val resolution = host.resolveShareableStream(song)
        return ListenTogetherStreamResolution(resolution.streamUrls, resolution.isPreviewOnly)
    }

    fun hasUsableLocalDirectStream(track: ListenTogetherTrack): Boolean {
        val song = host.currentSong() ?: return false
        return hasUsableListenTogetherLocalDirectStream(
            currentSongMatchesTarget = with(PlayerListenTogetherSongMapper) { song.sameTrackAs(track.toSongItem()) },
            currentSongHasDirectStream = normalizedDirectStreamUrl(song.streamUrl) != null,
            currentMediaHasDirectStream = normalizedDirectStreamUrl(host.currentMediaUrl()) != null,
            currentPlaybackCandidateIsPreview = host.currentCandidateIsPreview() ?: false
        )
    }
}
