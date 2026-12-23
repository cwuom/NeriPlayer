package moe.ouom.neriplayer.core.mod

import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistModLibraryTest {
    private val online = SongItem(1, "晴天", "周杰伦", "netease", 0, 0, null, channelId = "netease", audioId = "1")
    private val file = SongItem(
        99, "稻香", "周杰伦", LocalSongSupport.LOCAL_ALBUM_IDENTITY, 0, 0, null, mediaUri = "file:///music/a.flac",
        matchedLyricSource = MusicPlatform.CLOUD_MUSIC, matchedSongId = "2"
    )
    private val elsewhere = SongItem(3, "视频", "up", "Bilibili", 0, 0, null, channelId = "bilibili", audioId = "BV1")
    private val favorites = listOf(online, file, elsewhere)

    @Test
    fun whatTheAccountWouldLoseIsFound() {
        assertEquals(favorites.take(2), syncedFavorites(favorites, favorites))
        assertEquals("the title a mod gives does not matter", listOf(online), syncedFavorites(favorites, listOf(online.copy(name = "别的"))))
        assertEquals("a file and its online song are one favorite", listOf(file), syncedFavorites(favorites, listOf(online.copy(id = 2, audioId = "2"))))
    }

    @Test
    fun songsTheAccountDoesNotKnowNeedNoQuestion() {
        assertEquals(emptyList<SongItem>(), syncedFavorites(favorites, listOf(elsewhere, online.copy(id = 7, audioId = "7"))))
    }
}
