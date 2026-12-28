package moe.ouom.neriplayer.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAncestors
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.toSize
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.activity.MainActivity
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.persistence.stats.flushPlaybackStatsPendingWrites
import moe.ouom.neriplayer.core.player.persistence.PlaybackQueueRoomStore
import moe.ouom.neriplayer.core.startup.debug.DebugBuildWarningRepository
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScaleTarget
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import moe.ouom.neriplayer.data.model.playback.PersistedState
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.appearance.PreviewThemePromptRepository
import moe.ouom.neriplayer.data.settings.dataStore
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.data.stats.PlaybackStatsCursor
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.theme.NeriMotionStyle
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.testutil.grantRuntimePermissions
import moe.ouom.neriplayer.testutil.performNativeBack
import moe.ouom.neriplayer.testutil.performNativeClick
import moe.ouom.neriplayer.testutil.playbackRuntimePermissions
import moe.ouom.neriplayer.testutil.UiFailureDiagnostics
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class NowPlayingLandscapeFlowTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val originalCleanMotion = NeriMotionStyle.clean

    @After
    fun restoreMotionStyle() {
        NeriMotionStyle.clean = originalCleanMotion
    }

    @Test
    fun selectedSettingsSearch_opensRealLandscapePlayerWithoutSelectionOverlay() {
        assumeComposeHostAvailable()
        assumeTrue("仅在 API 35 及以上的模拟器运行真实播放流程", Build.VERSION.SDK_INT >= 35 &&
            Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uiStyle = InstrumentationRegistry.getArguments().getString("playerUiStyle")
            ?.let(UiStyle::valueOf) ?: UiStyle.Clean
        val uiScale = InstrumentationRegistry.getArguments().getString("playerUiScale")?.toFloat() ?: 1f
        val context = instrumentation.targetContext
        assumeTrue("需要至少 480dp 宽的横屏模拟器", context.resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE && context.resources.configuration.screenWidthDp >= 480)
        val phone = context.resources.configuration.smallestScreenWidthDp < 600
        val classicTabletProbe = !phone && uiStyle == UiStyle.Material
        val settings = SettingsRepository(context)
        val autoSettings = AutoSettingsRepository(context)
        val saved = runBlocking { SavedSettings.read(settings) }
        val savedPreferences = runBlocking { context.dataStore.data.first() }
        val savedQueue = runBlocking { SavedPlaybackQueue.read(context) }
        val automation = instrumentation.uiAutomation
        val originalServiceFlags = automation.serviceInfo.flags
        val originalUserRotation = Settings.System.getInt(
            context.contentResolver, Settings.System.USER_ROTATION, UiAutomation.ROTATION_FREEZE_0
        ).coerceIn(UiAutomation.ROTATION_FREEZE_0, UiAutomation.ROTATION_FREEZE_270)
        val originalAutoRotation = Settings.System.getInt(
            context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 1
        ) != 0
        val fixtureDirectory = File(context.cacheDir, "landscape-flow-${System.nanoTime()}")
        check(fixtureDirectory.mkdirs())
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            }
            runBlocking {
                val warning = DebugBuildWarningRepository(context)
                warning.acknowledge()
                settings.setDisclaimerAccepted(true)
                settings.setStartupOnboardingCompleted(true)
                settings.setDefaultStartDestination(Destinations.Settings.route)
                settings.setUiDensityScale(uiScale)
                settings.setUiStyle(uiStyle)
                PreviewThemePromptRepository(context).answer(enable = false)
                settings.setAdvancedLyricsEnabled(false)
                settings.setShowLyricTranslation(true)
                settings.setLyricTranslationUsePhonetic(false)
                settings.setDynamicColor(true)
                settings.setNowPlayingDynamicBackgroundEnabled(true)
                settings.setNowPlayingCoverBlurBackgroundEnabled(false)
                settings.setNowPlayingImmersiveMode(false)
                settings.setShowCoverSourceBadge(true)
                // 工具栏上有歌词按钮时更多菜单不再列出它，先收起来才能检查菜单里的入口
                settings.setNowPlayingToolbarItems(PlaybackToolbarItem.defaults - PlaybackToolbarItem.LYRICS)
                autoSettings.setNowPlayingCoverLyricsEnabled(true)
                autoSettings.setNowPlayingProgressShowQualitySwitch(true)
                autoSettings.setNowPlayingProgressShowAudioCodec(true)
                autoSettings.setNowPlayingProgressShowAudioSpec(true)
                assertTrue(settings.disclaimerAcceptedFlow.filterNotNull().first())
                assertTrue(settings.startupOnboardingCompletedFlow.filterNotNull().first())
                assertTrue(settings.defaultStartDestinationFlow.first() == Destinations.Settings.route)
                assertEquals(uiStyle, settings.uiStyleFlow.first())
                assertTrue(warning.isAcknowledged())
            }
            grantRuntimePermissions(*playbackRuntimePermissions())
            scenario = ActivityScenario.launch(MainActivity::class.java)
            var playLabel = ""
            var backLabel = ""
            var warningTitle = ""
            var copyLabel = ""
            var cutLabel = ""
            scenario.onActivity { activity ->
                if (phone) {
                    assertTrue("手机设置页应锁定竖屏", activity.requestedOrientation ==
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
                } else {
                    assertTrue("平板主界面应保留系统方向", activity.requestedOrientation ==
                        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
                }
                val localizedContext = LanguageManager.localizedContext(
                    activity, LanguageManager.getCurrentLanguage(activity)
                )
                playLabel = localizedContext.getString(CoreCommonR.string.player_play)
                backLabel = localizedContext.getString(CoreCommonR.string.action_back)
                warningTitle = localizedContext.getString(R.string.debug_build_warning_title)
                copyLabel = localizedContext.getString(android.R.string.copy)
                cutLabel = localizedContext.getString(android.R.string.cut)
            }
            composeRule.waitUntil(STARTUP_TIMEOUT_MS) {
                dismissSystemImmersiveConfirmation(automation)
                composeRule.onAllNodes(hasSetTextAction(), useUnmergedTree = true)
                    .fetchSemanticsNodes().size == 1 &&
                    composeRule.onAllNodesWithText(warningTitle).fetchSemanticsNodes().isEmpty()
            }
            if (phone) {
                waitForPhonePortrait(scenario)
            } else {
                composeRule.onNodeWithTag("appNavigationRail").assertIsDisplayed()
            }
            val song = createLocalSong(context, fixtureDirectory, classicTabletProbe)
            scenario.onActivity { activity ->
                PlayerManager.release()
                PlayerManager.initialize(activity.application)
                PlayerManager.playPlaylist(listOf(song), startIndex = 0)
            }
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                val currentSong = PlayerManager.currentSongFlow.value
                currentSong != null && currentSong.id == song.id && currentSong.mediaUri == song.mediaUri &&
                    currentSong.matchedLyric?.contains(LYRIC_LINE) == true && PlayerManager.isPlayingFlow.value
            }
            scenario.onActivity {
                PlayerManager.pause()
                PlayerManager.seekTo(14_000L)
            }
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                !PlayerManager.playbackControlPlayingFlow.value &&
                    PlayerManager.playbackPositionFlow.value in 12_000L..16_000L
            }
            val songName = checkNotNull(PlayerManager.currentSongFlow.value).displayName()
            composeRule.waitUntil(STARTUP_TIMEOUT_MS) {
                composeRule.onAllNodesWithText(songName).fetchSemanticsNodes().isNotEmpty()
            }
            if (!phone) {
                val rail = composeRule.onNodeWithTag("appNavigationRail").fetchSemanticsNode().boundsInRoot
                val miniPlayerTitle = composeRule.onNodeWithText(songName).fetchSemanticsNode().boundsInRoot
                assertTrue("迷你播放器应位于侧栏右侧的主内容区", miniPlayerTitle.left >= rail.right)
                composeRule.onNodeWithTag("miniPlayerPrevious").assertIsDisplayed()
                composeRule.onNodeWithTag("miniPlayerNext").assertIsDisplayed()
            } else {
                composeRule.onNodeWithTag("miniPlayerPrevious").assertDoesNotExist()
                composeRule.onNodeWithTag("miniPlayerNext").assertDoesNotExist()
            }
            val search = composeRule.onNode(hasSetTextAction())
            composeRule.waitUntil(STARTUP_TIMEOUT_MS) {
                dismissSystemImmersiveConfirmation(automation)
                var focused = false
                scenario.onActivity { focused = it.hasWindowFocus() }
                focused
            }
            capture(context, "settings-before-input")
            scenario.onActivity { activity ->
                Log.i("LandscapeFlowTest", "beforeInput requested=${activity.requestedOrientation} " +
                    "orientation=${activity.resources.configuration.orientation} " +
                    "sw=${activity.resources.configuration.smallestScreenWidthDp} " +
                    "width=${activity.resources.configuration.screenWidthDp} " +
                    "height=${activity.resources.configuration.screenHeightDp}")
            }
            search.performClick().performTextReplacement("lyrics")
            instrumentation.uiAutomation.waitForIdle(500, 5_000)
            capture(context, "settings-before-selection")
            search.performTouchInput { longClick(Offset(12f, center.y)) }
            search.assertIsFocused()
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                !search.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange].collapsed &&
                    nativeSelectionMenuShown(setOf(copyLabel, cutLabel))
            }
            capture(context, "settings-selection")

            // 触摸真实迷你播放器，保留系统选择菜单在进入前的状态
            // 动态背景持续请求帧，播放阶段由测试推进时钟，避免等待动画永久空闲
            composeRule.mainClock.autoAdvance = false
            // Clean 在输入时隐藏所有设备的迷你播放器，收起键盘后仍保留焦点和系统选择菜单
            scenario.onActivity { activity ->
                WindowInsetsControllerCompat(activity.window, activity.window.decorView)
                    .hide(WindowInsetsCompat.Type.ime())
            }
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                automation.windows.none { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            }
            search.assertIsFocused()
            assertTrue(!search.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange].collapsed)
            assertTrue(nativeSelectionMenuShown(setOf(copyLabel, cutLabel)))
            capture(context, "settings-selection-keyboard-hidden")
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                composeRule.onNodeWithText(songName, useUnmergedTree = true).isDisplayed()
            }
            // 设置页仍按应用策略竖屏，播放页切回 FULL_USER 时使用明确的横持方向
            if (phone) assertTrue(automation.setRotation(UiAutomation.ROTATION_FREEZE_90))
            composeRule.onNodeWithText(songName, useUnmergedTree = true)
                .assertIsDisplayed().performNativeClick()
            composeRule.mainClock.advanceTimeBy(500L)
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                composeRule.onAllNodesWithTag("nowPlayingWideLayout", useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitForIdle()
            waitForLandscapeCoverReady(songName)
            search.assertIsNotFocused()
            assertTrue(search.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange].collapsed)
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                !nativeSelectionMenuShown(setOf(copyLabel, cutLabel))
            }
            composeRule.onAllNodes(isPopup()).assertCountEquals(0)
            if (!phone) composeRule.onAllNodesWithTag("appNavigationRail").assertCountEquals(0)
            composeRule.onNodeWithTag("nowPlayingWideLayout", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("nowPlayingPlayerPane", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("nowPlayingLyricPane", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithContentDescription(playLabel, useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("nowPlayingBackButton").assertContentDescriptionEquals(backLabel)
            composeRule.onNodeWithContentDescription(songName, useUnmergedTree = true).assertIsDisplayed()
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                val lines = composeRule.onAllNodesWithText(LYRIC_LINE, useUnmergedTree = true)
                lines.fetchSemanticsNodes().indices.any { lines[it].isDisplayed() }
            }
            assertPlaybackInformationVisible(!phone, "nowPlayingLandscapeCoverPage")
            capture(context, "player")
            if (phone) {
                verifyPhoneLandscapeOpensLyricsWithKeyboard(scenario, context)
            } else {
                verifyLandscapeLyricsAction(context, "nowPlayingLandscapeCoverPage")
            }
            verifyLandscapeLyricsPage(context, phone)
            if (!phone) verifyTabletLyricFontTargets(scenario, context)
            if (!phone) verifyImmersiveTabletLyricsAction(context)

            if (phone) {
                verifyCompactEditingWithKeyboard(scenario, context, songName)
                verifyPhonePortraitReturnAndReopening(scenario, context, songName)
            } else {
                verifyTabletPortraitAndLandscape(scenario, context, songName, playLabel)
                if (classicTabletProbe) verifyTabletClassicCoverHandoff(scenario, context, songName)
            }

            Espresso.pressBack()
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                val fields = composeRule.onAllNodes(hasSetTextAction())
                composeRule.onAllNodesWithTag("nowPlayingBackButton").fetchSemanticsNodes().isEmpty() &&
                    composeRule.onAllNodesWithTag("nowPlayingWideLayout", useUnmergedTree = true)
                        .fetchSemanticsNodes().isEmpty() && fields.fetchSemanticsNodes().size == 1 &&
                    fields[0].isDisplayed()
            }
            composeRule.onNode(hasSetTextAction()).assertIsNotFocused()
            assertRequestedOrientation(scenario, if (phone) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
            composeRule.onNodeWithText("lyrics").assertIsDisplayed()
            if (!phone) composeRule.onNodeWithTag("appNavigationRail").assertIsDisplayed()
            assertTrue(!nativeSelectionMenuShown(setOf(copyLabel, cutLabel)))
            val miniPlayerTitle = hasText(songName) and hasAnyAncestor(hasTestTag("appMiniPlayer"))
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                composeRule.onAllNodesWithTag("appMiniPlayer", useUnmergedTree = true)
                    .fetchSemanticsNodes().size == 1 &&
                    composeRule.onAllNodes(miniPlayerTitle, useUnmergedTree = true)
                        .fetchSemanticsNodes().size == 1
            }
            // 平板等覆盖层卸载才恢复迷你播放器，随后还需要完成最长 220ms 的独立入场
            composeRule.mainClock.advanceTimeBy(300L)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("appMiniPlayer", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNode(miniPlayerTitle, useUnmergedTree = true).assertIsDisplayed()
            if (!phone) {
                composeRule.onNodeWithTag("miniPlayerPrevious").assertIsDisplayed()
                composeRule.onNodeWithTag("miniPlayerNext").assertIsDisplayed()
            }
            capture(context, "settings-return")
        } catch (failure: Throwable) {
            runCatching { capture(context, "failure") }
                .onFailure { Log.w("LandscapeFlowTest", "failure screenshot unavailable", it) }
            runCatching { composeRule.onRoot(useUnmergedTree = true).printToLog("LandscapeFlowTest") }
                .onFailure { Log.w("LandscapeFlowTest", "semantics unavailable", it) }
            UiFailureDiagnostics.record("now-playing-landscape-flow", failure)
            throw failure
        } finally {
            try {
                instrumentation.runOnMainSync { PlayerManager.release() }
                scenario?.close()
            } finally {
                composeRule.mainClock.autoAdvance = true
                try {
                    try {
                        assertTrue(automation.setRotation(originalUserRotation))
                    } finally {
                        try {
                            if (originalAutoRotation) {
                                assertTrue(automation.setRotation(UiAutomation.ROTATION_UNFREEZE))
                            }
                        } finally {
                            automation.serviceInfo = automation.serviceInfo.apply { flags = originalServiceFlags }
                        }
                    }
                } finally {
                    try {
                        runBlocking { removeFixturePlaybackStats(context) }
                    } finally {
                        try {
                            runBlocking { savedQueue.restore(context) }
                        } finally {
                            runBlocking {
                                try {
                                    saved.restore(settings, autoSettings)
                                } finally {
                                    context.dataStore.updateData { savedPreferences }
                                }
                            }
                            check(fixtureDirectory.deleteRecursively()) { "未能清理合成本地媒体" }
                        }
                    }
                }
            }
        }
    }

    private data class SavedPlaybackQueue(
        val roomPrimary: Boolean,
        val state: PersistedState?,
        val legacyFiles: Map<String, ByteArray?>
    ) {
        suspend fun restore(context: Context) {
            val store = PlaybackQueueRoomStore(NeriUserDataDatabase.getInstance(context))
            val fixtureRoot = File(context.cacheDir, "landscape-flow-").path
            val onlySyntheticQueue = state?.playlist?.takeIf { it.isNotEmpty() }?.all { song ->
                song.localFilePath?.startsWith(fixtureRoot) == true
            } == true
            if (roomPrimary && state != null && !onlySyntheticQueue) store.replaceSnapshot(state)
            else store.clear()
            legacyFiles.forEach { (name, bytes) ->
                val file = File(context.filesDir, name)
                if (bytes != null) file.writeBytes(bytes)
                else check(!file.exists() || file.delete()) { "未能清理测试播放队列文件" }
            }
            if (!roomPrimary) store.markLegacyJsonPrimary(System.currentTimeMillis())
        }

        companion object {
            suspend fun read(context: Context): SavedPlaybackQueue {
                val store = PlaybackQueueRoomStore(NeriUserDataDatabase.getInstance(context))
                return SavedPlaybackQueue(
                    roomPrimary = store.isRoomPrimary(),
                    state = store.readIfRoomPrimary(),
                    legacyFiles = listOf("last_playlist.json", "last_playback_state.json").associateWith { name ->
                        File(context.filesDir, name).takeIf(File::exists)?.readBytes()
                    }
                )
            }
        }
    }

    private suspend fun removeFixturePlaybackStats(context: Context) {
        flushPlaybackStatsPendingWrites(context)
        val repository = PlaybackStatsRepository.getInstance(context)
        val fixturePath = Regex(Regex.escape(File(context.cacheDir, "landscape-flow-").path) +
            "-?\\d+/landscape\\.wav")
        val query = PlaybackStatsQuery()
        val keys = mutableSetOf<String>()
        var cursor: PlaybackStatsCursor? = null
        do {
            val page = repository.readPage(query, after = cursor)
            page.tracks.filter { stat ->
                stat.localFilePath?.let(fixturePath::matches) == true &&
                    stat.mediaUri == stat.localFilePath
            }.mapTo(keys) { it.identityKey }
            cursor = page.nextCursor
        } while (cursor != null)
        repository.removeTracks(keys)
        withTimeout(10_000L) {
            while (keys.any { repository.getStatForTrack(it) != null }) delay(50L)
        }
        Log.i("LandscapeFlowTest", "removed synthetic playback statistics=${keys.size}")
    }

    @OptIn(ExperimentalTestApi::class)
    private fun verifyPhoneLandscapeOpensLyricsWithKeyboard(
        scenario: ActivityScenario<MainActivity>, context: Context
    ) {
        val localized = LanguageManager.localizedContext(context, LanguageManager.getCurrentLanguage(context))
        val coverTag = "nowPlayingLandscapeCoverPage"
        val lyricsTag = "nowPlayingLandscapeLyricsPage"
        openMoreOptions(scenario, localized)
        val lyrics = scrollPausedOptionIntoView(openLyricsOption(localized), "open lyrics page")
        val input = InstrumentationRegistry.getInstrumentation()
        input.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        lyrics.assertIsDisplayed().requestFocus()
        lyrics.assertIsFocused()
        input.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        waitForLandscapePage(lyricsTag, coverTag)
        lyrics.assertDoesNotExist()
        composeRule.onNodeWithTag("nowPlayingBackButton").performClick()
        waitForLandscapePage(coverTag, lyricsTag)
    }

    private fun verifyLandscapeLyricsPage(context: Context, phone: Boolean) {
        val playerBounds = composeRule.onNodeWithTag("nowPlayingPlayerPane", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val lyricBounds = composeRule.onNodeWithTag("nowPlayingLyricPane", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithTag("nowPlayingPlayerPane", useUnmergedTree = true)
            .performTouchInput { swipeLeft() }
        val swipedPageTag = if (phone) "nowPlayingLandscapeLyricsPage" else "nowPlayingLandscapeCoverPage"
        val absentPageTag = if (phone) "nowPlayingLandscapeCoverPage" else "nowPlayingLandscapeLyricsPage"
        waitForLandscapePage(swipedPageTag, absentPageTag)
        composeRule.onNodeWithTag("nowPlayingWideLayout", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(playerBounds, composeRule.onNodeWithTag("nowPlayingPlayerPane", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot)
        assertEquals(lyricBounds, composeRule.onNodeWithTag("nowPlayingLyricPane", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot)
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            val lines = composeRule.onAllNodesWithText(LYRIC_LINE, useUnmergedTree = true)
            lines.fetchSemanticsNodes().indices.any { lines[it].isDisplayed() }
        }
        assertPlaybackInformationVisible(!phone, swipedPageTag)
        if (!phone) verifyLandscapeLyricsAction(context, swipedPageTag)
        capture(context, "lyrics-page")
        composeRule.onNodeWithTag("nowPlayingPlayerPane", useUnmergedTree = true)
            .performTouchInput { swipeRight() }
        waitForLandscapePage("nowPlayingLandscapeCoverPage", "nowPlayingLandscapeLyricsPage")
        if (phone) {
            composeRule.onNodeWithTag("nowPlayingPlayerPane", useUnmergedTree = true)
                .performTouchInput { swipeLeft() }
            waitForLandscapePage("nowPlayingLandscapeLyricsPage", "nowPlayingLandscapeCoverPage")
            composeRule.onNodeWithTag("nowPlayingBackButton").performClick()
            waitForLandscapePage("nowPlayingLandscapeCoverPage", "nowPlayingLandscapeLyricsPage")
        }
        assertPlaybackInformationVisible(!phone, "nowPlayingLandscapeCoverPage")
        capture(context, "cover-return")
    }

    private fun verifyTabletLyricFontTargets(scenario: ActivityScenario<MainActivity>, context: Context) =
        UiFailureDiagnostics.onFailure("tablet-lyrics-font-targets") {
            val settings = SettingsRepository(context)
            val expected = mapOf(LyricFontScaleTarget.COVER_LYRIC to 0.9f,
                LyricFontScaleTarget.COVER_TRANSLATION to 1.1f,
                LyricFontScaleTarget.LYRICS_PAGE_LYRIC to 1.3f,
                LyricFontScaleTarget.LYRICS_PAGE_TRANSLATION to 1.5f)
            runBlocking { expected.forEach { (target, value) -> settings.setLyricFontScale(target, value) } }
            val localized = LanguageManager.localizedContext(context, LanguageManager.getCurrentLanguage(context))
            val fontTitle = localized.getString(CoreCommonR.string.lyrics_font_size)
            val summary = localized.getString(CoreCommonR.string.settings_lyrics_font_scale_pair_value, 130, 150)
            openMoreOptions(scenario, localized)
            composeRule.waitUntil(5_000L) {
                composeRule.mainClock.advanceTimeBy(64L)
                composeRule.onAllNodesWithText(summary).fetchSemanticsNodes().size == 1
            }
            val summaryRow = scrollPausedOptionIntoView(summary)
            advanceNativeAnimation(scenario, 32L)
            val summaryNode = summaryRow.fetchSemanticsNode()
            Log.i("LandscapeFlowTest", "fontSummary raw=${Rect(summaryNode.positionInRoot, summaryNode.size.toSize())} " +
                "clipped=${summaryNode.boundsInRoot} clock=${composeRule.mainClock.currentTime}")
            summaryRow.assertIsDisplayed()
            scrollPausedOptionIntoView(fontTitle).assertIsDisplayed().performClick()
            advanceNativeAnimation(scenario, 512L)
            composeRule.onNodeWithText("130%").assertIsDisplayed()
            composeRule.onNodeWithText("150%").assertIsDisplayed()
            composeRule.onNodeWithText(localized.getString(CoreCommonR.string.action_done))
                .assertIsDisplayed().performClick()
            advanceNativeAnimation(scenario, 512L)
            scrollPausedOptionIntoView(summary).assertIsDisplayed()
            val scales = runBlocking { settings.lyricFontScalesFlow.first() }
            expected.forEach { (target, value) -> assertEquals("字号不能写入另一页面: $target", value, scales.scaleFor(target), 0.001f) }
            composeRule.onNodeWithText(fontTitle).performNativeBack()
            advanceNativeAnimation(scenario, 512L)
            composeRule.onNodeWithText(fontTitle).assertDoesNotExist()
            composeRule.onNodeWithTag("nowPlayingLandscapeCoverPage", useUnmergedTree = true).assertIsDisplayed()
            capture(context, "tablet-lyrics-font-targets")
        }

    private fun verifyImmersiveTabletLyricsAction(context: Context) {
        val settings = SettingsRepository(context)
        runBlocking { settings.setNowPlayingImmersiveMode(true) }
        composeRule.mainClock.advanceTimeBy(512L)
        verifyLandscapeLyricsAction(context, "nowPlayingLandscapeCoverPage")
        assertPlaybackInformationVisible(true, "nowPlayingLandscapeCoverPage")
        capture(context, "immersive-tablet-lyrics-adjustment")
        runBlocking { settings.setNowPlayingImmersiveMode(false) }
        composeRule.mainClock.advanceTimeBy(512L)
    }

    private fun verifyLandscapeLyricsAction(context: Context, pageTag: String) {
        val localized = LanguageManager.localizedContext(context, LanguageManager.getCurrentLanguage(context))
        val title = localized.getString(CoreCommonR.string.lyrics_adjust_behavior)
        val translation = localized.getString(CoreCommonR.string.settings_show_lyric_translation)
        val phonetics = localized.getString(CoreCommonR.string.lyrics_translation_use_phonetic)
        val doneText = localized.getString(CoreCommonR.string.action_done)
        val page = composeRule.onNodeWithTag(pageTag, useUnmergedTree = true)
        val pageBounds = page.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithTag("nowPlayingLyricsAction").assertDoesNotExist()
        fun openAdjustment() {
            composeRule.onNodeWithContentDescription(localized.getString(CoreCommonR.string.nowplaying_more_options))
                .assertIsDisplayed().performClick()
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                composeRule.onAllNodesWithText(title).fetchSemanticsNodes().size == 1
            }
            composeRule.mainClock.advanceTimeBy(512L)
            composeRule.onAllNodes(openLyricsOption(localized)).assertCountEquals(0)
            scrollPausedOptionIntoView(title).assertIsDisplayed().performClick()
            composeRule.mainClock.advanceTimeBy(512L)
        }
        openAdjustment()
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            listOf(title, translation, phonetics, doneText).all { label ->
                val nodes = composeRule.onAllNodesWithText(label)
                nodes.fetchSemanticsNodes().indices.any { nodes[it].isDisplayed() }
            }
        }
        composeRule.onNodeWithText(translation).assertIsDisplayed()
        composeRule.onNodeWithText(phonetics).assertIsDisplayed()
        if (pageTag == "nowPlayingLandscapeCoverPage") {
            val settings = SettingsRepository(context)
            toggleLyricSetting(translation, false, settings.showLyricTranslationFlow)
            toggleLyricSetting(translation, true, settings.showLyricTranslationFlow)
            val previousPhonetic = runBlocking { settings.lyricTranslationUsePhoneticFlow.first() }
            toggleLyricSetting(phonetics, !previousPhonetic, settings.lyricTranslationUsePhoneticFlow)
        }
        val done = composeRule.onNodeWithText(doneText)
        done.assertIsDisplayed()
        capture(context, "lyrics-adjust-$pageTag")
        done.performClick()
        composeRule.mainClock.advanceTimeBy(512L)
        composeRule.onNodeWithText(translation).assertDoesNotExist()
        composeRule.onNodeWithText(title).performNativeBack()
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty()
        }
        assertEquals("调整歌词不能切换当前播放页", pageBounds, page.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        composeRule.onNodeWithTag(if (pageTag == "nowPlayingLandscapeCoverPage") "nowPlayingLandscapeLyricsPage"
            else "nowPlayingLandscapeCoverPage", useUnmergedTree = true).assertDoesNotExist()
        openAdjustment()
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithText(doneText).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.onNodeWithText(doneText).performNativeBack()
        composeRule.mainClock.advanceTimeBy(512L)
        composeRule.onNodeWithText(translation).assertDoesNotExist()
        composeRule.onNodeWithText(title).performNativeBack()
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty()
        }
        assertEquals("返回应只关闭歌词调整", pageBounds, page.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
    }

    /** 点一下开关所在的行，等设置写入并且开关也换成新状态；只等写入时，下一次点击用的还是旧状态 */
    private fun toggleLyricSetting(label: String, expected: Boolean, saved: Flow<Boolean>) {
        composeRule.onNodeWithText(label).performClick()
        val switch = composeRule.onNode(isToggleable() and hasAnyAncestor(hasText(label)))
        composeRule.waitUntil(5_000L) {
            composeRule.mainClock.advanceTimeBy(64L)
            runBlocking { saved.first() } == expected &&
                switch.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == ToggleableState(expected)
        }
    }

    private fun assertPlaybackInformationVisible(codecVisible: Boolean, pageTag: String? = null, specVisible: Boolean = true) {
        // 本地歌曲不一定有音质标签，使用播放器实际探测出的编码和规格
        var labels: List<Pair<String, Boolean>>? = null
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            val audioInfo = PlayerManager.currentPlaybackAudioInfoFlow.value
            val codec = audioInfo?.codecLabel?.takeIf { it.isNotBlank() }
            val spec = audioInfo?.specParts?.firstOrNull()
            if (codec != null && spec != null) {
                labels = listOf(codec to codecVisible, spec to specVisible)
                true
            } else false
        }
        val expectedLabels = checkNotNull(labels)
        expectedLabels.forEach { (label, visible) ->
            val matcher = if (visible && pageTag != null) {
                hasText(label) and hasAnyAncestor(hasTestTag(pageTag))
            } else hasText(label)
            val nodes = composeRule.onAllNodes(matcher, useUnmergedTree = true)
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                if (visible) nodes.fetchSemanticsNodes().indices.any { nodes[it].isDisplayed() }
                else nodes.fetchSemanticsNodes().isEmpty()
            }
            if (visible) {
                assertTrue("实际播放信息应显示在当前页面: $label, page=$pageTag",
                    nodes.fetchSemanticsNodes().indices.any { nodes[it].isDisplayed() })
            } else {
                nodes.assertCountEquals(0)
            }
        }
    }

    private fun waitForLandscapePage(visibleTag: String, removedTag: String) {
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithTag(visibleTag, useUnmergedTree = true).fetchSemanticsNodes().size == 1 &&
                composeRule.onAllNodesWithTag(removedTag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun dismissSystemImmersiveConfirmation(automation: UiAutomation) {
        val root = automation.rootInActiveWindow ?: return
        if (root.packageName != "android" ||
            root.findAccessibilityNodeInfosByViewId("android:id/immersive_cling_title").isEmpty()
        ) return
        root.findAccessibilityNodeInfosByViewId("android:id/ok").firstOrNull()
            ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun openMoreOptions(scenario: ActivityScenario<MainActivity>, localizedContext: Context) {
        composeRule.onNodeWithContentDescription(localizedContext.getString(CoreCommonR.string.nowplaying_more_options))
            .assertIsDisplayed().performNativeClick()
        // 弹层语义可能早于窗口显示，逐帧等待原生布局提交后再定位选项
        advanceNativeAnimation(scenario, 512L)
    }

    private fun verifyCompactEditingWithKeyboard(
        scenario: ActivityScenario<MainActivity>,
        context: Context,
        songName: String
    ) {
        val localizedContext = LanguageManager.localizedContext(context, LanguageManager.getCurrentLanguage(context))
        val editLabel = localizedContext.getString(CoreCommonR.string.music_edit_info)
        val titleLabel = localizedContext.getString(CoreCommonR.string.music_edit_title)
        val cancelLabel = localizedContext.getString(CoreCommonR.string.action_cancel)
        openMoreOptions(scenario, localizedContext)
        scrollPausedOptionIntoView(editLabel).assertIsDisplayed().performClick()
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithTag("song-edit-layout").fetchSemanticsNodes().size == 1
        }
        composeRule.mainClock.advanceTimeBy(500L)
        capture(context, "phone-edit-sheet")
        val titleField = composeRule.onNode(hasSetTextAction() and hasText(titleLabel))
        scrollPausedEditorIntoView(titleField, "song-edit-fields")
            .assertIsDisplayed().performNativeClick().performTextReplacement("$songName draft")
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            automation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }
        composeRule.mainClock.advanceTimeBy(500L)
        scrollPausedEditorIntoView(titleField, "song-edit-fields").assertIsDisplayed()
        val fields = composeRule.onNodeWithTag("song-edit-fields").fetchSemanticsNode().boundsInRoot
        val title = titleField.fetchSemanticsNode().boundsInRoot
        assertTrue("横屏键盘打开后标题输入框应完整可见",
            title.top >= fields.top - 1f && title.bottom <= fields.bottom + 1f)
        val sheet = composeRule.onNodeWithTag("song-edit-layout").fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithTag("song-edit-fields").performTouchInput { swipeDown() }
        composeRule.mainClock.advanceTimeBy(500L)
        assertEquals("表单下拉不能拖动实际 ModalBottomSheet", sheet,
            composeRule.onNodeWithTag("song-edit-layout").fetchSemanticsNode().boundsInRoot)
        val save = composeRule.onNodeWithText(localizedContext.getString(CoreCommonR.string.music_save_changes))
        if (!save.isDisplayed()) scrollPausedEditorIntoView(save, "song-edit-fields")
        save.assertIsDisplayed()
        capture(context, "phone-edit-keyboard")
        titleField.performNativeBack()
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            automation.windows.none { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }
        scrollPausedEditorIntoView(titleField, "song-edit-fields")
        assertEquals("关闭键盘不能丢失草稿", "$songName draft",
            titleField.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        verifyCompactLyricsEditingWithKeyboard(context, localizedContext)
        val cancel = composeRule.onNodeWithText(cancelLabel)
        if (!cancel.isDisplayed()) scrollPausedEditorIntoView(cancel, "song-edit-fields")
        cancel.assertIsDisplayed().performClick()
        // 取消编辑会回到更多选项，先关闭这个窗口，避免直接点到背后的播放器
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithTag("song-edit-layout").fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithText(editLabel).fetchSemanticsNodes().size == 1
        }
        composeRule.onNodeWithText(editLabel).performNativeBack()
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithText(editLabel).fetchSemanticsNodes().isEmpty()
        }
        waitForLandscapeCoverReady(songName)
    }

    private fun verifyCompactLyricsEditingWithKeyboard(context: Context, localizedContext: Context) {
        scrollPausedEditorIntoView(
            composeRule.onNodeWithText(localizedContext.getString(CoreCommonR.string.music_edit_lyrics)),
            "song-edit-fields"
        ).performClick()
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithTag("lyrics-editor-input").fetchSemanticsNodes().size == 1
        }
        composeRule.mainClock.advanceTimeBy(500L)
        val input = composeRule.onNodeWithTag("lyrics-editor-input")
        scrollPausedEditorIntoView(input, "lyrics-editor-content")
            .assertIsDisplayed().performNativeClick().assertIsFocused()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            automation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }
        val originalDraft = (1..24).joinToString("\n") { "[00:0${it % 10}.00] editable lyric $it" }
        input.performTextReplacement(originalDraft)
        scrollPausedEditorIntoView(input, "lyrics-editor-content").assertIsDisplayed()
        val viewport = composeRule.onNodeWithTag("lyrics-editor-layout").fetchSemanticsNode().boundsInRoot
        val visibleInput = input.fetchSemanticsNode().boundsInRoot.intersect(viewport)
        assertTrue("横屏键盘打开后歌词输入区必须仍可操作", visibleInput.height >= 48f * context.resources.displayMetrics.density)
        input.performTouchInput { swipeDown() }
        assertEquals(originalDraft, input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        capture(context, "phone-lyrics-editor-keyboard")
        input.performNativeBack()
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            automation.windows.none { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }
        listOf(1, 2).forEach { tab ->
            selectPausedLyricsEditorTab(tab)
            scrollPausedEditorIntoView(input, "lyrics-editor-content").performTextReplacement("draft tab $tab")
            composeRule.mainClock.advanceTimeBy(64L)
        }
        selectPausedLyricsEditorTab(0)
        assertEquals("切换歌词类型不能丢失原文草稿", originalDraft,
            input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        scrollPausedEditorIntoView(composeRule.onNodeWithTag("lyrics-editor-save"),
            "lyrics-editor-content").assertIsDisplayed()
        capture(context, "phone-lyrics-editor-actions")
        scrollPausedEditorIntoView(composeRule.onNodeWithTag("lyrics-editor-cancel"),
            "lyrics-editor-content").performClick()
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithTag("lyrics-editor-layout").fetchSemanticsNodes().isEmpty()
        }
    }

    private fun selectPausedLyricsEditorTab(tab: Int) {
        val target = composeRule.onNodeWithTag("lyrics-editor-tab-$tab")
        scrollPausedEditorIntoView(target, "lyrics-editor-content").performClick()
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            target.fetchSemanticsNode().config[SemanticsProperties.Selected]
        }
    }

    /** 更多菜单里打开歌词页的一项；播放页背后的设置搜索结果也写着“歌词”，只在菜单自己的滚动区里找 */
    private fun openLyricsOption(localized: Context): SemanticsMatcher {
        val menu = hasScrollAction() and
            hasAnyDescendant(hasText(localized.getString(CoreCommonR.string.lyrics_adjust_behavior)))
        return hasText(localized.getString(CoreCommonR.string.lyrics_title)) and hasAnyAncestor(menu)
    }

    private fun scrollPausedOptionIntoView(label: String) = scrollPausedOptionIntoView(hasText(label), label)

    private fun scrollPausedOptionIntoView(option: SemanticsMatcher, description: String): SemanticsNodeInteraction {
        // 测试时钟暂停后，performScrollTo 可能在同一帧反复滚动，短屏要等每次滚动完成再测量
        val target = composeRule.onNode(option)
        val scroller = target.onAncestors().filter(hasScrollAction()).onFirst()
        return scrollPausedIntoView(target, scroller, description)
    }

    private fun scrollPausedEditorIntoView(
        target: SemanticsNodeInteraction,
        scrollTag: String
    ): SemanticsNodeInteraction = scrollPausedIntoView(target, composeRule.onNodeWithTag(scrollTag), scrollTag)

    private fun scrollPausedIntoView(
        target: SemanticsNodeInteraction,
        scroller: SemanticsNodeInteraction,
        description: String
    ): SemanticsNodeInteraction {
        repeat(20) {
            val targetNode = target.fetchSemanticsNode()
            val targetBounds = Rect(targetNode.positionInRoot, targetNode.size.toSize())
            val scrollNode = scroller.fetchSemanticsNode()
            val viewport = scrollNode.boundsInRoot
            val delta = when {
                targetBounds.top <= viewport.top && targetBounds.bottom >= viewport.bottom -> 0f
                targetBounds.top < viewport.top -> targetBounds.top - viewport.top
                targetBounds.bottom > viewport.bottom -> targetBounds.bottom - viewport.bottom
                else -> 0f
            }
            if (kotlin.math.abs(delta) <= 1f) return target.assertIsDisplayed()
            check(scrollNode.config.contains(SemanticsActions.ScrollBy)) {
                "目标未完整可见且容器无法滚动: $description, target=$targetBounds, viewport=$viewport"
            }
            scroller.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, delta) }
            composeRule.mainClock.advanceTimeBy(500L)
            composeRule.waitForIdle()
        }
        error("目标在限定滚动次数内仍不可达: $description")
    }

    private fun verifyPhonePortraitReturnAndReopening(
        scenario: ActivityScenario<MainActivity>,
        context: Context,
        songName: String
    ) {
        assertRequestedOrientation(scenario, ActivityInfo.SCREEN_ORIENTATION_FULL_USER)
        waitForSingleBackButton()
        composeRule.onNodeWithTag("nowPlayingBackButton").performClick()
        waitForPhonePortrait(scenario, songName)
        composeRule.onNodeWithContentDescription(songName).assertIsDisplayed().assertHasClickAction()
        assertPlaybackInformationVisible(true)
        assertPlayerWindowAppearance(scenario)
        capture(context, "portrait-player")

        scenario.recreate()
        waitForPhonePortrait(scenario, songName)
        composeRule.onNodeWithContentDescription(songName).assertIsDisplayed().assertHasClickAction()
        assertRequestedOrientation(scenario, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
        assertPlaybackInformationVisible(true)
        assertPlayerWindowAppearance(scenario)

        waitForSingleBackButton()
        composeRule.onNodeWithTag("nowPlayingBackButton").performClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithText(songName).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("nowPlayingWideLayout", useUnmergedTree = true)
                    .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithText("lyrics").assertIsDisplayed()
        assertRequestedOrientation(scenario, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
        assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation
            .setRotation(UiAutomation.ROTATION_FREEZE_90))
        composeRule.onNodeWithText(songName, useUnmergedTree = true).performNativeClick()
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithTag("nowPlayingWideLayout", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertRequestedOrientation(scenario, ActivityInfo.SCREEN_ORIENTATION_FULL_USER)
        waitForLandscapeCoverReady(songName)
        assertPlaybackInformationVisible(codecVisible = false, pageTag = "nowPlayingLandscapeCoverPage")
        val settings = SettingsRepository(context)
        runBlocking { settings.setNowPlayingProgressShowAudioSpec(false) }
        assertPlaybackInformationVisible(codecVisible = false, pageTag = "nowPlayingLandscapeCoverPage", specVisible = false)
        composeRule.onNodeWithTag("nowPlayingProgressInfoRow", useUnmergedTree = true).assertDoesNotExist()
        runBlocking { settings.setNowPlayingProgressShowAudioSpec(true) }
        assertPlaybackInformationVisible(codecVisible = false, pageTag = "nowPlayingLandscapeCoverPage")
        capture(context, "player-reopened")
    }

    private fun verifyTabletPortraitAndLandscape(
        scenario: ActivityScenario<MainActivity>,
        context: Context,
        songName: String,
        playLabel: String
    ) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        assertTrue(automation.setRotation(UiAutomation.ROTATION_FREEZE_90))
        try {
            waitForNativeOrientation(scenario, Configuration.ORIENTATION_PORTRAIT)
            waitForTabletPortrait(songName)
            val layout = composeRule.onNodeWithTag("nowPlayingTabletPortraitLayout", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            val cover = composeRule.onNodeWithContentDescription(songName)
                .assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
            val density = context.resources.displayMetrics.density
            assertTrue("平板竖屏封面应限制尺寸", cover.width <= 380f * density + 1f)
            assertTrue("平板竖屏封面应保持方形", kotlin.math.abs(cover.width - cover.height) <= 1f)
            assertTrue("封面应位于平板竖屏布局内", layout.contains(cover.topLeft) &&
                layout.contains(cover.bottomRight - Offset(1f, 1f)))
            composeRule.onNodeWithContentDescription(playLabel, useUnmergedTree = true).assertIsDisplayed()
            composeRule.onAllNodesWithTag("appNavigationRail").assertCountEquals(0)
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                val lines = composeRule.onAllNodesWithText(LYRIC_LINE, useUnmergedTree = true)
                lines.fetchSemanticsNodes().indices.any { lines[it].isDisplayed() }
            }
            assertPlaybackInformationVisible(true)
            capture(context, "tablet-portrait-player")
            val localized = LanguageManager.localizedContext(context, LanguageManager.getCurrentLanguage(context))
            composeRule.onNodeWithTag("nowPlayingTabletPortraitLayout", useUnmergedTree = true)
                .performTouchInput { swipeLeft() }
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                composeRule.onAllNodesWithTag("lyricsScreen", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
                    composeRule.onAllNodesWithTag("nowPlayingTabletPortraitLayout", useUnmergedTree = true)
                        .fetchSemanticsNodes().isEmpty()
            }
            composeRule.onNodeWithTag("lyricsScreen", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithText(localized.getString(CoreCommonR.string.lyrics_adjust_behavior)).assertDoesNotExist()
            Espresso.pressBack()
            waitForTabletPortrait(songName)
            scenario.recreate()
            waitForNativeOrientation(scenario, Configuration.ORIENTATION_PORTRAIT)
            waitForTabletPortrait(songName)
            assertRequestedOrientation(scenario, ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
            composeRule.onNodeWithContentDescription(playLabel, useUnmergedTree = true).assertIsDisplayed()
            assertPlaybackInformationVisible(true)
            assertPlayerWindowAppearance(scenario)
            capture(context, "tablet-portrait-player-recreated")
            composeRule.onNodeWithTag("nowPlayingTabletPortraitLayout", useUnmergedTree = true)
                .performTouchInput { swipeLeft() }
            composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                composeRule.onAllNodesWithTag("lyricsScreen", useUnmergedTree = true).fetchSemanticsNodes().size == 1 &&
                    composeRule.onAllNodesWithTag("nowPlayingTabletPortraitLayout", useUnmergedTree = true)
                        .fetchSemanticsNodes().isEmpty()
            }
            composeRule.onNodeWithTag("lyricsScreen", useUnmergedTree = true).assertIsDisplayed()
            capture(context, "tablet-portrait-lyrics-before-rotation")
        } finally {
            assertTrue(automation.setRotation(UiAutomation.ROTATION_FREEZE_0))
        }
        waitForNativeOrientation(scenario, Configuration.ORIENTATION_LANDSCAPE)
        waitForLandscapeCoverReady(songName)
        composeRule.onNodeWithTag("nowPlayingLandscapeCoverPage", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("nowPlayingLandscapeLyricsPage", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("lyricsScreen", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("nowPlayingWideLayout", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithTag("nowPlayingTabletPortraitLayout", useUnmergedTree = true)
            .assertCountEquals(0)
        assertPlaybackInformationVisible(true, "nowPlayingLandscapeCoverPage")
        val localized = LanguageManager.localizedContext(context, LanguageManager.getCurrentLanguage(context))
        val sourceBadge = composeRule.onNode(
            hasText(localized.getString(CoreCommonR.string.local_files)) and
                hasAnyAncestor(hasTestTag("nowPlayingLandscapeCoverPage")),
            useUnmergedTree = true
        ).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val cover = composeRule.onNodeWithContentDescription(songName, useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("保留歌词状态转横屏后，来源徽标必须恢复并位于封面内",
            cover.contains(sourceBadge.topLeft) && cover.contains(sourceBadge.bottomRight - Offset(1f, 1f)))
        capture(context, "tablet-landscape-restored")
    }

    private fun verifyTabletClassicCoverHandoff(
        scenario: ActivityScenario<MainActivity>, context: Context, songName: String
    ) {
        assertNativeFixtureCover(scenario,
            composeRule.onNodeWithContentDescription(songName, useUnmergedTree = true), false, "warm-page")
        composeRule.onNodeWithTag("nowPlayingBackButton").performNativeClick()
        advanceNativeAnimation(scenario, 320L)
        assertNativeFixtureCover(scenario,
            composeRule.onNodeWithTag("appMiniPlayer", useUnmergedTree = true), true, "mini-return-320ms")
        capture(context, "classic-mini-return-320ms")
        // 通过真实迷你播放器立即重开，不直接修改页面可见状态
        composeRule.onNode(hasText(songName) and hasAnyAncestor(hasTestTag("appMiniPlayer")),
            useUnmergedTree = true).performNativeClick()
        advanceNativeAnimation(scenario, 128L)
        assertNativeFixtureCover(scenario,
            composeRule.onNodeWithContentDescription(songName, useUnmergedTree = true), false, "open-128ms")
        capture(context, "classic-open-128ms")
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
        assertNativeFixtureCover(scenario,
            composeRule.onNodeWithContentDescription(songName, useUnmergedTree = true), false, "reopened-page")
    }

    private fun advanceNativeAnimation(scenario: ActivityScenario<MainActivity>, durationMillis: Long) {
        val started = composeRule.mainClock.currentTime
        // 每帧都完成原生布局与提交，避免覆盖层只在整个预算末尾卸载
        while (composeRule.mainClock.currentTime - started < durationMillis) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            awaitCommittedFrame(scenario)
            val mini = composeRule.onAllNodesWithTag("appMiniPlayer", useUnmergedTree = true)
                .fetchSemanticsNodes().joinToString { "${it.positionOnScreen}/${it.size}" }
            Log.i("LandscapeFlowTest", "animation elapsed=${composeRule.mainClock.currentTime - started} " +
                "budget=$durationMillis mini=[$mini]")
        }
        assertEquals("逐帧采样不能延长动画预算", durationMillis, composeRule.mainClock.currentTime - started)
    }

    private fun assertNativeFixtureCover(
        scenario: ActivityScenario<MainActivity>, interaction: SemanticsNodeInteraction,
        miniPlayer: Boolean, stage: String
    ) {
        awaitCommittedFrame(scenario)
        val node = interaction.assertIsDisplayed().fetchSemanticsNode()
        val bounds = Rect(node.positionOnScreen, node.size.toSize())
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            val left = bounds.left.toInt().coerceAtLeast(0)
            val top = bounds.top.toInt().coerceAtLeast(0)
            val right = bounds.right.toInt().coerceAtMost(bitmap.width)
            val bottom = bounds.bottom.toInt().coerceAtMost(bitmap.height)
            var bestDifference = Int.MIN_VALUE
            var sampleX = left
            var sampleY = top
            var sampleSpan = 0
            fun matches(x: Int, y: Int, span: Int, minimumDifference: Int): Boolean {
                val difference = fixtureCoverDifference(bitmap, x, y, span)
                if (difference > bestDifference) {
                    bestDifference = difference
                    sampleX = x
                    sampleY = y
                    sampleSpan = span
                }
                return difference >= minimumDifference
            }
            val visible = if (miniPlayer) {
                // 入场透明度仍在变化，用四个色块间的相对色差识别真实封面
                val span = (bounds.height / 4f).toInt().coerceAtLeast(1)
                (top until bottom - span step 3).any { y ->
                    (left until right - span step 3).any { x ->
                        matches(x, y, span, minimumDifference = 6)
                    }
                }
            } else {
                val x = (bounds.left + bounds.width / 4f).toInt()
                val span = (bounds.width / 2f).toInt()
                val quarterY = (bounds.top + bounds.height / 4f).toInt()
                // 滑入时下方采样点可能还在屏外，保留原间距，让两行采样点仍跨过封面中线
                val y = if (quarterY + span < bottom) quarterY else top + (bottom - top - span) / 2
                x >= left && y >= top && x + span < right && y + span < bottom &&
                    y < bounds.center.y && y + span >= bounds.center.y &&
                    matches(x, y, span, minimumDifference = 48)
            }
            val samples = listOf(sampleX to sampleY, sampleX + sampleSpan to sampleY,
                sampleX to sampleY + sampleSpan, sampleX + sampleSpan to sampleY + sampleSpan)
                .joinToString { (x, y) ->
                    val color = if (x in 0 until bitmap.width && y in 0 until bitmap.height) {
                        Integer.toHexString(bitmap.getPixel(x, y))
                    } else "outside"
                    "($x,$y)=$color"
                }
            val metadata = composeRule.onAllNodesWithTag("miniPlayerMetadata", useUnmergedTree = true)
                .fetchSemanticsNodes().joinToString { "${it.positionOnScreen}/${it.size} root=${it.boundsInRoot}" }
            Log.i("LandscapeFlowTest", "cover-probe stage=$stage visible=$visible bounds=$bounds " +
                "span=$sampleSpan bestDifference=$bestDifference samples=[$samples] metadata=[$metadata] " +
                "clock=${composeRule.mainClock.currentTime}")
            capture(InstrumentationRegistry.getInstrumentation().targetContext, "classic-probe-$stage", bitmap)
            assertTrue("真实封面不能被独立飞行层隐藏或移走: stage=$stage bounds=$bounds " +
                "bitmap=${bitmap.width}x${bitmap.height} clock=${composeRule.mainClock.currentTime}", visible)
        } finally {
            bitmap.recycle()
        }
    }

    private fun fixtureCoverDifference(bitmap: Bitmap, x: Int, y: Int, span: Int): Int {
        val red = bitmap.getPixel(x, y)
        val green = bitmap.getPixel(x + span, y)
        val blue = bitmap.getPixel(x, y + span)
        val yellow = bitmap.getPixel(x + span, y + span)
        return minOf(minOf(Color.red(red) - Color.red(green), Color.red(yellow) - Color.red(blue),
            Color.green(green) - Color.green(red)), minOf(Color.green(yellow) - Color.green(blue),
            Color.blue(blue) - Color.blue(red), Color.blue(blue) - Color.blue(yellow)))
    }

    private fun awaitCommittedFrame(scenario: ActivityScenario<MainActivity>) {
        val observed = AtomicBoolean(false)
        var observer: ViewTreeObserver? = null
        val callback = Runnable { observed.set(true) }
        try {
            scenario.onActivity { activity ->
                val decor = activity.window.decorView
                check(decor.isHardwareAccelerated && decor.isAttachedToWindow)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    observer = decor.viewTreeObserver.also { it.registerFrameCommitCallback(callback) }
                    decor.invalidate()
                } else error("封面像素回归需要 API 29 硬件帧提交")
            }
            // 不推进虚拟时钟，保留精确的中途采样时刻
            composeRule.waitUntil(STARTUP_TIMEOUT_MS) { observed.get() }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    observer?.takeIf { it.isAlive }?.unregisterFrameCommitCallback(callback)
                }
            }
        }
    }

    private fun assertPlayerWindowAppearance(scenario: ActivityScenario<MainActivity>) {
        waitForNativeOrientation(scenario, Configuration.ORIENTATION_PORTRAIT)
        val reservedSamples = mutableListOf<Pair<Int, Int>>()
        var systemControlsBottom = 0f
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            val content = activity.findViewById<View>(android.R.id.content)
            val decorOrigin = IntArray(2).also(decor::getLocationOnScreen)
            val contentOrigin = IntArray(2).also(content::getLocationOnScreen)
            val insets = WindowInsetsCompat.toWindowInsetsCompat(checkNotNull(decor.rootWindowInsets), decor)
            val systemTop = minOf(
                insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()).top,
                insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars()).top
            )
            val navigationBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val topGap = contentOrigin[1] - decorOrigin[1]
            val bottomGap = decor.height - content.height - topGap
            systemControlsBottom = (decorOrigin[1] + systemTop).toFloat()
            assertEquals("播放背景应延伸到窗口左边缘", decorOrigin[0], contentOrigin[0])
            assertEquals("播放背景应覆盖原生窗口宽度", decor.width, content.width)
            // 旧版 Android 15 仍可能强制保留系统栏和屏幕开孔区域
            assertTrue("顶部留白只能来自系统安全区域: $topGap, system=$systemTop, insets=$insets",
                topGap == 0 || topGap == systemTop)
            assertTrue("底部留白只能来自系统导航栏: $bottomGap, navigation=$navigationBottom",
                bottomGap == 0 || bottomGap == navigationBottom)
            val sampleX = decorOrigin[0] + decor.width * 3 / 4
            if (topGap > 0) reservedSamples += sampleX to (decorOrigin[1] + topGap / 2)
            if (bottomGap > 0) reservedSamples += sampleX to (decorOrigin[1] + decor.height - bottomGap / 2)
            val controller = WindowInsetsControllerCompat(activity.window, decor)
            assertTrue("播放页应使用浅色系统栏图标", !controller.isAppearanceLightStatusBars &&
                !controller.isAppearanceLightNavigationBars)
            assertEquals("系统保留区域应跟随深色播放页", Color.rgb(0x12, 0x12, 0x12),
                (decor.background as? ColorDrawable)?.color)
        }
        val back = composeRule.onNodeWithTag("nowPlayingBackButton").fetchSemanticsNode()
        assertTrue("返回按钮应避开系统窗口控件", back.positionOnScreen.y + 1f >= systemControlsBottom)
        if (reservedSamples.isNotEmpty()) {
            val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            try {
                for ((x, y) in reservedSamples) {
                    val contrast = 1.05f / (Color.luminance(bitmap.getPixel(x, y)) + 0.05f)
                    assertTrue("浅色系统图标应与播放背景保持足够对比: $contrast", contrast >= 4.5f)
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun waitForNativeOrientation(scenario: ActivityScenario<MainActivity>, orientation: Int) {
        var frameView: View? = null
        var frameObserved = AtomicBoolean(false)
        var frameObserver: ViewTreeObserver? = null
        var frameCallback: Runnable? = null
        fun unregisterFrameCallback() {
            val observer = frameObserver
            val callback = frameCallback
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && observer?.isAlive == true && callback != null) {
                observer.unregisterFrameCommitCallback(callback)
            }
            frameObserver = null
            frameCallback = null
        }
        // 原生截图需要新窗口真正提交硬件帧，单次动画回调不能证明 GPU 已完成提交
        try {
            composeRule.waitUntil(STARTUP_TIMEOUT_MS) {
                composeRule.mainClock.advanceTimeBy(64L)
                var ready = false
                if (scenario.state == Lifecycle.State.RESUMED) {
                    scenario.onActivity { activity ->
                        val decor = activity.window.decorView
                        val landscape = orientation == Configuration.ORIENTATION_LANDSCAPE
                        if (activity.resources.configuration.orientation == orientation &&
                            decor.isAttachedToWindow && decor.hasWindowFocus() &&
                            decor.width > 0 && decor.height > 0 &&
                            (decor.width > decor.height) == landscape
                        ) {
                            if (frameView !== decor) {
                                unregisterFrameCallback()
                                check(decor.isHardwareAccelerated) { "方向就绪验证需要硬件渲染窗口" }
                                frameView = decor
                                frameObserved = AtomicBoolean(false)
                                val observed = frameObserved
                                val observer = decor.viewTreeObserver
                                val callback = Runnable { observed.set(true) }
                                frameObserver = observer
                                frameCallback = callback
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    observer.registerFrameCommitCallback(callback)
                                } else {
                                    error("硬件帧提交验证需要 API 29 及以上")
                                }
                                decor.invalidate()
                            }
                            ready = frameObserved.get()
                        } else {
                            unregisterFrameCallback()
                            frameView = null
                            frameObserved = AtomicBoolean(false)
                        }
                    }
                }
                ready
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { unregisterFrameCallback() }
        }
    }

    private fun hasSingleVisiblePortraitCover(songName: String): Boolean {
        // 转场图层会清除自身语义，未合并树仍包含那份只用于绘制的封面
        val covers = composeRule.onAllNodesWithContentDescription(songName)
        return covers.fetchSemanticsNodes().size == 1 && covers[0].isDisplayed()
    }

    private fun waitForTabletPortrait(songName: String) {
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            val layouts = composeRule.onAllNodesWithTag("nowPlayingTabletPortraitLayout", useUnmergedTree = true)
            layouts.fetchSemanticsNodes().size == 1 && layouts[0].isDisplayed() &&
                hasSingleVisiblePortraitCover(songName)
        }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
    }

    private fun waitForLandscapeCoverReady(songName: String) {
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            val titles = composeRule.onAllNodes(
                hasText(songName) and hasAnyAncestor(hasTestTag("nowPlayingLandscapeCoverPage")),
                useUnmergedTree = true
            )
            titles.fetchSemanticsNodes().indices.any { titles[it].isDisplayed() }
        }
        val footers = composeRule.onAllNodesWithTag("nowPlayingBottomControls", useUnmergedTree = true)
            .fetchSemanticsNodes()
        if (footers.isNotEmpty()) {
            val wide = composeRule.onNodeWithTag("nowPlayingWideLayout", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            assertTrue("横屏底部控制区应完整落在播放布局中", footers.single().boundsInRoot.bottom <= wide.bottom)
        }
    }

    private fun waitForSingleBackButton() {
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            composeRule.mainClock.advanceTimeBy(64L)
            composeRule.onAllNodesWithTag("nowPlayingBackButton")
                .fetchSemanticsNodes().size == 1
        }
        composeRule.onNodeWithTag("nowPlayingBackButton").assertIsDisplayed()
    }

    private fun waitForPhonePortrait(scenario: ActivityScenario<MainActivity>, songName: String? = null) {
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitUntil(PLAYER_TIMEOUT_MS) {
            if (!composeRule.mainClock.autoAdvance) composeRule.mainClock.advanceTimeBy(64L)
            var portrait = false
            scenario.onActivity { activity ->
                portrait = activity.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT &&
                    activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            }
            val contentReady = songName == null || hasSingleVisiblePortraitCover(songName)
            portrait && composeRule.onAllNodesWithTag("nowPlayingWideLayout", useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty() && contentReady
        }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
    }

    private fun assertRequestedOrientation(scenario: ActivityScenario<MainActivity>, expected: Int) {
        scenario.onActivity { activity -> assertTrue(activity.requestedOrientation == expected) }
    }

    private fun nativeSelectionMenuShown(labels: Set<String>): Boolean {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) automation.clearCache()
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        automation.windows.mapNotNull { it.root }.forEach(pending::add)
        var visited = 0
        while (pending.isNotEmpty() && visited++ < 2_000) {
            val node = pending.removeFirst()
            val resourceId = node.viewIdResourceName.orEmpty()
            if (node.isVisibleToUser && (resourceId.contains("floating_toolbar") ||
                    (resourceId.startsWith("android:") && node.text?.toString() in labels))) return true
            repeat(node.childCount) { index -> node.getChild(index)?.let(pending::add) }
        }
        return false
    }

    private fun createLocalSong(context: Context, directory: File, classicCoverProbe: Boolean): SongItem {
        val audio = File(directory, "landscape.wav")
        val pcm = ByteArray(8_000 * 60 * 2)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcm.size)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(8_000)
            putInt(16_000)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size)
        }.array()
        audio.outputStream().use {
            it.write(header)
            it.write(pcm)
        }
        val lyric = (0..11).joinToString("\n") { index ->
            "[00:${(index * 4).toString().padStart(2, '0')}.00]" +
                if (index == 3) LYRIC_LINE else "Local landscape lyric ${index + 1}"
        }
        File(directory, "${audio.nameWithoutExtension}.lrc").writeText(lyric, Charsets.UTF_8)
        val translation = lyric.replace("Local landscape lyric", "本地译文").replace(LYRIC_LINE, "为音乐留多一点空间")
        val phonetic = lyric.replace("Local landscape lyric", "Synthetic phonetic").replace(LYRIC_LINE, "Synthetic phonetic line")
        File(directory, "${audio.nameWithoutExtension}_trans.lrc").writeText(translation, Charsets.UTF_8)
        File(directory, "${audio.nameWithoutExtension}_roma.lrc").writeText(phonetic, Charsets.UTF_8)
        val cover = File(directory, "${audio.nameWithoutExtension}.png")
        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            if (classicCoverProbe) {
                val paint = Paint()
                listOf(Color.rgb(224, 32, 32), Color.rgb(32, 224, 32),
                    Color.rgb(32, 32, 224), Color.rgb(224, 224, 32)).forEachIndexed { index, color ->
                    paint.color = color
                    val left = (index % 2) * bitmap.width / 2f
                    val top = (index / 2) * bitmap.height / 2f
                    canvas.drawRect(left, top, left + bitmap.width / 2f, top + bitmap.height / 2f, paint)
                }
            } else {
                canvas.drawColor(Color.rgb(24, 40, 66))
                checkNotNull(context.getDrawable(R.drawable.ic_launcher_foreground_material)).apply {
                    setBounds(0, 0, bitmap.width, bitmap.height)
                    draw(canvas)
                }
            }
            cover.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        // 真实本地探测会重写标题和歌词，先从侧车生成与播放补全一致的元数据
        return LocalMediaSupport.toSongItem(LocalMediaSupport.inspect(context, Uri.fromFile(audio))).also {
            check(it.localFilePath == audio.absolutePath && it.mediaUri == audio.absolutePath)
            check(it.matchedLyric == lyric) { "真实本地探测未读取合成 LRC 侧车" }
            check(it.matchedTranslatedLyric == translation && it.matchedRomanizedLyric == phonetic) {
                "真实本地探测未读取合成翻译及音译侧车"
            }
            check(!it.coverUrl.isNullOrBlank()) { "真实本地探测未读取合成封面" }
        }
    }

    private fun capture(context: Context, stage: String, frame: Bitmap? = null) {
        val prefix = InstrumentationRegistry.getArguments().getString("capturePrefix")
            ?.replace(Regex("[^a-zA-Z0-9_-]"), "-")?.take(80)?.takeIf { it.isNotBlank() } ?: return
        val bitmap = frame ?: checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            val file = File(checkNotNull(context.getExternalFilesDir(null)), "$prefix-$stage.png")
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            Log.i("LandscapeFlowTest", "screenshot=${file.absolutePath}")
        } finally {
            if (frame == null) bitmap.recycle()
        }
    }

    private data class SavedSettings(
        val disclaimer: Boolean,
        val onboarding: Boolean,
        val startDestination: String,
        val densityScale: Float,
        val uiStyle: UiStyle,
        val advancedLyrics: Boolean,
        val showLyricTranslation: Boolean,
        val lyricTranslationUsePhonetic: Boolean,
        val dynamicColor: Boolean,
        val dynamicBackground: Boolean,
        val coverBlur: Boolean,
        val immersiveMode: Boolean,
        val coverLyrics: Boolean,
        val progressQualitySwitch: Boolean,
        val progressAudioCodec: Boolean,
        val progressAudioSpec: Boolean
    ) {
        suspend fun restore(settings: SettingsRepository, autoSettings: AutoSettingsRepository) {
            settings.setDisclaimerAccepted(disclaimer)
            settings.setStartupOnboardingCompleted(onboarding)
            settings.setDefaultStartDestination(startDestination)
            settings.setUiDensityScale(densityScale)
            settings.setUiStyle(uiStyle)
            settings.setAdvancedLyricsEnabled(advancedLyrics)
            settings.setShowLyricTranslation(showLyricTranslation)
            settings.setLyricTranslationUsePhonetic(lyricTranslationUsePhonetic)
            settings.setDynamicColor(dynamicColor)
            settings.setNowPlayingDynamicBackgroundEnabled(dynamicBackground)
            settings.setNowPlayingCoverBlurBackgroundEnabled(coverBlur)
            settings.setNowPlayingImmersiveMode(immersiveMode)
            autoSettings.setNowPlayingCoverLyricsEnabled(coverLyrics)
            autoSettings.setNowPlayingProgressShowQualitySwitch(progressQualitySwitch)
            autoSettings.setNowPlayingProgressShowAudioCodec(progressAudioCodec)
            autoSettings.setNowPlayingProgressShowAudioSpec(progressAudioSpec)
        }

        companion object {
            suspend fun read(settings: SettingsRepository) = SavedSettings(
                settings.disclaimerAcceptedFlow.filterNotNull().first(),
                settings.startupOnboardingCompletedFlow.filterNotNull().first(),
                settings.defaultStartDestinationFlow.first(), settings.uiDensityScaleFlow.first(),
                settings.uiStyleFlow.first(),
                settings.advancedLyricsEnabledFlow.first(), settings.showLyricTranslationFlow.first(),
                settings.lyricTranslationUsePhoneticFlow.first(), settings.dynamicColorFlow.first(),
                settings.nowPlayingDynamicBackgroundEnabledFlow.first(),
                settings.nowPlayingCoverBlurBackgroundEnabledFlow.first(),
                settings.nowPlayingImmersiveModeFlow.first(),
                settings.nowPlayingCoverLyricsEnabledFlow.first(),
                settings.nowPlayingProgressShowQualitySwitchFlow.first(),
                settings.nowPlayingProgressShowAudioCodecFlow.first(),
                settings.nowPlayingProgressShowAudioSpecFlow.first()
            )
        }
    }

    private companion object {
        const val STARTUP_TIMEOUT_MS = 30_000L
        const val PLAYER_TIMEOUT_MS = 15_000L
        const val LYRIC_LINE = "A little more room for the music"
    }
}
