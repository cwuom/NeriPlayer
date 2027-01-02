package moe.ouom.neriplayer.ui.screen.playlist.detail

import android.content.Context
import android.view.View
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTools
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernDockedSearchSlot
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.common.R as CoreCommonR

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h800dp")
class PlaylistSearchRevealTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val keyboard = RecordingKeyboard()
    private val listState = LazyListState()
    private val input = mutableStateOf(TextFieldValue())
    private val onPage = mutableStateOf(true)
    private val selecting = mutableStateOf(false)
    private var showSearch by mutableStateOf(false)
    private var headerFocused by mutableStateOf(false)
    private var dockedFocused by mutableStateOf(false)
    private lateinit var scope: CoroutineScope
    private lateinit var view: View

    @Test
    fun `an empty search box leaves with the header and never comes back by itself`() {
        showPage()
        tapSearch()
        assertEquals(1, keyboard.shown)

        composeRule.mainClock.autoAdvance = false
        scrollTo(SONG_COUNT / 2)
        repeat(40) { frame ->
            composeRule.mainClock.advanceTimeByFrame()
            assertEquals("the box came out below the top bar at frame $frame", 0, visibleSearchBoxes())
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertFalse("search is still open although its box is gone", showSearch)
        assertEquals("scrolling opened the keyboard", 1, keyboard.shown)
    }

    @Test
    fun `one tap opens the box again after it left with the header`() {
        showPage()
        tapSearch()
        scrollAndSettle(SONG_COUNT / 2)

        tapSearch()

        assertTrue(showSearch)
        assertEquals(1, visibleSearchBoxes())
        scrollAndSettle(SONG_COUNT / 2 + 3)
        assertEquals("a box opened in the middle of the list stays there", 1, visibleSearchBoxes())
    }

    @Test
    fun `a box with text stays in reach without opening the keyboard again`() {
        showPage()
        tapSearch()
        type("song")

        scrollAndSettle(SONG_COUNT / 2)

        assertTrue(showSearch)
        assertEquals(1, visibleSearchBoxes())
        assertFalse("the closed keyboard would come back with the focus", dockedFocused)
        assertEquals("scrolling opened the keyboard", 1, keyboard.shown)
        scrollAndSettle(0)
        assertEquals("scrolling back opened the keyboard", 1, keyboard.shown)
        assertEquals(1, visibleSearchBoxes())
    }

    @Test
    fun `typing goes on in the box below the top bar`() {
        showPage()
        openSoftKeyboard()
        tapSearch()
        type("song")

        scrollAndSettle(SONG_COUNT / 2)
        assertTrue("the focus was lost while typing", dockedFocused)

        scrollAndSettle(0)
        assertTrue("the focus did not return to the header", headerFocused)
    }

    @Test
    fun `typing goes on while the list is dragged past the header and back`() {
        showPage()
        openSoftKeyboard()
        tapSearch()
        type("song")

        creepWhileTyping(CREEP_STEP) { listState.firstVisibleItemIndex >= 4 }
        assertTrue("the focus did not move below the top bar", dockedFocused)
        creepWhileTyping(-CREEP_STEP) { !listState.canScrollBackward }
        assertTrue("the focus did not return to the header", headerFocused)
        assertEquals(1, visibleSearchBoxes())
    }

    @Test
    fun `selecting songs right after opening the search keeps the keyboard closed`() {
        showPage()
        composeRule.mainClock.autoAdvance = false
        searchButton().performClick()
        repeat(3) { composeRule.mainClock.advanceTimeByFrame() }
        selecting.value = true
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals("the keyboard opened while selecting", 0, keyboard.shown)

        selecting.value = false
        composeRule.waitForIdle()
        assertEquals("leaving the selection opened the keyboard", 0, keyboard.shown)
    }

    @Test
    fun `a box that appears late still gets the focus and the keyboard`() {
        val progress = mutableFloatStateOf(0f)
        showDockedBox(progress)
        scrollAndSettle(SONG_COUNT / 2)
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            showSearch = true
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeBy(LATE_BOX_MS)
        assertEquals("nothing is on the page yet", 0, visibleSearchBoxes())

        progress.floatValue = 1f
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertTrue("the box opened without the focus", dockedFocused)
        assertEquals(1, keyboard.shown)
    }

    @Test
    fun `coming back to the page or leaving the selection does not open the keyboard`() {
        showPage()
        tapSearch()
        assertEquals(1, keyboard.shown)

        onPage.value = false
        composeRule.waitForIdle()
        onPage.value = true
        composeRule.waitForIdle()
        selecting.value = true
        composeRule.waitForIdle()
        selecting.value = false
        composeRule.waitForIdle()

        assertTrue(showSearch)
        assertEquals(1, keyboard.shown)
    }

    @Test
    fun `opening from a half hidden header scrolls the box into view`() {
        showPage()
        scrollAndSettle(1)

        tapSearch()

        assertEquals(0, listState.firstVisibleItemIndex)
        assertEquals(0, listState.firstVisibleItemScrollOffset)
        assertEquals(1, visibleSearchBoxes())
        assertTrue(headerFocused)
    }

    @Test
    fun `the box opens quickly and settles without a jump`() {
        showPage(autoShowKeyboard = false)
        val closed = firstSongTop()
        composeRule.mainClock.autoAdvance = false
        searchButton().performClick()
        val tops = mutableListOf(closed)
        repeat(30) {
            composeRule.mainClock.advanceTimeByFrame()
            tops += firstSongTop()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        val opened = firstSongTop()
        val steps = tops.zipWithNext { before, after -> after - before }
        val distance = opened - closed

        assertTrue("the list did not make room: $tops", distance > 70f)
        assertTrue("the list moved back: $steps", steps.all { it >= -0.5f })
        assertTrue("one frame moved too far: $steps", steps.max() <= 16f)
        assertTrue("half the way took too long: $tops", tops.indexOfFirst { it - closed >= distance / 2 } <= 6)
        assertTrue("the box was still moving after a quarter of a second: $tops", opened - tops[16] <= 1f)
        // 缓出：最快的一帧在前面三分之一，之后一路放慢
        assertTrue("the motion is not front-loaded: $steps", steps.indexOf(steps.max()) <= 5)
    }

    private fun showPage(autoShowKeyboard: Boolean = true) = showContent {
        if (onPage.value) Page(autoShowKeyboard)
    }

    private fun showContent(content: @Composable () -> Unit) {
        composeRule.setContent {
            scope = rememberCoroutineScope()
            view = LocalView.current
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                NeriTheme(
                    followSystemDark = false, forceDark = false, dynamicColor = false,
                    seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false
                ) {
                    content()
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Composable
    private fun Page(autoShowKeyboard: Boolean) {
        PlaylistModernDetailFrame(
            header = PlaylistModernDetailHeader("list", "header", "Mix", null, "60 songs", true, false),
            search = PlaylistModernDetailSearch(
                showSearch, { showSearch = it }, input.value.text, { input.value = TextFieldValue(it) }, input,
                remember { FocusRequester() }, autoShowKeyboard,
                headerFocused, { headerFocused = it }, dockedFocused, { dockedFocused = it }
            ),
            listState = listState, snackbarHostState = remember { SnackbarHostState() }, onBack = {},
            selectionCount = if (selecting.value) 1 else null, selectedSongs = { emptyList() }, onExitSelection = {},
            selectionTools = SelectionTools(), onLocatePlaying = null,
            playbackActions = { Text("play", Modifier.fillMaxWidth().height(80.dp)) },
            content = {
                items((1..SONG_COUNT).toList(), key = { it }) {
                    Text("song $it", Modifier.fillMaxWidth().height(64.dp).testTag("song-$it"))
                }
            }
        )
    }

    /** 展开进度由测试决定，用来模拟卡顿时输入框晚出现 */
    private fun showDockedBox(progress: State<Float>) = showContent {
        val requester = remember { FocusRequester() }
        val reveal = remember { PlaylistSearchReveal(listState, progress, input, dockDistancePx = 100, canDock = true) }
        PlaylistSearchFocusEffects(reveal, showSearch, false, true, { dockedFocused }, requester, onClose = {})
        Column {
            PlaylistModernDockedSearchSlot(
                revealProgress = { reveal.dockedSlotProgress }, coverUrl = null, offlineMode = true,
                query = input.value.text, onQueryChange = {}, placeholder = "search",
                focusRequester = requester.takeUnless { reveal.focusInHeader },
                dockedProgress = { reveal.dockedVisualProgress },
                hold = { reveal.holdDocked }, onFocusChanged = { dockedFocused = it }, inputState = input
            )
            LazyColumn(state = listState) {
                items((1..SONG_COUNT).toList()) { Text("song $it", Modifier.fillMaxWidth().height(64.dp)) }
            }
        }
    }

    private fun searchButton() = composeRule.onNodeWithContentDescription(
        ApplicationProvider.getApplicationContext<Context>().getString(CoreCommonR.string.cd_search_songs)
    )

    private fun tapSearch() {
        searchButton().performClick()
        composeRule.waitForIdle()
    }

    private fun type(text: String) {
        composeRule.onNode(hasSetTextAction()).performTextInput(text)
        composeRule.waitForIdle()
    }

    /** Robolectric 没有软键盘，直接告诉页面它开着 */
    private fun openSoftKeyboard() {
        composeRule.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 1))
                .setVisible(WindowInsetsCompat.Type.ime(), true)
                .build()
            ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        composeRule.waitForIdle()
    }

    /** 像手指拖动那样一小段一小段地滚，每停一下都要有一个输入框握着焦点 */
    private fun creepWhileTyping(step: Float, arrived: () -> Boolean) {
        repeat(CREEP_LIMIT) {
            if (arrived()) return
            composeRule.runOnUiThread { scope.launch { listState.scrollBy(step) } }
            composeRule.waitForIdle()
            val place = "${listState.firstVisibleItemIndex}+${listState.firstVisibleItemScrollOffset}"
            assertEquals("no box had the focus at $place", 1, focusedSearchBoxes())
        }
        assertTrue("the list never arrived", arrived())
    }

    private fun focusedSearchBoxes(): Int =
        composeRule.onAllNodes(hasSetTextAction() and isFocused()).fetchSemanticsNodes().size

    private fun scrollTo(index: Int) {
        composeRule.runOnUiThread { scope.launch { listState.scrollToItem(index) } }
    }

    private fun scrollAndSettle(index: Int) {
        scrollTo(index)
        composeRule.waitForIdle()
    }

    private fun firstSongTop(): Float = composeRule.onNodeWithTag("song-1").getUnclippedBoundsInRoot().top.value

    /** 滚出屏幕但还握着焦点的输入框仍在组合里，只数页面上看得见的 */
    private fun visibleSearchBoxes(): Int = composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().count { node ->
        node.layoutInfo.isPlaced && node.boundsInRoot.height > 1f
    }

    private class RecordingKeyboard : SoftwareKeyboardController {
        var shown = 0

        override fun show() {
            shown++
        }

        override fun hide() = Unit
    }

    private companion object {
        const val SONG_COUNT = 60
        const val CREEP_STEP = 24f
        const val CREEP_LIMIT = 60

        /** 比开始要焦点的时间晚，但还在重试的范围里 */
        const val LATE_BOX_MS = 300L
    }
}
