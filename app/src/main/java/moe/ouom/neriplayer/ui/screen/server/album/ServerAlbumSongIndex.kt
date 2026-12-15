package moe.ouom.neriplayer.ui.screen.server.album

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem

internal class ServerAlbumSongIndex(private val songs: List<SongItem>) {
    val queueIndices: Map<String, Int>
    val durationMs: Long?

    init {
        var total = 0L
        var durationKnown = true
        queueIndices = buildMap(songs.size) {
            songs.forEachIndexed { index, song ->
                put(song.stableKey(), index)
                if (song.durationMs <= 0) durationKnown = false else total += song.durationMs
            }
        }
        durationMs = total.takeIf { durationKnown }
    }

    fun visibleKeys(visibleSongs: List<SongItem>): Set<String> =
        if (visibleSongs === songs) queueIndices.keys else visibleSongs.mapTo(mutableSetOf()) { it.stableKey() }

    fun selectedSongs(keys: Set<String>): List<SongItem> =
        if (keys.isEmpty()) emptyList() else songs.filter { it.stableKey() in keys }
}
