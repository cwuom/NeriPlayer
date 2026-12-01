package moe.ouom.neriplayer.core.player.lan.queue

import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanRoomPolicy

internal object LanQueueProjection {
    data class Result(
        val songs: List<SongItem>,
        val tracks: List<ListenTogetherTrack>,
        val selectedIndex: Int,
        val excludedCount: Int,
    )

    fun project(songs: List<SongItem>, selectedIndex: Int): Result? {
        if (selectedIndex !in songs.indices) return null
        val sharedSongs = ArrayList<SongItem>(songs.size)
        val sharedTracks = ArrayList<ListenTogetherTrack>(songs.size)
        var sharedIndex = -1
        for ((index, song) in songs.withIndex()) {
            val track = LanPlaybackBinding.track(song)?.takeIf {
                LanRoomPolicy.validIdentity(it) && LanRoomPolicy.validMetadata(it)
            }
            if (track == null) {
                if (index == selectedIndex) return null
                continue
            }
            if (index == selectedIndex) sharedIndex = sharedSongs.size
            sharedSongs += song
            sharedTracks += track
        }
        return Result(sharedSongs, sharedTracks, sharedIndex, songs.size - sharedSongs.size)
    }
}
