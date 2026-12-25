package moe.ouom.neriplayer.ui.tv.home

import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvQuickPlayTest {
    private val favorite = listOf(SongItem(1, "Favourite", "Artist", "netease", 0, 1_000L, null))
    private val local = listOf(SongItem(2, "Local", "Artist", "local", 0, 1_000L, null))

    @Test
    fun `favourites come before local songs`() = assertPlays(R.string.tv_shuffle_favorites, favorite, tvQuickPlay(favorite, local))

    @Test
    fun `local songs are enough to start`() = assertPlays(R.string.tv_shuffle_local, local, tvQuickPlay(emptyList(), local))

    @Test
    fun `there is nothing to offer without songs`() = assertNull(tvQuickPlay(emptyList(), emptyList()))

    private fun assertPlays(label: Int, songs: List<SongItem>, actual: TvQuickPlay?) {
        assertEquals(label, actual?.labelRes)
        assertEquals(songs, actual?.songs)
    }
}
