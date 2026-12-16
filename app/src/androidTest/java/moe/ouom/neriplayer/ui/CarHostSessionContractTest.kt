package moe.ouom.neriplayer.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.activity.MainActivity
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.core.startup.debug.DebugBuildWarningRepository
import moe.ouom.neriplayer.core.startup.debug.debugBuildWarningDataStore
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.testutil.MediaBrowserIsolationRule
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.testutil.grantRuntimePermissions
import moe.ouom.neriplayer.testutil.playbackRuntimePermissions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * 车联宿主（CarLife 融合投屏、UCar 等）不走媒体浏览服务，而是像这里一样凭媒体控制权限
 * 枚举活动会话，读元数据和播放状态填充车机卡片，再用 TransportControls 或媒体键回控。
 * 用同一条系统路径固定播放器必须满足的约定。
 */
@RunWith(AndroidJUnit4::class)
class CarHostSessionContractTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private var host: MediaController? = null
    private var restoreStartupState: (suspend () -> Unit)? = null

    @Before
    fun preparePlayer() {
        assumeComposeHostAvailable()
        acceptStartupScreens()
        grantRuntimePermissions(*playbackRuntimePermissions())
        composeRule.runOnIdle {
            PlayerManager.release()
            PlayerManager.initialize(composeRule.activity.application)
        }
    }

    @After
    fun tearDown() {
        try {
            composeRule.activityRule.scenario.close()
        } finally {
            try {
                instrumentation.runOnMainSync {
                    context.stopService(Intent(context, AudioPlayerService::class.java))
                }
                composeRule.waitUntil(15_000L) { !AudioPlayerService.isInstanceActiveForDiagnostics() }
            } finally {
                try {
                    instrumentation.runOnMainSync { PlayerManager.release() }
                } finally {
                    restoreStartupState?.let { restore -> runBlocking { restore() } }
                }
            }
        }
    }

    @Test
    fun hostReadsTrackInfoFromTheActiveSession() {
        val songs = startPlayback()
        val controller = awaitHostController { it.title() == songs[0].name && it.isPlaying() }
        val metadata = checkNotNull(controller.metadata)
        val state = checkNotNull(controller.playbackState)

        assertEquals("androidTest", metadata.getString(MediaMetadata.METADATA_KEY_ARTIST))
        assertTrue("换曲判定依赖稳定的媒体 ID", !metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).isNullOrBlank())
        // 曲库里时长未知的曲目也必须回填真实时长：CarLife 宿主丢弃时长为 0 的曲目信息和进度
        awaitHost("时长未知的曲目没有回填会话时长") {
            (it.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L) > 0L
        }
        for (action in REQUIRED_HOST_ACTIONS) {
            assertTrue("会话缺少车机按钮依赖的操作位 $action", state.actions and action != 0L)
        }
        assertTrue("播放中必须报告推进速度，车机进度条按它外推", state.playbackSpeed > 0f)
        assertNotNull("外部控制器需要会话的启动入口回到播放器", controller.sessionActivity)
    }

    @Test
    fun hostTransportControlsDriveThePlayer() {
        val songs = startPlayback()
        val controls = awaitHostController { it.title() == songs[0].name && it.isPlaying() }.transportControls

        controls.skipToNext()
        awaitHost("车机下一首没有切歌") { it.title() == songs[1].name }
        controls.skipToPrevious()
        awaitHost("车机上一首没有切歌") { it.title() == songs[0].name }
        controls.pause()
        awaitHost("车机暂停没有生效") { it.playbackState?.state == PlaybackState.STATE_PAUSED }
        controls.play()
        awaitHost("车机播放没有生效") { it.isPlaying() }
    }

    @Test
    fun steeringWheelMediaKeysReachTheSession() {
        val songs = startPlayback()
        awaitHostController { it.title() == songs[0].name && it.isPlaying() }

        // 宿主在会话不支持对应操作位时退回系统媒体键，蓝牙 AVRCP 的方向盘按键也走这条路
        pressMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
        awaitHost("媒体键下一首没有切歌") { it.title() == songs[1].name }
        pressMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        awaitHost("媒体键上一首没有切歌") { it.title() == songs[0].name }
        pressMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        awaitHost("独立的暂停键没有生效") { it.playbackState?.state == PlaybackState.STATE_PAUSED }
        pressMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        awaitHost("独立的播放键没有生效") { it.isPlaying() }
        // 车机切换音源时经 AVRCP 发来的停止键：会话不声明 ACTION_STOP，系统默认处理会直接丢弃它
        pressMediaKey(KeyEvent.KEYCODE_MEDIA_STOP)
        awaitHost("停止键没有让播放停下") { it.playbackState?.state == PlaybackState.STATE_PAUSED }
        assertEquals("停止键不能清掉当前曲目", songs[0].name, awaitHostController { true }.title())
    }

    @Test
    fun hostFavoriteButtonSetsTheRequestedCollectState() {
        // 本地文件要匹配到在线曲目后才能直接收藏，车机卡片也只对这类曲目显示收藏按钮
        val songs = startPlayback(firstSongCollectable = true)
        val controller = awaitHostController { it.title() == songs[0].name && it.isPlaying() }
        val initial = awaitHost("可收藏的曲目没有发布收藏键") { it.collectState() != null }.collectState()
        // 宿主只在看到上一次结果后才会发出相反的目标；这里同样只在确有残留收藏时才先取消，
        // 不发送观察不到结果的请求，避免它和后面的请求在收藏队列里并发
        if (initial == COLLECTED) {
            controller.requestCollect(false)
            awaitHost("车机取消收藏没有生效") { it.collectState() == NOT_COLLECTED }
        }
        try {
            // 连续点击时宿主会重复投递同一个目标状态，收藏不能被第二次请求反向切掉
            controller.requestCollect(true)
            controller.requestCollect(true)
            awaitHost("车机收藏没有生效") { it.collectState() == COLLECTED }
            // 会话回调按顺序处理，暂停生效说明两次收藏请求都已送达，再留出收藏写入完成的时间
            controller.transportControls.pause()
            awaitHost("车机暂停没有生效") { it.playbackState?.state == PlaybackState.STATE_PAUSED }
            Thread.sleep(COLLECT_SETTLE_MS)
            assertEquals("重复的收藏请求把收藏切了回去", COLLECTED, controller.collectState())
        } finally {
            controller.requestCollect(false)
            awaitHost("测试结束后没有恢复未收藏") { it.collectState() == NOT_COLLECTED }
        }

        controller.transportControls.skipToNext()
        awaitHost("不能直接收藏的本地曲目仍然显示收藏按钮") {
            it.title() == songs[1].name && it.collectState() == null
        }
    }

    private fun startPlayback(firstSongCollectable: Boolean = false): List<SongItem> {
        // 首曲故意不带时长，对应搜索结果、链接导入等拿不到时长的来源
        val first = createLocalSong(1, durationMs = 0L).let {
            if (!firstSongCollectable) it
            else it.copy(matchedLyricSource = MusicPlatform.CLOUD_MUSIC, matchedSongId = MATCHED_SONG_ID)
        }
        val songs = listOf(first, createLocalSong(2), createLocalSong(3))
        composeRule.runOnIdle { PlayerManager.playPlaylist(songs, startIndex = 0) }
        composeRule.waitUntil(timeoutMillis = HOST_TIMEOUT_MS) {
            PlayerManager.currentSongFlow.value?.name == songs[0].name &&
                PlayerManager.isPlayingFlow.value &&
                AudioPlayerService.isInstanceActiveForDiagnostics()
        }
        return songs
    }

    /**
     * 车联宿主持有 MEDIA_CONTENT_CONTROL，测试借用 shell 的同名权限走相同的系统校验。
     * 借用期间系统会把本应用的音频焦点申请也记到 shell 名下并拒绝，
     * 所以只在播放已经开始后借用一瞬间取出控制器，之后和宿主一样凭会话令牌读写。
     */
    private fun hostController(): MediaController? {
        host?.let { return it }
        val manager = context.getSystemService(MediaSessionManager::class.java)
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(Manifest.permission.MEDIA_CONTENT_CONTROL)
        try {
            host = manager.getActiveSessions(null).firstOrNull { it.packageName == context.packageName }
        } finally {
            automation.dropShellPermissionIdentity()
        }
        return host
    }

    private fun awaitHostController(ready: (MediaController) -> Boolean): MediaController =
        awaitHost("车联宿主没有读到播放中的会话", ready)

    private fun awaitHost(message: String, condition: (MediaController) -> Boolean): MediaController {
        val deadline = SystemClock.elapsedRealtime() + HOST_TIMEOUT_MS
        var last: MediaController? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            last = hostController()
            if (last != null && condition(last)) return last
            Thread.sleep(50)
        }
        throw AssertionError(
            "$message: title=${last?.title()} state=${last?.playbackState?.state} " +
                "duration=${last?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)}"
        )
    }

    private fun pressMediaKey(keyCode: Int) {
        val audioManager = context.getSystemService(AudioManager::class.java)
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun MediaController.title(): String? = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)

    private fun MediaController.isPlaying(): Boolean = playbackState?.state == PlaybackState.STATE_PLAYING

    private fun MediaController.collectState(): String? = metadata?.getString(UCAR_METADATA_COLLECT_STATE)

    private fun MediaController.requestCollect(collected: Boolean) {
        val extras = Bundle().apply {
            putString(UCAR_EXTRA_COLLECT_STATE, if (collected) COLLECTED else NOT_COLLECTED)
        }
        transportControls.sendCustomAction(UCAR_ACTION_COLLECT, extras)
    }

    private fun acceptStartupScreens() {
        val activity = composeRule.activity
        val settingsRepository = SettingsRepository(activity.applicationContext)
        val warningStore = activity.applicationContext.debugBuildWarningDataStore
        runBlocking {
            val warning = warningStore.data.first()
            val disclaimer = settingsRepository.disclaimerAcceptedFlow.filterNotNull().first()
            val onboarding = settingsRepository.startupOnboardingCompletedFlow.filterNotNull().first()
            // 先登记恢复动作再修改，准备阶段中途失败时 tearDown 也能还原
            restoreStartupState = {
                warningStore.updateData { warning }
                settingsRepository.setDisclaimerAccepted(disclaimer)
                settingsRepository.setStartupOnboardingCompleted(onboarding)
            }
            DebugBuildWarningRepository(activity.applicationContext).acknowledge()
            settingsRepository.setDisclaimerAccepted(true)
            settingsRepository.setStartupOnboardingCompleted(true)
        }
        val mainTabLabel = activity.getString(R.string.nav_explore)
        val warningTitle = activity.getString(R.string.debug_build_warning_title)
        composeRule.waitUntil(timeoutMillis = HOST_TIMEOUT_MS) {
            composeRule.onAllNodesWithContentDescription(mainTabLabel).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(warningTitle).fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun createLocalSong(index: Int, durationMs: Long = TONE_SECONDS * 1_000L): SongItem {
        val file = File(composeRule.activity.cacheDir, "car_host_contract_tone_$index.wav")
        if (!file.exists()) writeTestToneWav(file, frequencyHz = 220.0 * index)
        return SongItem(
            id = 9_000L + index,
            name = "car_host_contract_tone_$index",
            artist = "androidTest",
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
            albumId = 0L,
            durationMs = durationMs,
            coverUrl = null,
            mediaUri = Uri.fromFile(file).toString(),
            localFilePath = file.absolutePath,
        )
    }

    /** 足够长的单声道提示音，测试期间不会自然播完而自动切歌 */
    private fun writeTestToneWav(file: File, frequencyHz: Double) {
        val totalSamples = SAMPLE_RATE * TONE_SECONDS
        val pcm = ByteBuffer.allocate(totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in 0 until totalSamples) {
            val amplitude = sin(2.0 * PI * frequencyHz * sample / SAMPLE_RATE) * Short.MAX_VALUE * 0.1
            pcm.putShort(amplitude.toInt().toShort())
        }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + pcm.capacity())
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(SAMPLE_RATE)
            putInt(SAMPLE_RATE * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(pcm.capacity())
        }
        FileOutputStream(file).use { output ->
            output.write(header.array())
            output.write(pcm.array())
        }
    }

    private companion object {
        // 系统媒体恢复会在播放后重绑浏览服务；车联宿主只读会话，整组用例期间关掉浏览入口
        @ClassRule
        @JvmField
        val mediaBrowserIsolation: org.junit.rules.TestRule = MediaBrowserIsolationRule()

        const val HOST_TIMEOUT_MS = 30_000L
        const val SAMPLE_RATE = 22_050
        const val TONE_SECONDS = 60
        const val COLLECT_SETTLE_MS = 1_000L

        // 收藏按网易云 ID 匹配已有曲目，用不可能真实存在的 ID，避免改到设备上原有的收藏
        const val MATCHED_SONG_ID = "9223372036854770568"

        // 宿主一侧的协议字面量，故意不引用应用内的常量：改动常量必须同时改这里
        const val UCAR_METADATA_COLLECT_STATE = "ucar.media.metadata.COLLECT_STATE"
        const val UCAR_ACTION_COLLECT = "ucar.media.action.COLLECT"
        const val UCAR_EXTRA_COLLECT_STATE = "ucar.media.bundle.COLLECT_STATE"
        const val COLLECTED = "1"
        const val NOT_COLLECTED = "0"

        /** 车机卡片的播放/暂停、上一首、下一首按钮和进度拖动依赖的操作位 */
        val REQUIRED_HOST_ACTIONS = listOf(
            PlaybackState.ACTION_PLAY,
            PlaybackState.ACTION_PAUSE,
            PlaybackState.ACTION_SKIP_TO_NEXT,
            PlaybackState.ACTION_SKIP_TO_PREVIOUS,
            PlaybackState.ACTION_SEEK_TO,
        )
    }
}
