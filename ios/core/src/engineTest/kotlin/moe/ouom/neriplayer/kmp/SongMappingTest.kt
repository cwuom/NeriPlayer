package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.kmp.library.SongMapping
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

class SongMappingTest {
    private val server = "9e8a8fc4-1e35-4b5a-884d-8bb2423cc791"

    @Test
    fun everyPlatformSurvivesTheRoundTrip() {
        val songs = listOf(
            song("186016").copy(album = "叶惠美", albumId = "18905", coverUrl = "https://p1.music.126.net/a.jpg"),
            song("BV1GJ411x7h7", platform = Platform.BILIBILI).copy(partId = 137_649_199),
            song("BV1GJ411x7h7", platform = Platform.BILIBILI),
            song("dQw4w9WgXcQ", platform = Platform.YOUTUBE),
            song("$server/track 1", platform = Platform.SUBSONIC).copy(coverUrl = "subsonic-cover:$server/al-3", album = "专辑")
        )
        for (original in songs) {
            val restored = SongMapping.toSong(SongMapping.toSync(original)!!)
            assertEquals(original.key, restored.key)
            assertEquals(original.copy(artists = emptyList()), restored.copy(artists = emptyList()))
        }
        assertNull(SongMapping.toSync(song("a", platform = Platform.LOCAL)))
    }

    @Test
    fun identitiesAreTheOnesAndroidUses() {
        assertEquals("186016|netease|", SongMapping.identityKey(song("186016")).replace(Regex("^-?\\d+"), "186016"))
        val video = SongMapping.toSync(song("BV1GJ411x7h7", platform = Platform.BILIBILI))!!
        assertEquals(80_433_022, video.id)
        assertEquals("Bilibili||BV1GJ411x7h7", video.album)
        // 安卓存的可能只有 av 号，也可能把 BV 号放在专辑里，都要认成同一首
        assertEquals("bili:BV1GJ411x7h7", SongMapping.toSong(SyncSong(id = 80_433_022, album = "Bilibili", channelId = "bilibili")).key)
        assertEquals("bili:BV1GJ411x7h7:5", SongMapping.toSong(SyncSong(id = 80_433_022, album = "Bilibili|5|BV1GJ411x7h7")).key)
        assertEquals("ytmusic://video/dQw4w9WgXcQ", SongMapping.toSync(song("dQw4w9WgXcQ", platform = Platform.YOUTUBE))!!.mediaUri)
        assertEquals("local:a", SongMapping.identityKey(song("a", platform = Platform.LOCAL)))
    }

    @Test
    fun editedNamesAreShownAndUnknownSourcesStayUnplayable() {
        val edited = SongMapping.toSong(SyncSong(id = 5, name = "原名", artist = "原歌手", customName = "改过的名字", customArtist = " "))
        assertEquals("netease:5", edited.key)
        assertEquals("改过的名字" to "原歌手", edited.title to edited.artist)
        val unknown = SyncSong(id = 7, name = "别的平台", channelId = "future", audioId = "x", mediaUri = "future://x")
        val shown: Song = SongMapping.toSong(unknown)
        assertTrue(SongMapping.isUnsupported(shown))
        assertEquals("local:sync-${unknown.stableKey()}", shown.key)
    }
}
