package moe.ouom.neriplayer.core.mod

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModSignedOutException
import moe.ouom.neriplayer.mod.broker.ModSongFacts
import moe.ouom.neriplayer.platform.library.AccountLibrary
import moe.ouom.neriplayer.platform.library.AccountPlaylist
import moe.ouom.neriplayer.platform.library.AccountSongMatch
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class AppModPlatformsTest {
    private val song = SongItem(1, "晴天", "周杰伦", "Netease叶惠美", 0, 269_000, null, channelId = "netease", audioId = "1")
    private val library = object : AccountLibrary {
        val calls = mutableListOf<String>()
        override var signedIn = true
        override suspend fun playlists() = listOf(AccountPlaylist("5", "喜欢", 2, liked = true, coverUrl = "https://c"))
        override suspend fun songs(playlistId: String) = listOf(song)
        override suspend fun find(playlistId: String, songs: List<SongItem>) = songs.also { calls += "find:$playlistId" }
        override suspend fun search(query: String) = listOf(song).also { calls += "search:$query" }
        override suspend fun match(wanted: ImportTrackCandidate) =
            AccountSongMatch(song, 71).also { calls += "match:${wanted.title}:${wanted.artist}" }
        override suspend fun create(title: String) = "9".also { calls += "create:$title" }
        override suspend fun add(playlistId: String, songs: List<SongItem>) = 7.also { calls += "add:$playlistId:${songs.map { it.name }}" }
        override suspend fun remove(playlistId: String, songs: List<SongItem>) = 8.also { calls += "remove:$playlistId:${songs.map { it.name }}" }
        override suspend fun setLiked(song: SongItem, liked: Boolean) { calls += "liked:$liked" }
    }
    private var youtube = false
    private val platforms = AppModPlatforms(
        ApplicationProvider.getApplicationContext(),
        listOf(
            AppModPlatform("netease", shelf = { error("not asked for") }) { library },
            AppModPlatform("youtube", { youtube }, { error("must not be created") }) {
                error("must not be created")
            }
        )
    )

    @Test
    fun aPlatformThatIsSwitchedOffIsNotThere() = runBlocking {
        assertEquals(listOf("netease"), platforms.all().map { it.id })
        val failure = runCatching { platforms.playlists("youtube") }.exceptionOrNull()
        assertTrue(failure is IOException && "use one of netease" in failure.message.orEmpty())
    }

    @Test
    fun theAccountIsPassedThrough() = runBlocking {
        val platform = platforms.all().single()
        assertEquals("网易云音乐" to true, platform.name to platform.signedIn)
        val playlist = platforms.playlists("netease").single()
        assertEquals(listOf("5", "喜欢", 2, true, "https://c"), listOf(playlist.id, playlist.title, playlist.songCount, playlist.liked, playlist.coverUrl))
        assertEquals(listOf(song), platforms.songs("netease", "5"))
        assertEquals(listOf(song), platforms.search("netease", "x"))
        assertEquals("9", platforms.create("netease", "跑步"))
        assertEquals(listOf(song), platforms.find("netease", "5", listOf(song)))
        assertEquals(7, platforms.add("netease", "6", listOf(song)))
        assertEquals(8, platforms.remove("netease", "7", listOf(song)))
        platforms.setLiked("netease", song, false)
        assertEquals(listOf("search:x", "create:跑步", "find:5", "add:6:[晴天]", "remove:7:[晴天]", "liked:false"), library.calls)
    }

    @Test
    fun aPlatformTheUserIsNotSignedInToIsNamed() = runBlocking {
        library.signedIn = false
        assertEquals(false, platforms.all().single().signedIn)
        val failure = runCatching { platforms.playlists("netease") }.exceptionOrNull() as ModSignedOutException
        assertEquals("netease", failure.platform)
        assertEquals("its own songs need no search", 100, platforms.match("netease", song)?.score)
    }

    @Test
    fun theNameTheUserGaveASongIsLookedFor() = runBlocking {
        val other = song.copy(channelId = "bilibili", audioId = "BV1", name = "【4K】晴天", customName = "晴天", customArtist = "周杰伦")
        val match = platforms.match("netease", other)
        assertEquals(listOf("match:晴天:周杰伦"), library.calls)
        assertEquals(71 to true, match?.score to match?.sure)
        library.calls.clear()
        assertEquals("a song of the same platform needs no search", 100, platforms.match("netease", song)?.score)
        assertTrue(library.calls.isEmpty())
    }

    @Test
    fun theClosestSongIsFoundWithoutTheNetwork() {
        val wanted = ModSongFacts("晴天", "周杰伦", "叶惠美", 269_000)
        val closest = platforms.closest(wanted, listOf(ModSongFacts("雨天", "孙燕姿", "", 240_000), wanted))
        assertEquals(1 to true, closest?.index to closest?.sure)
        assertNull(platforms.closest(wanted, emptyList()))
    }
}
