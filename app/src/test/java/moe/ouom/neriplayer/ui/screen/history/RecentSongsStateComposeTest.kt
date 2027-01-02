package moe.ouom.neriplayer.ui.screen.history

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.Locale
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class RecentSongsStateComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `hidden search skips indexing and visible search reads tokens off the UI thread`() {
        val callerReads = AtomicInteger()
        val workerReads = AtomicInteger()
        val song = SongItem(
            id = 1L, name = "晴天", artist = "Artist", album = "Album", albumId = 0L,
            durationMs = 60_000L, coverUrl = null
        )
        val rows = object : AbstractList<RecentSongRowItem>() {
            override val size = 1

            override fun get(index: Int): RecentSongRowItem {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    callerReads.incrementAndGet()
                } else {
                    workerReads.incrementAndGet()
                }
                return RecentSongRowItem(song, "selection", "item")
            }
        }
        val snapshot = RecentSongsSnapshot(rows, listOf(song))
        var searchVisible by mutableStateOf(false)
        composeRule.setContent {
            val displayed = rememberRecentSearchResults(snapshot, "", context, searchVisible)
            Text(displayed.songs.size.toString())
        }

        composeRule.waitForIdle()
        assertEquals(0, callerReads.get())
        assertEquals(0, workerReads.get())

        composeRule.runOnIdle { searchVisible = true }
        waitForAsyncCondition { workerReads.get() > 0 }
        assertEquals(0, callerReads.get())
    }

    @Test
    fun `history search finds a song by its translation and the pinyin of it`() {
        val history = listOf(entry(1L, "Illusionary Daytime").copy(subtitle = "幻昼"), entry(2L, "Beta"))
        var query by mutableStateOf("幻昼")
        val displayed = AtomicReference<RecentSongsSnapshot>()
        composeRule.setContent {
            val results = rememberRecentSearchResults(rememberRecentSongs(history), query, context, searchVisible = true)
            SideEffect { displayed.set(results) }
            Text(results.songs.size.toString())
        }

        for (term in listOf("huanzhou", "beta", "hz", "beta", "幻昼")) {
            composeRule.runOnIdle { query = term }
            waitForSongs(displayed, listOf(if (term == "beta") 2L else 1L))
        }
    }

    @Test
    fun `search retains ranked queue order and follows the latest query and history`() {
        var history by mutableStateOf(
            listOf(entry(1L, "晴天"), entry(2L, "A晴天B"), entry(3L, "Beta"))
        )
        var query by mutableStateOf("qt")
        val displayed = AtomicReference<RecentSongsSnapshot>()
        composeRule.setContent {
            val snapshot = rememberRecentSongs(history)
            val results = rememberRecentSearchResults(snapshot, query, context, searchVisible = true)
            SideEffect { displayed.set(results) }
            Text(results.songs.size.toString())
        }

        waitForSongs(displayed, listOf(1L, 2L))
        composeRule.runOnIdle { query = "beta" }
        waitForSongs(displayed, listOf(3L))
        composeRule.runOnIdle {
            history = listOf(entry(4L, "New Alpha"), entry(5L, "New Beta"))
            query = "alpha"
        }
        waitForSongs(displayed, listOf(4L))
        composeRule.runOnIdle { query = "" }
        waitForSongs(displayed, listOf(4L, 5L))
    }

    @Test
    fun `changing the query never publishes songs from the previous query`() {
        val history = listOf(entry(1L, "Alpha"), entry(2L, "Beta"))
        var query by mutableStateOf("alpha")
        val displayed = AtomicReference<RecentSongsSnapshot>()
        val observations = ConcurrentLinkedQueue<Pair<String, List<Long>>>()
        composeRule.setContent {
            val snapshot = rememberRecentSongs(history)
            val results = rememberRecentSearchResults(snapshot, query, context, searchVisible = true)
            val currentQuery = query
            SideEffect {
                displayed.set(results)
                observations.add(currentQuery to results.songs.map { it.id })
            }
            Text(results.songs.size.toString())
        }

        waitForSongs(displayed, listOf(1L))
        composeRule.runOnIdle { query = "beta" }
        waitForSongs(displayed, listOf(2L))

        val betaResults = observations.filter { it.first == "beta" }.map { it.second }
        assertEquals(false, betaResults.isEmpty())
        betaResults.forEach { ids ->
            assertEquals("A changed query must not expose the previous playback or deletion rows", false, 1L in ids)
        }
    }

    @Test
    fun `local album search follows the current UI language`() {
        val chinese = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
        )
        val english = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        )
        var displayContext by mutableStateOf(chinese)
        var query by mutableStateOf("本地文件")
        val history = listOf(
            entry(1L, "Track").copy(album = "__local_files__", mediaUri = "file:///music/track.flac")
        )
        val displayed = AtomicReference<RecentSongsSnapshot>()
        composeRule.setContent {
            CompositionLocalProvider(
                LocalContext provides displayContext,
                LocalConfiguration provides displayContext.resources.configuration,
                LocalResources provides displayContext.resources
            ) {
                val snapshot = rememberRecentSongs(history)
                val results = rememberRecentSearchResults(snapshot, query, displayContext, searchVisible = true)
                SideEffect { displayed.set(results) }
                Text(results.songs.size.toString())
            }
        }

        waitForSongs(displayed, listOf(1L))
        composeRule.runOnIdle { query = "missing" }
        waitForSongs(displayed, emptyList())
        composeRule.runOnIdle {
            displayContext = english
            query = "local files"
        }
        waitForSongs(displayed, listOf(1L))
    }

    @Test
    fun `changing the UI language never publishes matches from the previous language`() {
        val chinese = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
        )
        val english = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        )
        var displayContext by mutableStateOf(chinese)
        val history = listOf(entry(1L, "Track").copy(album = "__local_files__"))
        val displayed = AtomicReference<RecentSongsSnapshot>()
        val englishResults = ConcurrentLinkedQueue<List<Long>>()
        composeRule.setContent {
            CompositionLocalProvider(
                LocalContext provides displayContext,
                LocalConfiguration provides displayContext.resources.configuration,
                LocalResources provides displayContext.resources
            ) {
                val snapshot = rememberRecentSongs(history)
                val results = rememberRecentSearchResults(snapshot, "本地文件", displayContext, searchVisible = true)
                val isEnglish = displayContext === english
                SideEffect {
                    displayed.set(results)
                    if (isEnglish) englishResults.add(results.songs.map { it.id })
                }
                Text(results.songs.size.toString())
            }
        }

        waitForSongs(displayed, listOf(1L))
        composeRule.runOnIdle { displayContext = english }
        waitForSongs(displayed, emptyList())

        assertEquals(false, englishResults.isEmpty())
        englishResults.forEach { ids -> assertEquals(emptyList<Long>(), ids) }
    }

    @Test
    fun `same context locale changes rebuild the album index without publishing previous language matches`() {
        val englishResources = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        ).resources
        val chineseResources = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
        ).resources
        var resources by mutableStateOf(englishResources)
        var query by mutableStateOf("local files")
        val history = listOf(entry(1L, "Track").copy(album = "__local_files__"))
        val displayed = AtomicReference<RecentSongsSnapshot>()
        val observations = ConcurrentLinkedQueue<Triple<String, String, List<Long>>>()
        composeRule.setContent {
            CompositionLocalProvider(
                LocalContext provides context,
                LocalConfiguration provides Configuration(resources.configuration),
                LocalResources provides resources
            ) {
                val language = LocalConfiguration.current.locales[0].language
                val snapshot = rememberRecentSongs(history)
                val results = rememberRecentSearchResults(snapshot, query, context, searchVisible = true)
                val currentQuery = query
                SideEffect {
                    displayed.set(results)
                    observations.add(Triple(language, currentQuery, results.songs.map { it.id }))
                }
                Text(stringResource(CoreCommonR.string.local_files))
                Text(results.songs.size.toString())
            }
        }
        waitForSongs(displayed, listOf(1L))
        composeRule.onNodeWithText("Local Files").assertIsDisplayed()

        composeRule.runOnIdle { resources = chineseResources }
        composeRule.onNodeWithText("本地文件").assertIsDisplayed()
        waitForSongs(displayed, emptyList())
        assertTrue(observations.any { it.first == "zh" && it.second == "local files" })
        observations.filter { it.first == "zh" && it.second == "local files" }.forEach {
            assertEquals("新配置不能暴露上一种语言的搜索匹配", emptyList<Long>(), it.third)
        }
        composeRule.runOnIdle { query = "本地文件" }
        waitForSongs(displayed, listOf(1L))

        composeRule.runOnIdle { resources = englishResources }
        composeRule.onNodeWithText("Local Files").assertIsDisplayed()
        waitForSongs(displayed, emptyList())
        observations.filter { it.first == "en" && it.second == "本地文件" }.forEach {
            assertEquals("切回英文后也不能发布中文索引的匹配", emptyList<Long>(), it.third)
        }
        composeRule.runOnIdle { query = "local files" }
        waitForSongs(displayed, listOf(1L))
    }

    @Test
    fun `album search tokens follow compose resources when the host context keeps another locale`() {
        val englishContext = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        )
        val chineseContext = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
        )
        var resources by mutableStateOf(englishContext.resources)
        var query by mutableStateOf("local files")
        val history = listOf(entry(1L, "Track").copy(album = "__local_files__"))
        val displayed = AtomicReference<RecentSongsSnapshot>()
        composeRule.setContent {
            CompositionLocalProvider(
                LocalContext provides englishContext,
                LocalResources provides resources
            ) {
                val snapshot = rememberRecentSongs(history)
                val results = rememberRecentSearchResults(snapshot, query, englishContext, searchVisible = true)
                SideEffect { displayed.set(results) }
                Text(results.songs.size.toString())
            }
        }
        waitForSongs(displayed, listOf(1L))

        composeRule.runOnIdle {
            resources = chineseContext.resources
            query = "本地文件"
        }
        waitForSongs(displayed, listOf(1L))
        composeRule.runOnIdle { query = "local files" }
        waitForSongs(displayed, emptyList())
    }

    @Test
    fun `remote favorite is shown for a recent local song with confirmed NetEase lyrics`() {
        verifyRecentFavoriteMembership(remoteFavoriteSong(), matchedLocalSong())
    }

    @Test
    fun `matched local favorite is shown for the corresponding recent remote song`() {
        verifyRecentFavoriteMembership(matchedLocalSong(), remoteFavoriteSong())
    }

    private fun verifyRecentFavoriteMembership(favorite: SongItem, query: SongItem) {
        val favorites = listOf(favorite)
        val lookup = AtomicReference<FavoriteSongLookup?>()
        composeRule.setContent {
            val prepared = rememberRecentFavoriteLookup(favorites)
            SideEffect { lookup.set(prepared) }
            Text(if (prepared == null) "preparing" else "ready")
        }
        waitForAsyncCondition { lookup.get() != null }
        assertTrue("最近歌曲的收藏状态应遵循收藏仓库的匹配身份", checkNotNull(lookup.get()).contains(query))
    }

    private fun remoteFavoriteSong() = SongItem(
        id = 42L,
        name = "Remote favorite",
        artist = "Artist",
        album = "netease",
        albumId = 0L,
        durationMs = 60_000L,
        coverUrl = null,
        channelId = "netease",
        audioId = "42"
    )

    private fun matchedLocalSong() = remoteFavoriteSong().copy(
        id = 99L,
        name = "Local recent song",
        album = "__local_files__",
        mediaUri = "content://media/external/audio/media/99",
        channelId = "local",
        audioId = "99",
        matchedLyricSource = MusicPlatform.CLOUD_MUSIC,
        matchedSongId = "42"
    )

    @Test
    fun `changed favorites disable stale lookup while the replacement is prepared`() {
        val first = SongItem(
            id = 1L, name = "First", artist = "Artist", album = "Album", albumId = 0L,
            durationMs = 60_000L, coverUrl = null
        )
        val replacementSong = first.copy(id = 2L, name = "Replacement")
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val replacement = object : AbstractList<SongItem>() {
            override val size = 1

            override fun get(index: Int): SongItem {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return replacementSong
            }
        }
        var favorites by mutableStateOf(listOf(first), referentialEqualityPolicy())
        val lookup = AtomicReference<FavoriteSongLookup?>()
        composeRule.setContent {
            val prepared = rememberRecentFavoriteLookup(favorites)
            SideEffect { lookup.set(prepared) }
            Text(if (prepared == null) "preparing" else "ready")
        }
        waitForAsyncCondition { lookup.get()?.contains(first) == true }

        try {
            composeRule.runOnIdle { favorites = replacement }
            waitForAsyncCondition { started.count == 0L }
            composeRule.runOnIdle { assertNull(lookup.get()) }
        } finally {
            release.countDown()
        }

        waitForAsyncCondition { lookup.get()?.contains(replacementSong) == true }
        assertEquals(false, lookup.get()?.contains(first))
    }

    private fun waitForSongs(displayed: AtomicReference<RecentSongsSnapshot>, ids: List<Long>) {
        waitForAsyncCondition { displayed.get()?.songs?.map { it.id } == ids }
        val result = displayed.get()
        assertEquals(ids, result.rows.map { it.song.id })
        result.rows.forEachIndexed { index, row -> assertEquals(result.songs[index], row.song) }
    }

    private fun waitForAsyncCondition(condition: () -> Boolean) {
        composeRule.waitUntil(5_000) {
            composeRule.waitForIdle()
            condition()
        }
    }

    private fun entry(id: Long, name: String) = PlayedEntry(
        id = id,
        name = name,
        artist = "Artist",
        album = "Album",
        durationMs = 60_000L,
        coverUrl = null,
        playedAt = 1_000L - id
    )
}
