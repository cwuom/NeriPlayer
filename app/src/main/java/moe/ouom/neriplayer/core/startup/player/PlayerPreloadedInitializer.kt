package moe.ouom.neriplayer.core.startup.player

import android.app.Application
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.os.SystemClock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.persistence.RestoredPlayerStatePreload
import moe.ouom.neriplayer.core.player.persistence.preloadRestoredPlayerState
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackPreferenceSnapshot
import moe.ouom.neriplayer.data.settings.playback.readPlaybackPreferenceSnapshot

/**
 * 播放偏好和上次播放快照都在 IO 上预读，主线程只做内存态初始化；
 * 裸 PlayerManager.initialize() 会在调用线程同步读取设置与 Room，主线程调用会造成 ANR
 */
internal class PlayerPreloadedInitializer(
    private val app: Application,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val readPreferences: suspend (Application) -> PlaybackPreferenceSnapshot = { application ->
        readPlaybackPreferenceSnapshot(application)
    },
    private val preloadState: suspend (Application, PlaybackPreferenceSnapshot) -> RestoredPlayerStatePreload =
        { application, preferences ->
            preloadRestoredPlayerState(
                app = application,
                keepLastPlaybackProgressEnabled = preferences.keepLastPlaybackProgress,
                keepPlaybackModeStateEnabled = preferences.keepPlaybackModeState
            )
        },
    private val initializePlayer: (Application, PlaybackPreferenceSnapshot, RestoredPlayerStatePreload) -> Unit =
        { application, preferences, restoredState ->
            PlayerManager.initializePreloadedRestoration(
                app = application,
                startupPlaybackPreferences = preferences,
                restorationPreload = restoredState
            )
        },
    private val playerReady: () -> Boolean = { PlayerManager.initialized }
) {
    suspend fun initialize(beforeInitialize: suspend () -> Unit = {}): PlaybackPreferenceSnapshot {
        val startedAt = SystemClock.elapsedRealtime()
        val preferences = withContext(ioDispatcher) { readPreferences(app) }
        // 已经在跑的播放器用不上整张队列的快照
        val preloaded = if (playerReady()) null else withContext(ioDispatcher) { preloadState(app, preferences) }
        val preloadedAt = SystemClock.elapsedRealtime()
        beforeInitialize()
        // 等界面出帧时播放器可能被释放，这时补读一次，否则初始化会在主线程读整张队列
        val restoredState = preloaded
            ?: if (playerReady()) RestoredPlayerStatePreload.NeedsFallback
            else withContext(ioDispatcher) { preloadState(app, preferences) }
        initializePlayer(app, preferences, restoredState)
        NPLogger.i("NERI-App", "Player initialized: preloadMs=${preloadedAt - startedAt}, totalMs=${SystemClock.elapsedRealtime() - startedAt}")
        return preferences
    }
}
