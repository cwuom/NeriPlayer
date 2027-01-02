package moe.ouom.neriplayer.core.player.prepare

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.persistence.preloadRestoredPlayerState
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshot

/**
 * 预处理要用播放器的歌词偏好、缓存和取地址的办法
 *
 * 打开应用时由界面准备好它；夜里充电时系统只拉起后台任务，没有界面，要自己准备。只准备，不会开始播放
 */
internal class PreparationPlayer(
    private val appReady: () -> Boolean = PlayerDependencies::isInitialized,
    private val playerReady: () -> Boolean = { PlayerManager.initialized },
    private val start: suspend () -> Unit = ::startPlayer
) {
    /** 安全模式里应用不会初始化，这时返回 false */
    suspend fun awaitApp(): Boolean = await(appReady)

    suspend fun await(): Boolean {
        if (!awaitApp()) return false
        // 界面正在启动时让它先来，免得抢着做拖慢第一帧
        if (await(playerReady)) return true
        try {
            start()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w("SongPrepare", "the player could not be started for the preparation", error)
        }
        return playerReady()
    }

    private suspend fun await(ready: () -> Boolean): Boolean = withTimeoutOrNull(WAIT_MS) {
        while (!ready()) delay(POLL_MS)
        true
    } == true

    internal companion object {
        const val WAIT_MS = 10_000L
        private const val POLL_MS = 500L
    }
}

private suspend fun startPlayer() {
    val app = PlayerDependencies.applicationContext
    val preferences = withContext(Dispatchers.IO) { readPlaybackPreferenceSnapshot(app) }
    val saved = preloadRestoredPlayerState(app, preferences.keepLastPlaybackProgress, preferences.keepPlaybackModeState)
    withContext(Dispatchers.Main) { PlayerManager.initializePreloadedRestoration(app, preferences, saved) }
}
