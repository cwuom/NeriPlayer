@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.network

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManagerPersistenceWiring
import moe.ouom.neriplayer.core.player.currentPositionMsOr
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.policy.network.PLAYBACK_NETWORK_RESUME_WINDOW_MS
import moe.ouom.neriplayer.core.player.policy.network.PlaybackNetworkResumeRequest
import moe.ouom.neriplayer.core.player.policy.network.shouldHoldPlaybackForNetwork
import moe.ouom.neriplayer.core.player.policy.network.shouldResumePlaybackAfterNetworkRestored
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.traffic.hasConfirmedInternetAccess

private const val TAG = "NERI-NetworkResume"
private const val OFFLINE_CACHE_URL_PREFIX = "http://offline.cache/"

/** 网络回调到达后再等一下，DNS 和路由就绪前立刻重连多半还会失败 */
private const val NETWORK_SETTLE_DELAY_MS = 2_000L

internal fun mediaUrlRequiresNetwork(url: String?): Boolean {
    if (url.isNullOrBlank()) return true
    if (url.startsWith(OFFLINE_CACHE_URL_PREFIX)) return false
    return url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
}

/**
 * 只认系统验证过的网络：上游断开的 Wi-Fi 或认证页仍带 INTERNET 却没有 VALIDATED；
 * 被系统按 uid 拦网时 activeNetwork 也会返回 null，都和真正断网一样处理
 */
internal fun isPlaybackNetworkUsable(context: Context): Boolean = context.hasConfirmedInternetAccess()

/**
 * 断网导致的失败不再暂停了事或连跳整个队列：停在原位，网络回来后在窗口内自动续播。
 * 只在等待期间注册网络回调，平时不常驻
 */
internal object PlaybackNetworkResumeOwner {
    private val controller = PlayerManagerPersistenceWiring.createPlaybackNetworkResumeController()

    fun arm(context: Context, pending: PlaybackNetworkResumeRequest, onRestored: () -> Unit) =
        controller.arm(context, pending, onRestored)

    fun pending(): PlaybackNetworkResumeRequest? = controller.pending()

    fun disarm(reason: String) = controller.disarm(reason)
}

internal class PlaybackNetworkResumeController(
    private val mainScope: () -> CoroutineScope,
    private val application: () -> Application
) {
    private val lock = Any()
    private var request: PlaybackNetworkResumeRequest? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var expiryJob: Job? = null
    private var settleJob: Job? = null

    fun arm(context: Context, pending: PlaybackNetworkResumeRequest, onRestored: () -> Unit) {
        synchronized(lock) {
            request = pending
            registerLocked(context, onRestored)
            expiryJob?.cancel()
            expiryJob = mainScope().launch {
                delay(PLAYBACK_NETWORK_RESUME_WINDOW_MS.milliseconds)
                disarm("window_expired")
            }
        }
        NPLogger.w(TAG, "holding playback until network returns: reason=${pending.reason}, song=${pending.songKey}")
    }

    fun pending(): PlaybackNetworkResumeRequest? = synchronized(lock) { request }

    fun disarm(reason: String) {
        val context: Context
        val registered: ConnectivityManager.NetworkCallback
        synchronized(lock) {
            if (request == null && callback == null) return
            request = null
            expiryJob?.cancel()
            expiryJob = null
            settleJob?.cancel()
            settleJob = null
            registered = callback ?: return
            callback = null
            context = application()
        }
        runCatching {
            context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(registered)
        }
        NPLogger.d(TAG, "network resume disarmed: reason=$reason")
    }

    private fun registerLocked(context: Context, onRestored: () -> Unit) {
        if (callback != null) return
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = scheduleResume(context, onRestored)

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    scheduleResume(context, onRestored)
                }
            }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                if (!blocked) scheduleResume(context, onRestored)
            }
        }
        runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }
            .onSuccess { callback = networkCallback }
            .onFailure { error -> NPLogger.w(TAG, "register network callback failed", error) }
    }

    private fun scheduleResume(context: Context, onRestored: () -> Unit) {
        synchronized(lock) {
            if (request == null || settleJob?.isActive == true) return
            settleJob = mainScope().launch {
                delay(NETWORK_SETTLE_DELAY_MS.milliseconds)
                if (!isPlaybackNetworkUsable(context)) return@launch
                onRestored()
            }
        }
    }
}

internal class PlaybackNetworkResume(
    private val engine: PlayerEngineHandles,
    private val nowPlaying: NowPlayingStateOwner,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val monitor: PlaybackNetworkResumeOwner,
    private val port: PlaybackNetworkResumePort
) {
    /**
     * 断网时接管本该暂停或跳曲的失败分支；返回 true 表示已经停在原位并开始等网络
     */
    internal fun holdPlaybackForNetworkIfOffline(reason: String): Boolean {
        val song = nowPlaying.currentSong.value ?: return false
        val requiresNetwork = !port.isLocalSong(song) && mediaUrlRequiresNetwork(currentMedia.mediaUrl.value)
        if (!shouldHoldPlaybackForNetwork(playbackResume.resumeRequested, isPlaybackNetworkUsable(engine.application), requiresNetwork)) {
            return false
        }
        // 强制停止后播放器不再保留进度，恢复时显式从这里继续，不依赖"保留上次进度"设置
        // 切歌解析途中播放器里还是上一首，要用这次加载请求的位置
        val positionMs = if (playbackAttempt.isPendingMediaLoadActive()) {
            playbackAttempt.pendingMediaLoadPositionMs
        } else {
            engine.player.currentPositionMsOr(playbackStatus.positionMs.value)
        }.coerceAtLeast(0L)
        port.pauseImpl(
            forcePersist = true,
            commandSource = PlaybackCommandSource.LOCAL_SAFETY,
            allowFadeOut = false,
            debugReason = "network_hold:$reason",
            flushPlayerOutput = true
        )
        monitor.arm(
            context = engine.application,
            pending = PlaybackNetworkResumeRequest(
                songKey = song.stableKey(),
                requestToken = playbackAttempt.requestToken,
                positionGeneration = playbackAttempt.positionGeneration,
                positionMs = positionMs,
                armedAtElapsedMs = SystemClock.elapsedRealtime(),
                reason = reason
            ),
            onRestored = ::resumePlaybackAfterNetworkRestored
        )
        port.postPlayerEvent(PlayerEvent.ShowNotice(port.getLocalizedString(CoreCommonR.string.player_playback_waiting_for_network)))
        return true
    }

    private fun resumePlaybackAfterNetworkRestored() {
        val pending = monitor.pending() ?: return
        val shouldResume = shouldResumePlaybackAfterNetworkRestored(
            request = pending,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            currentSongKey = nowPlaying.currentSong.value?.stableKey(),
            currentRequestToken = playbackAttempt.requestToken,
            currentPositionGeneration = playbackAttempt.positionGeneration,
            playbackRequested = playbackResume.resumeRequested
        )
        monitor.disarm(if (shouldResume) "network_restored" else "stale_request")
        if (!shouldResume) return
        // 暂停时没有向一起听房间发命令；听众受房间规则限制时用安全来源恢复，同样不广播
        val commandSource = if (port.isLocalRoomControlRestricted()) {
            PlaybackCommandSource.LOCAL_SAFETY
        } else {
            PlaybackCommandSource.LOCAL
        }
        NPLogger.i(TAG, "network restored, resuming held playback: reason=${pending.reason}, source=$commandSource")
        port.playImpl(commandSource = commandSource, resumePositionOverrideMs = pending.positionMs)
    }
}

internal interface PlaybackNetworkResumePort {
    fun isLocalSong(song: SongItem): Boolean
    fun pauseImpl(forcePersist: Boolean = false, commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL, allowFadeOut: Boolean = true, debugReason: String, flushPlayerOutput: Boolean = false)
    fun playImpl(commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL, allowFadeIn: Boolean = true, resumePositionOverrideMs: Long? = null)
    fun postPlayerEvent(event: PlayerEvent)
    fun getLocalizedString(resId: Int, vararg formatArgs: Any): String
    fun isLocalRoomControlRestricted(): Boolean
}
