package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import android.app.Application
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.lyrics.CachedLyricResult
import moe.ouom.neriplayer.data.local.lyrics.CachedLyricSearch
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.data.local.lyrics.LyricLibrary
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace
import moe.ouom.neriplayer.data.local.lyrics.OnlineLyricResult
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.lyrics.search.LyricExcerpt
import moe.ouom.neriplayer.lyrics.search.lyricSearchKey
import moe.ouom.neriplayer.platform.search.lyrics.LyricSongCandidate
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.screen.playlist.lyrics.LocalLyricLocator
import moe.ouom.neriplayer.ui.screen.playlist.lyrics.LyricLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryLyricSearchItemsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val played = mutableListOf<Pair<List<Long>, Int>>()
    private val opened = mutableListOf<Long>()
    private val locator = LyricLocator()

    @Before
    fun initializeContainer() {
        startTestContainer(application)
        LocalMediaHostAccess.bind(
            downloads = AndroidLocalMediaDownloads, covers = AndroidLocalMediaCovers, crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
        )
    }

    @Test
    fun `a result shows the song, its playlist and the line, and plays from there`() {
        show(
            OnlineLyricResult(emptyList()),
            hit(1L, "纸船", "常听", LyricExcerpt("纸船漂过清晨的河", 2, 6)),
            hit(2L, "灯塔", "海", LyricExcerpt("清晨的灯塔", 0, 2))
        )

        composeRule.onNodeWithText("某人 · 常听").assertExists()
        composeRule.onNodeWithText("纸船漂过清晨的河", substring = true).assertExists()
        composeRule.onNodeWithText(text(AppR.string.library_lyric_ask_online)).assertHasClickAction()
        composeRule.onNodeWithText("灯塔").performClick()

        composeRule.runOnIdle { assertEquals(listOf(listOf(1L, 2L) to 1), played) }
    }

    @Test
    fun `a song that is in no playlist is named without a tap target`() {
        show(OnlineLyricResult(emptyList(), LyricSongCandidate("风筝", "别人")))

        composeRule.onNodeWithText(application.getString(AppR.string.library_lyric_elsewhere, "风筝", "别人")).assertHasNoClickAction()
        composeRule.onNodeWithText(text(AppR.string.library_lyric_section)).assertDoesNotExist()
    }

    @Test
    fun `a song that only shares the title says so`() {
        show(OnlineLyricResult(listOf(hit(3L, "风筝", "翻唱", LyricExcerpt("风筝越过屋顶", 0, 2)).copy(sameSong = false))))
        composeRule.onNodeWithText(text(AppR.string.library_lyric_same_title), substring = true).assertExists()
    }

    @Test
    fun `a song whose lyrics could not be compared says so`() {
        show(OnlineLyricResult(listOf(hit(3L, "风筝", "常听", excerpt = null))))
        composeRule.onNodeWithText(text(AppR.string.library_lyric_unchecked), substring = true).assertExists()
    }

    @Test
    fun `a song found by its translated title shows that title`() {
        show(OnlineLyricResult(listOf(hit(3L, "Kite", "常听", excerpt = null).copy(otherName = "风筝"))))

        composeRule.onNodeWithText(application.getString(AppR.string.library_other_name, "风筝"), substring = true).assertExists()
        composeRule.onNodeWithText(text(AppR.string.library_lyric_unchecked), substring = true).assertDoesNotExist()
    }

    @Test
    fun `a song by someone else with the same title does not get the translated title`() {
        show(OnlineLyricResult(listOf(hit(3L, "Summer", "常听", excerpt = null).copy(otherName = "菊次郎的夏天", sameSong = false))))

        composeRule.onNodeWithText(text(AppR.string.library_lyric_same_title), substring = true).assertExists()
        composeRule.onNodeWithText("菊次郎的夏天", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the playlist button opens the playlist and says which song to look for`() {
        val result = hit(1L, "纸船", "", null).copy(places = listOf(LyricPlace("常听", LyricPlace.LOCAL, 5L), LyricPlace("最近播放")))

        showWithPlaylists(result)
        composeRule.onNodeWithContentDescription(text(AppR.string.library_lyric_show_in_playlist)).performClick()

        composeRule.runOnIdle {
            assertEquals(listOf(5L), opened)
            assertEquals("the song is not played", 0, played.size)
            assertEquals(result, locator.take(LyricPlace.LOCAL, 5L))
            assertNull("it is only used once", locator.take(LyricPlace.LOCAL, 5L))
        }
    }

    @Test
    fun `a song in several playlists lets the user choose one`() {
        val result = hit(1L, "纸船", "", null)
            .copy(places = listOf(LyricPlace("常听", LyricPlace.LOCAL, 5L), LyricPlace("云端", LyricPlace.NETEASE, 9L)))

        showWithPlaylists(result)
        composeRule.onNodeWithContentDescription(text(AppR.string.library_lyric_show_in_playlist)).performClick()
        composeRule.runOnIdle { assertEquals(emptyList<Long>(), opened) }
        composeRule.onNodeWithText("云端").performClick()

        composeRule.runOnIdle {
            assertEquals(listOf(9L), opened)
            assertEquals(result, locator.take(LyricPlace.NETEASE, 9L))
        }
    }

    @Test
    fun `a song that is only in the history has no playlist button`() {
        showWithPlaylists(hit(1L, "纸船", "最近播放", null))
        composeRule.onNodeWithText("某人 · 最近播放").assertExists()
        composeRule.onNodeWithContentDescription(text(AppR.string.library_lyric_show_in_playlist)).assertDoesNotExist()
    }

    @Test
    fun `playlists that have a page can be opened from a result`() {
        val songs = lyricLibrarySongs(
            application,
            playlists = listOf(
                LocalPlaylist(id = 5L, name = "常听", songs = mutableListOf(song(1L, "一"))),
                LocalPlaylist(id = LocalFilesPlaylist.SYSTEM_ID, name = "本地", songs = mutableListOf(song(2L, "二")))
            ),
            favorites = listOf(
                favorite("歌单", song(3L, "三")).copy(id = 7L),
                favorite("油管", song(4L, "四")).copy(id = 8L, source = "youtubeMusic", playlistId = "PL1"),
                favorite("打不开的油管", song(5L, "五")).copy(source = "youtubeMusic"),
                favorite("歌手", song(6L, "六")).copy(source = "neteaseArtist")
            ),
            downloads = listOf(song(7L, "七")),
            history = emptyList()
        )

        assertEquals(
            listOf(
                LyricPlace.LOCAL to 5L, null, LyricPlace.NETEASE to 7L, "youtubeMusic" to 8L, null, null,
                LyricPlace.LOCAL to LocalFilesPlaylist.SYSTEM_ID
            ),
            songs.map { item -> item.place?.let { place -> place.source?.let { it to place.id } } }.toList()
        )
    }

    @Test
    fun `tapping a failed request sends it again`() {
        val search = LibraryLyricSearch()
        val answers = ArrayDeque(
            listOf(
                OnlineLyricResult(emptyList(), failed = true),
                OnlineLyricResult(listOf(hit(3L, "风筝", "常听", LyricExcerpt("风筝越过屋顶", 0, 2))))
            )
        )
        val sources = LyricSearchSources({ flowOf(CachedLyricResult(emptyList(), finished = true)) }, { _, _ -> answers.removeFirst() })
        composeRule.setContent {
            LaunchedEffect(Unit) { search.search("纸船漂过", sources, otherMatches = { false }) }
            MaterialTheme { LazyColumn { lyricSearchItems(search) } }
        }
        composeRule.waitUntil(20_000L) { composeRule.runOnIdle { search.view.step == LyricSearchStep.FAILED } }
        assertEquals("nothing is sent before the tap", 1, answers.size)

        composeRule.onNodeWithText(text(AppR.string.library_lyric_failed)).performClick()

        composeRule.waitUntil(20_000L) { composeRule.runOnIdle { search.view.step == LyricSearchStep.DONE } }
        composeRule.onNodeWithText("某人 · 常听").assertExists()
        composeRule.onNodeWithText(text(AppR.string.library_lyric_failed)).assertDoesNotExist()
        assertEquals(0, answers.size)
    }

    @Test
    fun `the matching part is marked`() {
        val marked = LyricExcerpt("纸船漂过清晨的河", 2, 6).marked(Color.Red)

        assertEquals("纸船漂过清晨的河", marked.text)
        assertEquals(listOf(2 to 6), marked.spanStyles.map { it.start to it.end })
    }

    @Test
    fun `every place a song can come from is searched, playlists first`() {
        fun line(text: String) = "[00:01.00]$text"
        val songs = lyricLibrarySongs(
            application,
            playlists = listOf(LocalPlaylist(id = 5L, name = "常听", songs = mutableListOf(song(1L, "一", line("清晨一"))))),
            favorites = listOf(
                favorite("专辑", song(1L, "一", line("清晨一")), song(2L, "二", line("清晨二"))),
                favorite("删掉的", song(9L, "九", line("清晨九"))).copy(isDeleted = true)
            ),
            downloads = listOf(song(3L, "三", line("清晨三")), song(8L, "不看的", line("清晨八"))),
            history = listOf(
                PlayedEntry(
                    id = 4L, name = "四", artist = "某人", album = "", durationMs = 0L, coverUrl = null,
                    matchedLyric = line("清晨四"), playedAt = 1L
                )
            ),
            visible = { songs -> songs.filterNot { it.name == "不看的" } }
        )

        val found = runBlocking {
            CachedLyricSearch(folder.root, { emptyList() }).search(LyricLibrary(songs), lyricSearchKey("清晨")).last().hits
        }

        assertEquals(
            listOf(
                "一" to "常听", "二" to "专辑",
                "三" to text(CoreCommonR.string.downloaded_songs), "四" to text(CoreCommonR.string.library_recent_played)
            ),
            found.map { it.song.name to it.playlist }
        )
    }

    @Test
    fun `typing finds a saved lyric, a page that is not shown waits`() {
        val playlist = LocalPlaylist(id = 5L, name = "常听", songs = mutableListOf(song(1L, "纸船", "[00:01.00]纸船漂过清晨的河")))
        val playlists = listOf(playlist)
        var query by mutableStateOf("漂过清晨")
        var onScreen by mutableStateOf(false)
        lateinit var search: LibraryLyricSearch
        composeRule.setContent {
            CompositionLocalProvider(LocalPlayLyricHits provides { _, _ -> }, LocalPageOnScreen provides onScreen) {
                search = rememberLibraryLyricSearch(playlists, query, offlineMode = true, typedHere = true, otherMatches = false)
            }
        }
        composeRule.runOnIdle { assertEquals(LyricSearchStep.IDLE, search.view.step) }

        composeRule.runOnIdle { onScreen = true }
        composeRule.waitUntil(20_000L) { composeRule.runOnIdle { search.view.step == LyricSearchStep.DONE } }
        composeRule.runOnIdle {
            assertEquals(listOf("纸船" to "常听"), search.view.hits.map { it.song.name to it.playlist })
            assertFalse(search.online)
        }

        // 搜索框里还有字时新收藏的歌单，换一句歌词就能搜到
        val favorites = FavoritePlaylistRepository.getInstance(application)
        val lighthouse = song(2L, "灯塔", "[00:01.00]灯塔照着夜里的海")
        runBlocking { favorites.addFavorite(21L, "新收藏", null, 1, "netease", songs = listOf(lighthouse)) }
        composeRule.runOnIdle { query = "照着夜里" }
        composeRule.waitUntil(20_000L) { composeRule.runOnIdle { search.view.hits.any { it.playlist == "新收藏" } } }
        runBlocking { favorites.removeFavorite(21L, "netease") }

        composeRule.runOnIdle { query = "" }
        composeRule.runOnIdle { assertEquals(LyricSearchView(), search.view) }
    }

    private fun showWithPlaylists(result: LyricHit) {
        val opener: LyricPlaceOpener = { place -> if (place.source == null) null else { { opened += place.id } } }
        show(OnlineLyricResult(emptyList()), result) { content ->
            CompositionLocalProvider(LocalLyricPlaceOpener provides opener, LocalLyricLocator provides locator, content = content)
        }
    }

    private fun show(answer: OnlineLyricResult, vararg cached: LyricHit, wrap: @Composable (@Composable () -> Unit) -> Unit = { it() }) {
        val search = LibraryLyricSearch()
        runBlocking {
            withTimeoutOrNull(2_000L) {
                search.search(
                    "纸船漂过",
                    LyricSearchSources({ flowOf(CachedLyricResult(cached.toList(), finished = true)) }, { _, _ -> answer }),
                    otherMatches = { false }
                )
            }
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalPlayLyricHits provides { songs, index -> played += songs.map { it.id } to index }) {
                wrap { MaterialTheme { LazyColumn { lyricSearchItems(search) } } }
            }
        }
    }

    private fun text(id: Int) = application.getString(id)

    private fun favorite(name: String, vararg songs: SongItem) =
        FavoritePlaylist(id = name.hashCode().toLong(), name = name, coverUrl = null, trackCount = songs.size, source = "netease", songs = songs.toList())

    private fun hit(id: Long, name: String, playlist: String, excerpt: LyricExcerpt?) =
        LyricHit(song(id, name), listOf(LyricPlace(playlist)), excerpt)

    private fun song(id: Long, name: String, lyric: String? = null) = SongItem(
        id = id, name = name, artist = "某人", album = "", albumId = 0L, durationMs = 0L, coverUrl = null, matchedLyric = lyric
    )
}
