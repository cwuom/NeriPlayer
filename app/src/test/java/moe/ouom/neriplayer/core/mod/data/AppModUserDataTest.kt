package moe.ouom.neriplayer.core.mod.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistDeleteResult
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.stats.PlaybackStatsSort
import moe.ouom.neriplayer.data.stats.history.PlaybackHistoryReader
import moe.ouom.neriplayer.data.stats.history.PlaybackHistorySlice
import moe.ouom.neriplayer.data.stats.history.PlaybackRecord
import moe.ouom.neriplayer.data.stats.report.toStatsTimeRange
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.broker.ModScreen
import moe.ouom.neriplayer.mod.broker.data.ModConsentAction
import moe.ouom.neriplayer.mod.broker.data.ModConsentRequest
import moe.ouom.neriplayer.mod.broker.data.ModHistoryOrder
import moe.ouom.neriplayer.mod.broker.data.ModHistoryQuery
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.stubbing.Answer
import org.robolectric.annotation.Config

/** 模组能读写的用户数据，应用这一侧 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class AppModUserDataTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val song = SongItem(186016, "晴天", "周杰伦", "Netease叶惠美", 0, 269_000, null, channelId = "netease", audioId = "186016")

    private var originalProcessName: String? = null

    /** 换算封面要查应用的数据库，它只肯在主进程里打开 */
    @Before
    fun pretendToBeTheMainProcess() {
        originalProcessName = context.applicationInfo.processName
        context.applicationInfo.processName = Application.getProcessName()
    }

    @After
    fun restoreProcessName() {
        context.applicationInfo.processName = originalProcessName
    }

    private fun failure(block: suspend () -> Unit): String =
        runCatching { runBlocking { block() } }.exceptionOrNull().also { assertTrue("$it", it is IOException) }?.message.orEmpty()

    private class AskedScreen(private val answer: JsonElement?) : ModScreen by mock(ModScreen::class.java) {
        val dialogs = mutableListOf<ModDialog>()
        override suspend fun ask(modName: String, dialog: ModDialog): JsonElement? = answer.also { dialogs += dialog }
    }

    @Test
    fun theUserSeesWhatWillHappenBeforeAgreeing() = runBlocking {
        val screen = AskedScreen(JsonPrimitive(true))
        val consent = AppModConsent(context, screen)
        val songs = List(32) { song.copy(id = it.toLong(), name = "歌 $it") }
        assertTrue(consent.ask("模组", ModConsentRequest(ModConsentAction.DeleteDownloads, songs)))
        assertTrue(consent.ask("模组", ModConsentRequest(ModConsentAction.StartDownloads, songs.take(1))))
        assertTrue(consent.ask("模组", ModConsentRequest(ModConsentAction.DeletePlaylist, emptyList(), "跑步", 12)))
        val (delete, start, playlist) = screen.dialogs
        assertTrue(delete.title, "32 首" in delete.title && delete.confirm == "删除")
        assertTrue(delete.message, "不能恢复" in delete.message && "歌 29 - 周杰伦\n还有 2 首" in delete.message)
        assertEquals(listOf("下载 1 首歌？", "歌 0 - 周杰伦", "下载"), listOf(start.title, start.message, start.confirm))
        assertTrue(playlist.title + playlist.message, "跑步" in playlist.title && "12 首" in playlist.message)
        assertFalse(AppModConsent(context, AskedScreen(null)).ask("模组", ModConsentRequest(ModConsentAction.StartDownloads, songs)))
    }

    private fun download(name: String, time: Long, file: String) =
        DownloadedSong(id = time, name = name, artist = "歌手", album = "专辑", filePath = "/x/$file", fileSize = 10, downloadTime = time)

    @Test
    fun downloadsArePagedAndNeverShowTheirPath() {
        val files = listOf(download("旧", 1, "a.MP3"), download("新", 3, "b.flac"), download("中", 2, "没有扩展名"))
        val page = pageOfDownloads(files, "", 0, 2) { song.copy(name = it.name) }
        assertEquals(listOf("新" to "flac", "中" to ""), page.items.map { it.song.name to it.format })
        assertEquals(3 to 30L, page.songs to page.sizeBytes)
        assertEquals(listOf("旧" to "mp3"), pageOfDownloads(files, "", 2, 2) { song.copy(name = it.name) }.items.map { it.song.name to it.format })
        assertEquals("the totals are those of the search", 1 to 10L, pageOfDownloads(files, " 新 ", 0, 5) { song }.let { it.songs to it.sizeBytes })
        assertEquals(3, pageOfDownloads(files, "歌手", 9, 5) { song }.songs)
    }

    private val playlists = MutableStateFlow(
        listOf(
            LocalPlaylist(id = FavoritesPlaylist.SYSTEM_ID, name = "我喜欢的音乐", songs = mutableListOf(song)),
            LocalPlaylist(id = 2, name = "跑步", songs = mutableListOf(song, song.copy(id = 2, audioId = "2")))
        )
    )
    private val repository = mock(LocalPlaylistRepository::class.java).also { `when`(it.playlists).thenReturn(playlists) }
    private val edits = LocalPlaylistEdits(context) { repository }

    @Test
    fun onlyPlaylistsOfTheUserCanBeRenamedAndDeleted() = runBlocking {
        `when`(repository.awaitInitialized()).thenReturn(true)
        assertEquals("跑步" to 2, edits.own(2).let { it.title to it.songCount })
        for (action in listOf<suspend () -> Unit>({ edits.rename(FavoritesPlaylist.SYSTEM_ID, "x") }, { edits.delete(FavoritesPlaylist.SYSTEM_ID) })) {
            assertTrue("belongs to the app" in failure(action))
        }
        assertTrue("no such playlist" in failure { edits.delete(9) })
        assertEquals("跑步", edits.rename(2, "开车"))
        verify(repository).renamePlaylist(2, "开车")
        `when`(repository.deletePlaylistsWithResult(listOf(2L))).thenReturn(emptyList())
        assertTrue("could not be deleted" in failure { edits.delete(2) })
        `when`(repository.deletePlaylistsWithResult(listOf(2L))).thenReturn(listOf(LocalPlaylistDeleteResult(playlists.value[1], 1)))
        edits.delete(2)
        `when`(repository.awaitInitialized()).thenReturn(false)
        assertTrue("could not be read" in failure { edits.own(2) })
    }

    @Test
    fun songsThatAreNotInThePlaylistAreLeftOutOfTheOrder() = runBlocking {
        `when`(repository.awaitInitialized()).thenReturn(true)
        val second = song.copy(id = 2, audioId = "2")
        val stranger = song.copy(id = 3, audioId = "3")
        `when`(repository.reorderSongs(2, listOf(second.identity(), song.identity()))).thenReturn(true)
        `when`(repository.reorderSongs(2, listOf(song.identity(), second.identity()))).thenReturn(false)
        edits.reorder(2, listOf(second, stranger, second, song))
        assertTrue("could not be saved" in failure { edits.reorder(2, listOf(song, second)) })
        assertTrue("none of these" in failure { edits.reorder(2, listOf(stranger)) })
    }

    private val asked = mutableListOf<Pair<PlaybackStatsQuery, PlaybackHistorySlice>>()
    private var stored = emptyList<Any>()

    // 查询里带着当前时间，不能按相等去匹配，所以记下来再看
    private val reader = mock(PlaybackHistoryReader::class.java, Answer { call ->
        asked += call.getArgument<PlaybackStatsQuery>(0) to call.getArgument<PlaybackHistorySlice>(1)
        stored
    })
    private val stats = mock(PlaybackStatsRepository::class.java).also { `when`(it.history).thenReturn(reader) }
    private val history = StatsModHistory(context, { ZoneOffset.UTC }) { stats }

    private fun stat(key: String, uri: String? = null, file: String? = null, album: String = "专辑") = TrackStat(
        identityKey = key, id = 186016, name = "晴天", artist = "周杰伦", album = album, mediaUri = uri, localFilePath = file,
        totalListenMs = 5_000, playCount = 2, firstPlayedAt = 1, lastPlayedAt = 9, durationMs = 269_000, coverUrl = null,
        localFileName = null, customName = null, customArtist = null, customCoverUrl = null
    )

    @Test
    fun aPeriodIsAskedForInTheTimeZoneOfThePhone() = runBlocking {
        val from = LocalDate.of(2026, 1, 1)
        val to = LocalDate.of(2026, 1, 31)
        stored = listOf(PlaybackRecord("2026-01-31", stat("186016|netease|"), 3_000, 1, 2, 3))
        val record = history.records(ModHistoryQuery(from, to, ModHistoryOrder.Recent, 4, 3)).single()
        assertEquals(listOf("2026-01-31", 1L, 3_000L, 2L, 3L), listOf(record.day, record.plays.count, record.plays.listenMs, record.plays.firstAt, record.plays.lastAt))
        assertEquals(ModSongs.SOURCE_NETEASE, ModSongs.sourceOf(record.song))
        stored = emptyList()
        assertTrue(history.songs(ModHistoryQuery()).isEmpty())
        val (january, everything) = asked
        assertEquals(PlaybackStatsSort.RECENT to PlaybackHistorySlice(4, 3), january.first.sort to january.second)
        assertEquals((from..to).toStatsTimeRange(ZoneOffset.UTC) to ZoneOffset.UTC, january.first.range to january.first.rangeZone)
        assertEquals("without dates nothing is left out", null to PlaybackHistorySlice(0, 1), everything.first.range to everything.second)
    }

    @Test
    fun aDownloadedFileIsTheSongItCameFrom() = runBlocking {
        stored = listOf(stat("186016|netease|", uri = "file:///sdcard/a.flac", file = "/sdcard/a.flac"), stat("7|__local_files__|content://media/7", uri = "content://media/7"))
        val (remote, local) = history.songs(ModHistoryQuery(limit = 2)).map { it.song }
        assertEquals(listOf(ModSongs.SOURCE_NETEASE, 186016L, null), listOf(ModSongs.sourceOf(remote), remote.id, remote.localFilePath))
        assertEquals(ModSongs.SOURCE_LOCAL, ModSongs.sourceOf(local))
    }

    /** 几个分 P 的视频编号是一样的，少了分 P 编号，模组存下来的就全是同一段 */
    @Test
    fun partsOfOneVideoStayApart() = runBlocking {
        stored = listOf("279786", "279787").map { stat("186016|Bilibili|$it|", album = "Bilibili|$it|第一段") }
        val songs = history.songs(ModHistoryQuery(limit = 2)).map { it.song }
        assertEquals(listOf("279786", "279787"), songs.map { it.subAudioId })
        assertEquals(setOf(ModSongs.SOURCE_BILIBILI to "186016"), songs.map { ModSongs.sourceOf(it) to it.audioId }.toSet())
    }
}
