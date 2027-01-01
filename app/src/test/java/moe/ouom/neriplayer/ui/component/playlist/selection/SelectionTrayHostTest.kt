package moe.ouom.neriplayer.ui.component.playlist.selection

import android.app.Application
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.playback.queue.QueueBatchResult
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import moe.ouom.neriplayer.ui.haptic.HapticFloatingActionButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class SelectionTrayHostTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val resources = application.resources
    private val songs = List(20) { song(it.toLong()) }
    private var selecting by mutableStateOf(true)
    private var selected by mutableStateOf(emptyList<SongItem>())
    private val queued = mutableListOf<Pair<List<SongItem>, QueueInsertPlacement>>()
    private val favorited = mutableListOf<List<SongItem>>()
    private val handled = mutableListOf<Pair<String, List<SongItem>>>()
    private val raised = RaisedSelectionTrays()
    private var tools by mutableStateOf(SelectionTools())
    private var accept = true
    private var agree: () -> Unit = {}
    private var favoriteWritten: (Boolean) -> Unit = {}
    private var preparing: SongsToAdd? = null
    private var closePreparing: () -> Unit = {}
    private var startAtEnd = true
    private var leftColumn by mutableStateOf(0.dp)
    private var onScreen by mutableStateOf(true)

    @Before
    fun bindCovers() = LocalMediaHostAccess.bind(
        downloads = AndroidLocalMediaDownloads,
        covers = AndroidLocalMediaCovers,
        crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
    )

    @Test
    fun `the tray rises with the first song and takes the list, the button and nothing else up with it`() {
        showPage()
        composeRule.onNodeWithTag(SELECTION_TRAY_TAG).assertDoesNotExist()
        val restingButton = composeRule.onNodeWithTag(FAB).getUnclippedBoundsInRoot()
        val restingRow = composeRule.onNodeWithTag(LAST_ROW).getUnclippedBoundsInRoot()

        composeRule.runOnIdle { selected = listOf(songs[3]) }

        val tray = composeRule.onNodeWithTag(SELECTION_TRAY_TAG).assertIsDisplayed().getUnclippedBoundsInRoot()
        val page = composeRule.onNodeWithTag(PAGE).getUnclippedBoundsInRoot()
        assertEquals("right above the mini player", page.bottom - MINI_PLAYER - SelectionTrayGap, tray.bottom)
        assertEquals("two rows on a phone", SelectionTrayTallHeight, tray.bottom - tray.top)
        val button = composeRule.onNodeWithTag(FAB).getUnclippedBoundsInRoot()
        assertEquals(restingButton.bottom - SelectionTrayTallHeight - SelectionTrayGap, button.bottom)
        assertTrue(button.bottom < tray.top)
        val row = composeRule.onNodeWithTag(LAST_ROW).getUnclippedBoundsInRoot()
        assertEquals("a list that was at its end keeps the last song in view",
            restingRow.bottom - SelectionTrayTallHeight - SelectionTrayGap, row.bottom)
        assertEquals("notices of the app give way as well", SelectionTrayTallHeight + SelectionTrayGap, raised.lift.height)
        assertEquals("and those of mods", SelectionTrayTallHeight + SelectionTrayGap, raised.reserved)

        composeRule.runOnIdle { selected = emptyList() }
        composeRule.onNodeWithTag(SELECTION_TRAY_TAG).assertDoesNotExist()
        assertEquals(restingButton, composeRule.onNodeWithTag(FAB).getUnclippedBoundsInRoot())
        assertEquals(restingRow, composeRule.onNodeWithTag(LAST_ROW).getUnclippedBoundsInRoot())
        assertEquals(0.dp, raised.lift.height)
        assertEquals(0.dp, raised.reserved)
    }

    @Test
    fun `a list in the middle stays where it is`() {
        startAtEnd = false
        showPage()
        val resting = composeRule.onNodeWithTag("row-2").getUnclippedBoundsInRoot()

        composeRule.runOnIdle { selected = listOf(songs[2]) }

        assertEquals(resting, composeRule.onNodeWithTag("row-2").getUnclippedBoundsInRoot())
    }

    @Test
    fun `the tray stays clear of a fixed left column`() {
        leftColumn = 100.dp
        showPage()
        composeRule.runOnIdle { selected = listOf(songs[1]) }

        val page = composeRule.onNodeWithTag(PAGE).getUnclippedBoundsInRoot()
        val beside = composeRule.onNodeWithTag(SELECTION_TRAY_TAG).getUnclippedBoundsInRoot()
        assertTrue("$beside", beside.left >= 100.dp)
        assertEquals("centred in what is left", (100.dp + page.right).value / 2, (beside.left + beside.right).value / 2, 1f)

        composeRule.runOnIdle { leftColumn = 0.dp }
        val centred = composeRule.onNodeWithTag(SELECTION_TRAY_TAG).getUnclippedBoundsInRoot()
        assertEquals(page.right.value / 2, (centred.left + centred.right).value / 2, 1f)
    }

    @Test
    fun `the notice tells how many songs were added and how many the room refused`() {
        fun notice(queued: Int, refused: Int) = queueBatchMessage(resources, QueueBatchResult(queued, refused), QueueInsertPlacement.END)

        assertEquals("3 songs added to the queue", notice(3, 0))
        assertEquals("1 song added to the queue\n2 songs couldn't be added to the room", notice(1, 2))
        assertEquals("1 song couldn't be added to the room", notice(0, 1))
        assertEquals("the player has already said why", null, notice(0, 0))
        assertEquals("2 songs will play next", queueBatchMessage(resources, QueueBatchResult(2), QueueInsertPlacement.NEXT))
    }

    @Test
    fun `the song that is playing is not counted among the ones that come next`() {
        val chosen = listOf(songs[1], songs[2], songs[3])

        assertEquals(QueueBatchResult(2), QueueBatchResult(3).withoutPlaying(chosen, playing = songs[2]))
        assertEquals(QueueBatchResult(3), QueueBatchResult(3).withoutPlaying(chosen, playing = songs[4]))
        assertEquals(QueueBatchResult(3), QueueBatchResult(3).withoutPlaying(chosen, playing = null))
        assertEquals("the room took none", QueueBatchResult(0, 3), QueueBatchResult(0, 3).withoutPlaying(chosen, playing = songs[2]))
    }

    @Test
    fun `songs a mod marks as unplayable are explained and not queued`() {
        val blocked = songs[0].copy(modInfo = ModSongInfo(disabled = "Not available here"))

        assertEquals(0, queueSelectedSongs(application, listOf(blocked), QueueInsertPlacement.END) { error("nothing was asked") })

        assertEquals("Not available here", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `both buttons hand over the chosen songs and end the selection`() {
        showPage()
        for ((label, placement) in listOf(
            R.string.selection_queue_next to QueueInsertPlacement.NEXT,
            R.string.selection_queue_end to QueueInsertPlacement.END
        )) {
            val chosen = listOf(songs[1], songs[4], songs[2])
            composeRule.runOnIdle { queued.clear(); selecting = true; selected = chosen }
            composeRule.onNodeWithText(resources.getString(label)).performClick()
            composeRule.waitForIdle()

            assertEquals(listOf(chosen to placement), queued)
            composeRule.runOnIdle { assertEquals(false, selecting) }
            composeRule.onNodeWithTag(SELECTION_TRAY_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun `songs that were not taken stay selected`() {
        accept = false
        showPage()
        composeRule.runOnIdle { selected = listOf(songs[1]) }

        composeRule.onNodeWithText(resources.getString(R.string.selection_queue_end)).performClick()

        composeRule.runOnIdle { assertEquals(true, selecting) }
        composeRule.onNodeWithTag(SELECTION_TRAY_TAG).assertIsDisplayed()
    }

    @Test
    fun `songs that needed a question first leave the selection once they are in`() {
        accept = false
        showPage()
        val add = composeRule.onNodeWithText(resources.getString(R.string.selection_queue_end))
        composeRule.runOnIdle { selected = listOf(songs[1]) }
        add.performClick()
        composeRule.runOnIdle { assertEquals("still being asked", true, selecting); agree() }
        composeRule.runOnIdle { assertEquals(false, selecting) }

        composeRule.runOnIdle { selecting = true; selected = listOf(songs[2]) }
        add.performClick()
        composeRule.runOnIdle { selected = listOf(songs[2], songs[3]) }
        composeRule.runOnIdle { agree() }
        composeRule.runOnIdle { assertEquals("other songs were chosen in the meantime", true, selecting) }
    }

    @Test
    fun `a tray on a page that is not shown leaves the notices of other pages alone`() {
        showPage()
        composeRule.runOnIdle { selected = listOf(songs[1]) }
        composeRule.runOnIdle { assertEquals(SelectionTrayTallHeight + SelectionTrayGap, raised.reserved); onScreen = false }
        composeRule.runOnIdle { assertEquals(0.dp to 0.dp, raised.reserved to raised.lift.height); onScreen = true }
        composeRule.runOnIdle { assertEquals(SelectionTrayTallHeight + SelectionTrayGap, raised.reserved) }
    }

    @Test
    fun `a second tap while the tray leaves does not add the songs again`() {
        showPage()
        composeRule.runOnIdle { selected = listOf(songs[1]) }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        val add = composeRule.onNodeWithText(resources.getString(R.string.selection_queue_end))
        add.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.mainClock.advanceTimeBy(48)
        add.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.mainClock.autoAdvance = true

        composeRule.runOnIdle { assertEquals(1, queued.size) }
    }

    @Test
    fun `two taps before the page is drawn again add the songs once`() {
        // 有的页面把选中的歌算好再交过来，重组以前读到的还是同一批
        selected = listOf(songs[1], songs[2])
        showPage { val chosen = selected; { chosen } }
        val add = composeRule.onNodeWithText(resources.getString(R.string.selection_queue_end))
        composeRule.runOnIdle {
            val tap = add.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            tap()
            tap()
            assertEquals(1, queued.size)
        }

        composeRule.runOnIdle { selecting = true; selected = listOf(songs[1], songs[2]) }
        add.performClick()
        composeRule.runOnIdle { assertEquals("the same songs can be added again later", 2, queued.size) }
    }

    @Test
    fun `the icons act on the chosen songs and the selection ends when one of them is done`() {
        tools = SelectionTools(
            onAddToPlaylist = { request -> handled += "playlist" to request.songs },
            onDownload = { songs, onStarted -> handled += "download" to songs; onStarted() },
            removal = SelectionRemoval { handled += "remove" to selected }
        )
        showPage()
        val chosen = listOf(songs[1], localSong, songs[2])
        fun tap(label: Int): Boolean {
            composeRule.runOnIdle { handled.clear(); selecting = true; selected = chosen }
            composeRule.onNodeWithContentDescription(resources.getString(label)).performClick()
            composeRule.waitForIdle()
            return selecting
        }

        assertTrue("choosing a playlist comes first", tap(CoreCommonR.string.playlist_add_to))
        assertEquals(listOf("playlist" to chosen), handled)
        assertTrue("the page asks before removing", tap(CoreCommonR.string.common_delete_selected))
        assertEquals(listOf("remove" to chosen), handled)
        assertTrue("what to prepare is chosen first", tap(CoreCommonR.string.song_prepare_title))
        assertEquals("the sheet is open with them", chosen, preparing?.songs)
        composeRule.runOnIdle { closePreparing() }
        composeRule.runOnIdle { assertEquals(null to true, preparing to selecting) }
        tap(CoreCommonR.string.song_prepare_title)
        composeRule.runOnIdle { preparing?.onAdded?.invoke() }
        composeRule.runOnIdle { assertEquals("they are in the list now", false, selecting); closePreparing() }
        assertEquals(false, tap(CoreCommonR.string.cd_download_selected))
        assertEquals("a local file is here already", listOf("download" to listOf(songs[1], songs[2])), handled)
        assertEquals(emptyList<Any>(), queued)
    }

    @Test
    fun `the tools used most come first and keep their place on every page`() {
        val shared = listOf(
            CoreCommonR.string.playlist_add_to, CoreCommonR.string.cd_download_selected, CoreCommonR.string.favorite_add, CoreCommonR.string.song_prepare_title
        )
        val own = listOf(
            R.string.playlist_insert_action, CoreCommonR.string.local_playlist_sync_netease_playlist, CoreCommonR.string.common_delete_selected
        )
        fun leftToRight(labels: List<Int>) = labels.sortedBy {
            composeRule.onNodeWithContentDescription(resources.getString(it)).getUnclippedBoundsInRoot().left
        }
        showPage()
        composeRule.runOnIdle { selected = listOf(songs[1]) }
        assertEquals(shared, leftToRight(shared.reversed()))

        composeRule.runOnIdle { tools = SelectionTools(onMove = SelectionAction {}, onSync = SelectionAction {}, removal = SelectionRemoval {}) }
        assertEquals(shared + own, leftToRight((shared + own).reversed()))
    }

    @Test
    fun `moving and syncing are the page's own business and the selection stays`() {
        tools = SelectionTools(onMove = SelectionAction { handled += "move" to selected }, onSync = SelectionAction { handled += "sync" to selected })
        showPage()
        val chosen = listOf(songs[1], songs[2])
        composeRule.runOnIdle { selected = chosen }
        val move = composeRule.onNodeWithContentDescription(resources.getString(R.string.playlist_insert_action))
        val sync = composeRule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.local_playlist_sync_netease_playlist))
        sync.performClick()
        move.performClick()
        composeRule.runOnIdle { assertEquals(listOf("sync" to chosen, "move" to chosen) to true, handled.toList() to selecting) }

        composeRule.runOnIdle { tools = SelectionTools(onMove = SelectionAction {}, onSync = SelectionAction(enabled = false) {}, busy = true) }
        move.assertIsNotEnabled()
        sync.assertIsNotEnabled()

        composeRule.runOnIdle { tools = SelectionTools() }
        move.assertDoesNotExist()
        sync.assertDoesNotExist()
    }

    @Test
    fun `the download icon does nothing any more once only local files are left`() {
        tools = SelectionTools(onDownload = { songs, _ -> handled += "download" to songs })
        showPage()
        composeRule.runOnIdle { selected = listOf(localSong, songs[1]) }
        composeRule.waitForIdle()
        val download = composeRule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.cd_download_selected))
        composeRule.mainClock.autoAdvance = false
        selected = listOf(localSong)
        composeRule.mainClock.advanceTimeBy(48)
        download.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.mainClock.autoAdvance = true

        composeRule.runOnIdle { assertEquals(emptyList<Any>() to true, handled.toList() to selecting) }
    }

    @Test
    fun `the selection waits until the songs are in the playlist or the download has started`() {
        var finish: () -> Unit = {}
        tools = SelectionTools(onAddToPlaylist = { finish = it.onAdded }, onDownload = { _, onStarted -> finish = onStarted })
        showPage()
        for (label in listOf(CoreCommonR.string.playlist_add_to, CoreCommonR.string.cd_download_selected)) {
            composeRule.runOnIdle { selecting = true; selected = listOf(songs[1], songs[2]) }
            val icon = composeRule.onNodeWithContentDescription(resources.getString(label))
            icon.performClick()
            composeRule.runOnIdle { assertEquals("nothing is certain yet", true, selecting); finish = {} }
            icon.performClick()
            composeRule.runOnIdle { assertEquals("it can be tried again after a refusal", true, selecting); selected = listOf(songs[1]) }
            composeRule.runOnIdle { finish() }
            composeRule.runOnIdle { assertEquals("what is left was among them", false, selecting) }

            composeRule.runOnIdle { selecting = true; selected = listOf(songs[1]) }
            icon.performClick()
            composeRule.runOnIdle { selected = listOf(songs[1], songs[5]) }
            composeRule.runOnIdle { finish() }
            composeRule.runOnIdle { assertEquals("another song was chosen in the meantime", true, selecting) }
        }
    }

    @Test
    fun `favorites that could not be written stay selected, and two quick taps write once`() {
        showPage()
        val heart = composeRule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.favorite_add))
        val chosen = listOf(songs[1], songs[2])
        composeRule.runOnIdle { selected = chosen }
        repeat(2) { heart.performClick() }
        composeRule.runOnIdle { assertEquals(listOf(chosen) to true, favorited.toList() to selecting); favoriteWritten(false) }

        composeRule.runOnIdle { assertEquals("still there to try again", true, selecting) }
        heart.performClick()
        composeRule.runOnIdle { assertEquals(listOf(chosen, chosen), favorited); favoriteWritten(true) }
        composeRule.runOnIdle { assertEquals(false, selecting) }
    }

    @Test
    fun `a slow action from the round before does not end the new one`() {
        accept = false
        var added: () -> Unit = {}
        tools = SelectionTools(onAddToPlaylist = { added = it.onAdded })
        showPage()
        val slowActions = listOf<Pair<() -> Any, () -> Unit>>(
            { composeRule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.playlist_add_to)).performClick() } to { added() },
            { composeRule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.favorite_add)).performClick() } to { favoriteWritten(true) },
            { composeRule.onNodeWithText(resources.getString(R.string.selection_queue_end)).performClick() } to { agree() }
        )
        for ((start, finish) in slowActions) {
            composeRule.runOnIdle { selecting = true; selected = listOf(songs[1], songs[2]) }
            start()
            composeRule.runOnIdle { selecting = false; selected = emptyList() }
            composeRule.runOnIdle { selecting = true; selected = listOf(songs[2]) }
            composeRule.runOnIdle { finish() }
            composeRule.runOnIdle { assertEquals(true to listOf(songs[2]), selecting to selected); selecting = false; selected = emptyList() }
            composeRule.waitForIdle()
        }
    }

    @Test
    fun `favorites are added at once unless a local file needs a word about sync`() {
        showPage()
        val heart = composeRule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.favorite_add))
        composeRule.runOnIdle { selected = listOf(songs[1], songs[2]) }
        heart.performClick()
        composeRule.runOnIdle { favoriteWritten(true) }
        composeRule.runOnIdle { assertEquals(listOf(listOf(songs[1], songs[2])) to false, favorited.toList() to selecting) }

        composeRule.runOnIdle { favorited.clear(); selecting = true; selected = listOf(songs[1], localSong) }
        heart.performClick()
        composeRule.onNodeWithText(resources.getString(CoreCommonR.string.action_cancel)).performClick()
        composeRule.runOnIdle { assertEquals("nothing happened yet", emptyList<Any>() to true, favorited.toList() to selecting) }

        heart.performClick()
        composeRule.onNodeWithText(resources.getString(CoreCommonR.string.local_song_sync_confirm_title)).assertIsDisplayed()
        composeRule.onNodeWithText(resources.getString(CoreCommonR.string.action_confirm)).performClick()
        composeRule.runOnIdle { favoriteWritten(true) }
        composeRule.runOnIdle { assertEquals(listOf(listOf(songs[1], localSong)) to false, favorited.toList() to selecting) }
    }

    @Test
    fun `the tray offers only what the page and the songs allow`() {
        tools = SelectionTools(removal = SelectionRemoval {})
        showPage()
        composeRule.runOnIdle { selected = listOf(localSong) }
        composeRule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.cd_download_selected)).assertDoesNotExist()
        val height = composeRule.onNodeWithTag(SELECTION_TRAY_TAG).getUnclippedBoundsInRoot()

        composeRule.runOnIdle { selected = listOf(localSong, songs[1]) }
        composeRule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.cd_download_selected)).assertIsEnabled()
        assertEquals("the tray stays as it is", height, composeRule.onNodeWithTag(SELECTION_TRAY_TAG).getUnclippedBoundsInRoot())

        composeRule.runOnIdle { tools = SelectionTools(removal = SelectionRemoval {}, busy = true) }
        composeRule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.cd_download_selected)).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.common_delete_selected)).assertIsNotEnabled()

        composeRule.runOnIdle { tools = SelectionTools(canFavorite = false, canDownload = false) }
        for (gone in listOf(CoreCommonR.string.favorite_add, CoreCommonR.string.cd_download_selected, CoreCommonR.string.common_delete_selected)) {
            composeRule.onNodeWithContentDescription(resources.getString(gone)).assertDoesNotExist()
        }
        composeRule.onNodeWithContentDescription(resources.getString(CoreCommonR.string.playlist_add_to)).assertIsEnabled()
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-xhdpi")
    fun `a phone on its side keeps the tray in one row`() {
        showPage()
        composeRule.runOnIdle { selected = listOf(songs[1]) }

        val tray = composeRule.onNodeWithTag(SELECTION_TRAY_TAG).getUnclippedBoundsInRoot()
        assertEquals(SelectionTrayHeight, tray.bottom - tray.top)
        assertEquals(SelectionTrayHeight + SelectionTrayGap, raised.reserved)
        val page = composeRule.onNodeWithTag(PAGE).getUnclippedBoundsInRoot()
        assertTrue("no wider than its buttons: $tray", tray.right - tray.left < (page.right - page.left) * 0.75f)
    }

    @Test
    fun `a sheet with only a few songs grows until the whole tray fits`() {
        composeRule.setContent {
            Theme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    SelectionTrayHost(selecting, { selected }, onDone = {}, tools, Modifier.testTag(PAGE)) {
                        Box(Modifier.fillMaxWidth().height(48.dp))
                    }
                }
            }
        }
        composeRule.runOnIdle { selected = listOf(songs[1]) }

        val tray = composeRule.onNodeWithTag(SELECTION_TRAY_TAG).getUnclippedBoundsInRoot()
        assertEquals(SelectionTrayTallHeight, tray.bottom - tray.top)
        assertTrue("$tray", tray.top >= composeRule.onNodeWithTag(PAGE).getUnclippedBoundsInRoot().top)
    }

    @Test
    fun `no language loses a part of its button text`() {
        var shown by mutableStateOf(Language("en", 411, 1f))
        composeRule.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                setLocale(Locale.forLanguageTag(shown.tag))
                fontScale = shown.fontScale
            }
            val localized = LocalContext.current.createConfigurationContext(configuration)
            CompositionLocalProvider(
                LocalContext provides localized, LocalConfiguration provides configuration, LocalResources provides localized.resources,
                // 系统把大字放大得少一些，这样建出来的才和真机一样
                LocalDensity provides Density(localized)
            ) {
                Theme {
                    // 测试窗口只有手机那么宽，宽屏的样子要不受它限制才量得准
                    Box(Modifier.wrapContentWidth(unbounded = true).requiredWidth(shown.width.dp)) {
                        SelectionQueueTray(
                            songs.take(3), remember { mutableFloatStateOf(1f) }, shown.width.dp, onQueue = {},
                            tools = List(shown.tools) { SelectionTool(Icons.Rounded.Download, R.string.playlist_insert_action) {} }, short = shown.width > 450
                        )
                    }
                }
            }
        }
        val cut = mutableListOf<String>()
        // 267 是 320 dp 的手机把界面放大到 120%，240 是分屏和小窗
        val sizes = listOf(320 to 1f, 360 to 1f, 411 to 1f, 360 to 1.3f, 320 to 1.5f, 510 to 1f, 640 to 1f, 1000 to 1f) +
            listOf(240 to 1f, 267 to 1f, 360 to 2f, 510 to 2f, 640 to 2f)
        for (tag in LANGUAGES) for ((width, fontScale) in sizes) {
            composeRule.runOnIdle { shown = Language(tag, width, fontScale, tools = if (width in listOf(240, 267, 510) || fontScale == 2f) 6 else 4) }
            val localized = application.createConfigurationContext(Configuration().apply { setLocale(Locale.forLanguageTag(tag)) })
            val icons = composeRule.onAllNodesWithContentDescription(localized.getString(R.string.playlist_insert_action)).fetchSemanticsNodes()
            val narrowest = icons.minOf { it.size.width / it.layoutInfo.density.density }
            if (narrowest < 32f) cut += "$tag at $width dp: an icon is only $narrowest dp wide"
            for (label in listOf(R.string.selection_queue_next, R.string.selection_queue_end).map(localized::getString)) {
                val layouts = mutableListOf<TextLayoutResult>()
                composeRule.onNodeWithText(label, useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val text = layouts.single()
                // 不换行的文字量出来总是说自己放不下，所以直接比宽度
                val needed = text.multiParagraph.maxIntrinsicWidth
                if (needed > text.size.width + 1f) cut += "$tag at $width dp, text x$fontScale: $label needs $needed, has ${text.size.width}"
            }
        }
        assertEquals(emptyList<String>(), cut)
    }

    @Composable
    private fun Theme(content: @Composable () -> Unit) = NeriTheme(
        followSystemDark = false, forceDark = false, dynamicColor = false,
        seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false, content = content
    )

    private fun showPage(chosen: @Composable () -> () -> List<SongItem> = { { selected } }) = composeRule.setContent {
        Theme {
            CompositionLocalProvider(LocalMiniPlayerHeight provides MINI_PLAYER, LocalRaisedSelectionTrays provides raised, LocalPageOnScreen provides onScreen) {
                SelectionTrayHost(
                    selecting = selecting,
                    songs = chosen(),
                    onDone = { selecting = false; selected = emptyList() },
                    tools = tools,
                    modifier = Modifier.fillMaxSize().testTag(PAGE),
                    queue = { _, chosen, placement, onLater ->
                        queued += chosen to placement
                        agree = onLater
                        if (accept) chosen.size else 0
                    },
                    favorite = { _, chosen, onResult -> favorited += chosen; favoriteWritten = onResult },
                    prepare = { request, onDismiss ->
                        DisposableEffect(request) {
                            preparing = request
                            closePreparing = onDismiss
                            onDispose { preparing = null }
                        }
                    }
                ) {
                    val list = rememberLazyListState()
                    LaunchedEffect(Unit) { if (startAtEnd) list.scrollToItem(songs.lastIndex) }
                    LazyColumn(
                        state = list,
                        contentPadding = PaddingValues(bottom = MINI_PLAYER).aboveSelectionTray(list),
                        modifier = Modifier.fillMaxSize().absolutePadding(left = leftColumn).then(if (leftColumn > 0.dp) Modifier.holdsSelectionTray() else Modifier)
                    ) {
                        items(songs.size) { index ->
                            Box(Modifier.fillMaxWidth().height(64.dp).testTag(if (index == songs.lastIndex) LAST_ROW else "row-$index")) {
                                Text(songs[index].name)
                            }
                        }
                    }
                    HapticFloatingActionButton(
                        onClick = {},
                        modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 16.dp + MINI_PLAYER, end = 16.dp).testTag(FAB)
                    ) { Text("L") }
                }
            }
        }
    }

    private val localSong = song(99).copy(localFilePath = "/music/99.flac")

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "Album", 1L, 1_000L, null)

    private data class Language(val tag: String, val width: Int, val fontScale: Float, val tools: Int = 4)

    private companion object {
        val LANGUAGES = listOf("en", "zh-CN", "zh-TW", "de", "es", "fr", "id", "it", "ja", "ko", "pt", "ru", "th", "tr", "vi")
        val MINI_PLAYER = 120.dp
        const val PAGE = "page"
        const val FAB = "locate"
        const val LAST_ROW = "last-row"
    }
}
