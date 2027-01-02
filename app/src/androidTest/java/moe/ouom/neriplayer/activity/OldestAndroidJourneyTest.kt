package moe.ouom.neriplayer.activity

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.core.startup.debug.DebugBuildWarningRepository
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.appearance.PreviewThemePromptRepository
import moe.ouom.neriplayer.mod.authoring.AssistantTask
import moe.ouom.neriplayer.mod.createModAuthoring
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.testutil.UiFailureDiagnostics
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.testutil.grantRuntimePermissions
import moe.ouom.neriplayer.testutil.playbackRuntimePermissions
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 最低支持系统上的一趟日常使用：启动、逐个打开主标签页、放一首本地歌、打开播放页再返回。
 * 普通分片都跑在新系统上，找不到方法、加载不了资源这类问题只在旧系统出现；这里由独立的兼容性作业运行。
 */
@RunWith(AndroidJUnit4::class)
class OldestAndroidJourneyTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tone = File(context.cacheDir, "oldest-android-tone.wav")

    @Test
    fun mainPagesOpenAndALocalSongPlays() {
        assumeTrue("只在兼容性作业的旧系统模拟器上运行", Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
        assumeComposeHostAvailable()
        grantRuntimePermissions(*playbackRuntimePermissions())
        skipFirstStartScreens()
        writeTone(tone, seconds = TONE_SECONDS)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                UiFailureDiagnostics.onFailure("oldest-android-journey") {
                    val labels = mainTabLabels(scenario)
                    waitForSelected(labels.getValue(Destinations.Home))
                    listOf(Destinations.Explore, Destinations.Library, Destinations.Settings, Destinations.Home)
                        .forEach { openTab(labels.getValue(it)) }
                    playUntilItAdvances(localSong())
                    openAndLeavePlayer()
                }
            }
        } finally {
            stopPlayback()
            tone.delete()
        }
    }

    /** 执行轨迹、编辑器和接口说明都要先打开说明书。电脑上的正则和旧系统自带的不一样，只有在这里才看得出来 */
    @Test
    fun theModManualOpensAndUnderstandsChinese() {
        val authoring = createModAuthoring(context) { "zh" }
        val found = authoring.manual().related("在歌曲菜单里加一项", limit = 8).map { it.name }
        assertTrue(found.toString(), "neri.menu" in found)
        assertTrue(authoring.prompt().build(AssistantTask("复制歌名和歌手"), authoring.example()).isNotBlank())
    }

    private fun skipFirstStartScreens() = runBlocking {
        DebugBuildWarningRepository(context).acknowledge()
        PreviewThemePromptRepository(context).answer(enable = false)
        val settings = SettingsRepository(context)
        settings.setDisclaimerAccepted(true)
        settings.setStartupOnboardingCompleted(true)
        settings.setHomeCardTrending(true)
        settings.setDefaultStartDestination(Destinations.Home.route)
    }

    private fun mainTabLabels(scenario: ActivityScenario<MainActivity>): Map<Destinations, String> {
        var labels = emptyMap<Destinations, String>()
        scenario.onActivity { activity ->
            labels = listOf(Destinations.Home, Destinations.Explore, Destinations.Library, Destinations.Settings)
                .associateWith { activity.getString(it.labelResId) }
        }
        return labels
    }

    private fun openTab(label: String) {
        composeRule.onNode(tab(label)).performClick()
        waitForSelected(label)
    }

    private fun waitForSelected(label: String) {
        composeRule.waitUntil(START_TIMEOUT_MS) {
            composeRule.onAllNodes(tab(label)).fetchSemanticsNodes()
                .any { it.config.getOrNull(SemanticsProperties.Selected) == true }
        }
        composeRule.waitForIdle()
    }

    private fun tab(label: String): SemanticsMatcher =
        (hasText(label) or hasContentDescription(label)) and hasClickAction() and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and
            hasAnyAncestor(hasTestTag("appBottomNavigation"))

    private fun playUntilItAdvances(song: SongItem) {
        instrumentation.runOnMainSync { PlayerManager.playPlaylist(listOf(song), startIndex = 0) }
        composeRule.waitUntil(PLAYBACK_TIMEOUT_MS) {
            PlayerManager.currentSongFlow.value?.name == song.name &&
                PlayerManager.isPlayingFlow.value && PlayerManager.playbackPositionFlow.value >= HEARD_MS
        }
        composeRule.waitUntil(PLAYBACK_TIMEOUT_MS) {
            composeRule.onAllNodesWithText(song.name).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openAndLeavePlayer() {
        composeRule.onNodeWithTag(MINI_PLAYER_TAG, useUnmergedTree = true).performClick()
        composeRule.waitUntil(START_TIMEOUT_MS) { composeRule.onNodeWithTag(PLAYER_BACK_TAG).isDisplayed() }
        composeRule.onNodeWithTag(PLAYER_BACK_TAG).performClick()
        composeRule.waitUntil(START_TIMEOUT_MS) {
            composeRule.onNodeWithTag(MINI_PLAYER_TAG, useUnmergedTree = true).isDisplayed()
        }
    }

    private fun stopPlayback() {
        instrumentation.runOnMainSync { context.stopService(Intent(context, AudioPlayerService::class.java)) }
        composeRule.waitUntil(PLAYBACK_TIMEOUT_MS) { !AudioPlayerService.isInstanceActiveForDiagnostics() }
        instrumentation.runOnMainSync { PlayerManager.release() }
    }

    private fun localSong() = SongItem(
        id = 28L,
        // 文件里没有标题，应用读过文件以后会改用文件名；一开始就用它，前后才是同一个名字
        name = tone.nameWithoutExtension,
        artist = "androidTest",
        album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
        albumId = 0L,
        durationMs = TONE_SECONDS * 1_000L,
        coverUrl = null,
        mediaUri = Uri.fromFile(tone).toString(),
        localFilePath = tone.absolutePath
    )

    private fun writeTone(file: File, seconds: Int) {
        val samples = SAMPLE_RATE * seconds
        val wav = ByteBuffer.allocate(WAV_HEADER_BYTES + samples * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(WAV_HEADER_BYTES - 8 + samples * 2).put("WAVEfmt ".toByteArray())
            putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(samples * 2)
            repeat(samples) { putShort((sin(2.0 * PI * 440.0 * it / SAMPLE_RATE) * Short.MAX_VALUE * 0.2).toInt().toShort()) }
        }
        file.writeBytes(wav.array())
    }

    private companion object {
        const val TONE_SECONDS = 60
        const val SAMPLE_RATE = 44_100
        const val WAV_HEADER_BYTES = 44
        const val HEARD_MS = 1_000L

        // 软件渲染的旧系统模拟器冷启动很慢
        const val START_TIMEOUT_MS = 90_000L
        const val PLAYBACK_TIMEOUT_MS = 45_000L
        const val MINI_PLAYER_TAG = "appMiniPlayer"
        const val PLAYER_BACK_TAG = "nowPlayingBackButton"
    }
}
