package moe.ouom.neriplayer.ui.component.comment

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.content.ClipboardManager
import android.content.Context
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.data.model.comments.CommentPlatform
import moe.ouom.neriplayer.data.model.comments.CommentError
import moe.ouom.neriplayer.data.model.comments.CommentSort
import moe.ouom.neriplayer.data.model.comments.CommentSource
import moe.ouom.neriplayer.data.model.comments.SongComment
import moe.ouom.neriplayer.data.model.comments.CommentQuote
import moe.ouom.neriplayer.data.model.comments.CommentReplyTarget
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassOverscrollFactory
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.testutil.UiFailureDiagnostics
import moe.ouom.neriplayer.ui.viewmodel.CommentListStatus
import moe.ouom.neriplayer.ui.viewmodel.CommentUiState
import moe.ouom.neriplayer.ui.viewmodel.CommentReplyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import moe.ouom.neriplayer.R as AppR

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
class CommentSheetTest {
    @get:Rule val composeRule = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun prepare() = assumeComposeHostAvailable()

    @Test
    fun sortingAndLikeActionsHaveAccessibleControlsAndFloors() {
        val state = mutableStateOf(sampleState())
        var likedId: String? = null
        composeRule.setContent {
            MaterialTheme {
                CommentSheetContent(
                    ui = state.value, offlineMode = false, onRefresh = {}, onRetry = {}, onLoadMore = {},
                    onSort = { state.value = state.value.copy(sort = it) },
                    onLike = { likedId = it; state.value = state.value.copy(likingIds = setOf(it)) },
                    onDismissLikeError = {}
                )
            }
        }
        composeRule.onNodeWithText("#1").assertExists()
        composeRule.onNodeWithContentDescription(context.getString(AppR.string.comment_sort)).performClick()
        composeRule.onNodeWithText(context.getString(AppR.string.comment_sort_newest)).performClick()
        composeRule.runOnIdle { assertEquals(CommentSort.NEWEST, state.value.sort) }
        composeRule.onNodeWithContentDescription(context.getString(AppR.string.comment_like)).assertIsEnabled().performClick()
        composeRule.runOnIdle { assertEquals("1", likedId) }
        composeRule.onNodeWithContentDescription(context.getString(AppR.string.comment_like)).assertIsNotEnabled()
    }

    @Test fun lightLayoutAndScrolledList() = renderPreview(dark = false, fontScale = 1f)
    @Test fun darkLayoutAtLargeFont() = renderPreview(dark = true, fontScale = 1.3f)
    @Test fun cleanLightLayoutAndScrolledList() = renderPreview(dark = false, fontScale = 1f, clean = true)
    @Test fun cleanDarkLayoutAtLargeFont() = renderPreview(dark = true, fontScale = 1.3f, clean = true)

    @Test
    fun longPressHighlightDoesNotCoverCardCorners() {
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.width(360.dp).background(Color.White)) {
                    CommentItem(
                        comment = sampleState().comments.single(), floor = 1, offlineMode = false,
                        isLiking = false, likeEnabled = true, onLike = {}, onReply = {}, onToggleReplies = {},
                        repliesExpanded = false, hasReplyThread = false, replyEnabled = true,
                        modifier = Modifier.testTag("highlight-card")
                    )
                }
            }
        }
        val card = composeRule.onNodeWithTag("highlight-card")
        val before = card.captureToImage().asAndroidBitmap().getPixel(2, 2)
        card.performTouchInput { longClick(Offset(width / 2f, 24f)) }
        composeRule.waitForIdle()
        val after = card.captureToImage().asAndroidBitmap()
        File(context.cacheDir, "comment-long-press.png").outputStream().use {
            after.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        assertEquals(before, after.getPixel(2, 2))
    }

    @Test
    fun openingWithRetainedReplyDoesNotFocusEditorButExplicitReplyDoes() = withSoftwareKeyboard {
        val state = mutableStateOf(sampleState().copy(
            replyTarget = CommentReplyTarget("1", "1", "海边的风"), draft = "未发出的回复"
        ))
        val visible = mutableStateOf(true)
        val sheetFocused = AtomicBoolean(false)
        composeRule.setContent {
            MaterialTheme {
                if (visible.value) {
                    ModalBottomSheet(onDismissRequest = {}, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                        val focused = LocalWindowInfo.current.isWindowFocused
                        SideEffect { sheetFocused.set(focused) }
                        CommentSheetContent(
                            ui = state.value, offlineMode = false, onRefresh = {}, onRetry = {}, onLoadMore = {},
                            onSort = {}, onLike = {}, onDismissLikeError = {},
                            onReply = { state.value = state.value.copy(replyTarget = it) }
                        )
                    }
                }
            }
        }
        UiFailureDiagnostics.onFailure("comment-retained-reply-initial-focus") {
            composeRule.waitUntil(timeoutMillis = 5_000L) { sheetFocused.get() }
        }
        composeRule.onNodeWithTag("comment-draft").assertIsNotFocused()
        waitForKeyboardVisibility(false)
        composeRule.onNodeWithText(state.value.comments.single().content).performClick()
        composeRule.onNodeWithTag("comment-draft").assertIsNotFocused()
        composeRule.onNodeWithText(context.getString(AppR.string.comment_copy)).performClick()
        composeRule.onNodeWithText(state.value.comments.single().content).performTouchInput { longClick() }
        composeRule.onNodeWithText(context.getString(AppR.string.comment_reply)).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onNodeWithTag("comment-draft").fetchSemanticsNode()
                .config[SemanticsProperties.Focused]
        }
        composeRule.onNodeWithTag("comment-draft").assertIsFocused()
        waitForKeyboardVisibility(true)
        composeRule.runOnIdle { visible.value = false; sheetFocused.set(false) }
        composeRule.waitForIdle()
        waitForKeyboardVisibility(false)
        composeRule.runOnIdle { visible.value = true }
        composeRule.waitUntil(timeoutMillis = 5_000L) { sheetFocused.get() }
        composeRule.onNodeWithTag("comment-draft").assertIsNotFocused()
        waitForKeyboardVisibility(false)
    }

    @Test
    fun longPressCopiesExactContentAndCanReplyToNestedComment() {
        val original = sampleState().comments.single()
        val child = original.copy(id = "2", content = "楼中楼正文\nSecond line", username = "回复者", rootId = "1")
        val state = mutableStateOf(sampleState().copy(comments = listOf(original.copy(
            quotedComments = listOf(CommentQuote("原作者", "被回复的内容")),
            previewReplies = listOf(child)
        ))))
        composeRule.setContent {
            MaterialTheme {
                CommentSheetContent(
                    ui = state.value, offlineMode = false, onRefresh = {}, onRetry = {}, onLoadMore = {},
                    onSort = {}, onLike = {}, onDismissLikeError = {},
                    onReply = { state.value = state.value.copy(replyTarget = it) }
                )
            }
        }
        composeRule.onNodeWithText("被回复的内容", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(child.content, useUnmergedTree = true).performTouchInput { longClick() }
        composeRule.onNodeWithText(context.getString(AppR.string.comment_copy)).performClick()
        UiFailureDiagnostics.onFailure("comment-nested-reply-clipboard") {
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.primaryClip?.getItemAt(0)?.text?.toString() == child.content
            }
        }
        composeRule.onNodeWithText(child.content, useUnmergedTree = true).performTouchInput { longClick() }
        composeRule.onNodeWithText(context.getString(AppR.string.comment_reply)).performClick()
        composeRule.runOnIdle {
            assertEquals("2", state.value.replyTarget?.commentId)
            assertEquals("1", state.value.replyTarget?.rootId)
        }
        composeRule.onNodeWithText(context.getString(AppR.string.comment_reply_to, child.username)).assertIsDisplayed()
    }

    @Test
    fun replyThreadExpandsAndCollapsesWithoutLosingRoot() {
        val original = sampleState().comments.single()
        val state = mutableStateOf(sampleState())
        composeRule.setContent {
            MaterialTheme {
                CommentSheetContent(
                    ui = state.value, offlineMode = false, onRefresh = {}, onRetry = {}, onLoadMore = {},
                    onSort = {}, onLike = {}, onDismissLikeError = {},
                    onToggleReplies = {
                        val thread = state.value.replyThreads[it]
                        state.value = state.value.copy(replyThreads = mapOf(it to (thread?.copy(expanded = !thread.expanded)
                            ?: CommentReplyState(comments = listOf(original.copy(id = "2", content = "完整回复")), hasMore = false))))
                    }
                )
            }
        }
        composeRule.onNodeWithText(context.getString(AppR.string.comment_reply_count_format, "6")).performClick()
        composeRule.onNodeWithText("完整回复", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText(context.getString(AppR.string.comment_collapse_replies)).performClick()
        composeRule.onNodeWithText("完整回复").assertDoesNotExist()
        composeRule.onNodeWithText("#1").assertIsDisplayed()
        composeRule.runOnIdle {
            state.value = state.value.copy(
                comments = listOf(original.copy(replyCount = 0L)),
                replyThreads = mapOf("1" to CommentReplyState(expanded = false, hasMore = false))
            )
        }
        composeRule.onNodeWithText(context.getString(AppR.string.comment_reply_count_format, "0")).performClick()
        composeRule.onNodeWithText(context.getString(AppR.string.comment_empty_replies)).assertExists()
    }

    @Test
    fun composerKeepsSendVisibleWithKeyboardAndDisablesItWhileSending() = verifyComposer(clean = false)

    @Test
    fun cleanComposerKeepsSendVisibleWithKeyboardAndDisablesItWhileSending() = verifyComposer(clean = true)

    private fun verifyComposer(clean: Boolean) = withSoftwareKeyboard {
        val state = mutableStateOf(sampleState())
        val sheetFocused = AtomicBoolean(false)
        composeRule.setContent {
            PreviewTheme(clean = clean, dark = false) {
                ModalBottomSheet(onDismissRequest = {}, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                    val focused = LocalWindowInfo.current.isWindowFocused
                    SideEffect { sheetFocused.set(focused) }
                    Box(Modifier.testTag("comment-preview")) {
                        CommentSheetContent(
                            ui = state.value, offlineMode = false, onRefresh = {}, onRetry = {}, onLoadMore = {},
                            onSort = {}, onLike = {}, onDismissLikeError = {},
                            onDraft = { state.value = state.value.copy(draft = it) },
                            onSend = { state.value = state.value.copy(isSending = true) }
                        )
                    }
                }
            }
        }
        UiFailureDiagnostics.onFailure("comment-composer-initial-focus") {
            composeRule.waitUntil(timeoutMillis = 5_000L) { sheetFocused.get() }
        }
        composeRule.onNodeWithTag("comment-send").assertIsNotEnabled()
        composeRule.onNodeWithTag("comment-draft").performClick().performTextInput("准备发送的评论")
        waitForKeyboardVisibility(true)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("comment-send").assertIsDisplayed().assertIsEnabled()
        savePreview(if (clean) "clean-comment-keyboard" else "comment-keyboard")
        val screenshot = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        File(context.cacheDir, if (clean) "clean-comment-keyboard-screen.png" else "comment-keyboard-screen.png").outputStream().use {
            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        composeRule.onNodeWithTag("comment-send").performClick().assertIsNotEnabled()
        composeRule.onNodeWithTag("comment-draft").assertIsNotEnabled()
    }

    private fun withSoftwareKeyboard(test: () -> Unit) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun shell(command: String): String = automation
            .executeShellCommand(command).use { descriptor ->
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText().trim() }
            }
        val previous = shell("settings get secure show_ime_with_hard_keyboard")
        val previousFlags = automation.serviceInfo.flags
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            shell("settings put secure show_ime_with_hard_keyboard 1")
            test()
        } finally {
            if (previous == "null") shell("settings delete secure show_ime_with_hard_keyboard")
            else shell("settings put secure show_ime_with_hard_keyboard $previous")
            automation.serviceInfo = automation.serviceInfo.apply { flags = previousFlags }
        }
    }

    private fun waitForKeyboardVisibility(visible: Boolean) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            automation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } == visible
        }
    }

    @Test
    fun switchingSortKeepsCommentsAndSheetBoundsThroughLoadingFailureAndEmptyResult() {
        val state = mutableStateOf(sampleState())
        composeRule.setContent {
            MaterialTheme {
                CommentSheetContent(
                    ui = state.value, offlineMode = false, onRefresh = {}, onRetry = {}, onLoadMore = {},
                    onSort = { state.value = state.value.copy(pendingSort = it) },
                    onLike = {}, onDismissLikeError = {}
                )
            }
        }
        val bounds = composeRule.onNodeWithTag("comment-sheet-content").fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithContentDescription(context.getString(AppR.string.comment_sort)).performClick()
        composeRule.onNodeWithText(context.getString(AppR.string.comment_sort_newest)).performClick()
        composeRule.onNodeWithText("#1").assertIsDisplayed()
        composeRule.onNodeWithText(sampleState().comments.single().content).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(AppR.string.comment_sort_loading)).assertIsDisplayed()
        assertEquals(bounds, composeRule.onNodeWithTag("comment-sheet-content").fetchSemanticsNode().boundsInRoot)
        composeRule.runOnIdle { state.value = state.value.copy(pendingSort = null, error = CommentError.NETWORK) }
        composeRule.onNodeWithText("#1").assertIsDisplayed()
        assertEquals(bounds, composeRule.onNodeWithTag("comment-sheet-content").fetchSemanticsNode().boundsInRoot)
        composeRule.runOnIdle {
            state.value = state.value.copy(status = CommentListStatus.EMPTY, comments = emptyList(), error = null)
        }
        composeRule.onNodeWithText(context.getString(AppR.string.comment_empty)).assertIsDisplayed()
        assertEquals(bounds, composeRule.onNodeWithTag("comment-sheet-content").fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun switchingScrolledSortsRendersOnlyTheNewFirstPage() = verifySortDuringDrag(pullToRefresh = false)

    @Test
    fun switchingSortDuringPullDoesNotKeepTheOldRefreshIndicator() = verifySortDuringDrag(pullToRefresh = true)

    private fun verifySortDuringDrag(pullToRefresh: Boolean) {
        val hot = sampleState(many = true)
        val recommended = hot.copy(
            sort = CommentSort.RECOMMENDED,
            comments = hot.comments.map {
                it.copy(
                    id = "rec-${it.id}", username = "推荐 ${it.id}",
                    content = "推荐评论 ${it.id}", quotedComments = emptyList()
                )
            }
        )
        val state = mutableStateOf(hot)
        composeRule.setContent {
            MaterialTheme {
                CommentSheetSurface({}, rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                    CompositionLocalProvider(LocalOverscrollFactory provides AdvancedGlassOverscrollFactory) {
                        Box(Modifier.testTag("comment-preview")) {
                            CommentSheetContent(
                                ui = state.value, offlineMode = false, onRefresh = {}, onRetry = {}, onLoadMore = {},
                                onSort = {}, onLike = {}, onDismissLikeError = {}
                            )
                        }
                    }
                }
            }
        }
        val original = savePreview("comment-hot-initial")
        val list = composeRule.onNodeWithTag("comment-list")
        list.performScrollToIndex(2)
        composeRule.runOnIdle { state.value = hot.copy(pendingSort = CommentSort.RECOMMENDED) }
        composeRule.onNodeWithText("#1").assertIsNotDisplayed()
        composeRule.runOnIdle { state.value = recommended }
        composeRule.onNodeWithText(recommended.comments.first().username, useUnmergedTree = true).assertIsDisplayed()

        // 等待热门结果时继续拖动，让旧列表仍持有滚动或下拉刷新手势
        if (!pullToRefresh) list.performScrollToIndex(1)
        composeRule.runOnIdle { state.value = recommended.copy(pendingSort = CommentSort.HOT) }
        list.performTouchInput {
            val delta = Offset(0f, height * if (pullToRefresh) 0.16f else -0.1f)
            down(center)
            moveBy(delta)
            moveBy(delta)
        }
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.runOnIdle { state.value = hot }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeBy(64L)
            // 已退出语义树的评论仍可能画在标题或输入框上，直接比较面板画面
            val switched = savePreview(if (pullToRefresh) "comment-hot-after-pull" else "comment-hot-after-sort")
            assertTrue("Previous sort overlaps the first page", original.sameAs(switched))
        } finally {
            composeRule.mainClock.autoAdvance = true
            list.performTouchInput { up() }
        }
        composeRule.onNodeWithText("#1").assertIsDisplayed()
    }

    @Test
    fun switchingSortAtEndDoesNotPageUntilTheNewListReachesEnd() {
        val hot = sampleState(many = true)
        val state = mutableStateOf(hot)
        var loads = 0
        composeRule.setContent {
            MaterialTheme {
                CommentSheetContent(
                    ui = state.value, offlineMode = false, onRefresh = {}, onRetry = {}, onLoadMore = { loads++ },
                    onSort = {}, onLike = {}, onDismissLikeError = {}
                )
            }
        }
        val list = composeRule.onNodeWithTag("comment-list")
        list.performScrollToIndex(hot.comments.lastIndex)
        composeRule.runOnIdle { state.value = hot.copy(pendingSort = CommentSort.RECOMMENDED) }
        composeRule.onNodeWithText("#1").assertIsNotDisplayed()
        composeRule.runOnIdle { state.value = hot.copy(error = CommentError.NETWORK) }
        composeRule.onNodeWithText("#1").assertIsNotDisplayed()
        composeRule.runOnIdle { state.value = hot.copy(pendingSort = CommentSort.RECOMMENDED) }
        composeRule.runOnIdle {
            state.value = hot.copy(sort = CommentSort.RECOMMENDED, comments = hot.comments.reversed(), hasMore = true)
        }
        composeRule.onNodeWithText("#1").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, loads) }
        list.performScrollToIndex(hot.comments.lastIndex)
        composeRule.runOnIdle { assertEquals(1, loads) }
    }

    private fun renderPreview(dark: Boolean, fontScale: Float, clean: Boolean = false) {
        composeRule.setContent {
            PreviewTheme(clean, dark) {
                ModalBottomSheet(
                    onDismissRequest = {},
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ) {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                        Box(Modifier.width(360.dp).testTag("comment-preview")) {
                            CommentSheetContent(
                                ui = sampleState(many = true), offlineMode = false,
                                onRefresh = {}, onRetry = {}, onLoadMore = {}, onSort = {}, onLike = {},
                                onDismissLikeError = {}
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        val prefix = if (clean) "clean-" else ""
        savePreview(prefix + if (dark) "comment-dark-large-font" else "comment-light")
        composeRule.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("#1").assertIsNotDisplayed()
        savePreview(prefix + if (dark) "comment-dark-scrolled" else "comment-light-scrolled")
    }

    @Composable
    private fun PreviewTheme(clean: Boolean, dark: Boolean, content: @Composable () -> Unit) {
        if (clean) {
            NeriTheme(
                followSystemDark = false, forceDark = dark, dynamicColor = false,
                seedColorHex = "A8C7FA", uiStyle = UiStyle.Clean, animateColors = false,
                content = content
            )
        } else {
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme(), content = content)
        }
    }

    private fun savePreview(name: String): Bitmap {
        val bitmap = composeRule.onNodeWithTag("comment-preview").captureToImage().asAndroidBitmap()
        File(context.cacheDir, "$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        return bitmap
    }

    private fun sampleState(many: Boolean = false) = CommentUiState(
        source = CommentSource(CommentPlatform.NETEASE, 1L),
        status = CommentListStatus.SUCCESS,
        total = 128L,
        comments = (1..if (many) 12 else 1).map { index ->
            SongComment(
                id = index.toString(), userId = null,
                username = if (index == 1) "海边的风" else "听歌的人 $index",
                avatarUrl = null,
                content = if (index == 1) "前奏一响，就像又回到了那个夏天。戴上耳机，慢慢听完这一首。"
                    else "Some songs feel like a letter from an old friend. 音乐把很远的回忆带到了眼前。",
                likeCount = if (index == 1) 1234L else 28L, replyCount = 6L,
                createTime = 1758800000000L, platform = CommentPlatform.NETEASE,
                userLevel = 7, isLiked = index == 2,
                quotedComments = if (many && index == 1) listOf(CommentQuote("昨天的听众", "每次听到这里，都会想起那段日子。")) else emptyList()
            )
        }
    )
}
