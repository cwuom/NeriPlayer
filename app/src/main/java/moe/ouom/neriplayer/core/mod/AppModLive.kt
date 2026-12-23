package moe.ouom.neriplayer.core.mod

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.live.LiveSound
import moe.ouom.neriplayer.core.player.audio.live.SoundFrame
import moe.ouom.neriplayer.core.player.audio.live.SoundRequest
import moe.ouom.neriplayer.core.player.audio.live.SoundState
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.mod.live.ModLive
import moe.ouom.neriplayer.mod.live.ModLiveFrame
import moe.ouom.neriplayer.mod.live.ModLiveState
import moe.ouom.neriplayer.mod.manifest.ModLiveSpec

/** 模组听到的就是正在响的声音。应用退到后台以后，只有说明了要在后台听的才接着听 */
internal class AppModLive(
    private val visible: StateFlow<Boolean>, private val casting: () -> Boolean = DlnaCastManager::isCastingActive,
    private val state: StateFlow<SoundState> = LiveSound.state,
    private val positionMs: () -> Long = PlayerManager.playbackPositionFlow::value,
    private val speed: () -> Float = { PlayerManager.playbackSoundStateFlow.value.speed }
) : ModLive {
    override fun state(background: Boolean): ModLiveState = when {
        !background && !visible.value -> ModLiveState.Background
        // 声音在另一台设备上，这里没有
        casting() -> ModLiveState.Casting
        else -> when (state.value) {
            SoundState.Paused -> ModLiveState.Paused
            SoundState.Unsupported -> ModLiveState.Unsupported
            SoundState.Ready -> ModLiveState.Live
        }
    }

    override suspend fun listen(spec: ModLiveSpec, onFrame: suspend (ModLiveFrame) -> Unit) {
        val clock = SongClock()
        visible.map { it || spec.background }.distinctUntilChanged().collectLatest { audible ->
            if (audible) LiveSound.listen(SoundRequest(spec.bands, spec.fps, spec.waveform)) { frame ->
                onFrame(frame.at(clock.at(positionMs(), speed())))
            }
        }
    }

    private fun SoundFrame.at(positionMs: Long) = ModLiveFrame(positionMs, bands, low, mid, high, rms, peak, beat, waveform)
}

/** 播放进度隔一会儿才报一次，中间的按时间往前推 */
internal class SongClock(private val nanoTime: () -> Long = System::nanoTime) {
    private var reported = -1L
    private var reportedAt = 0L
    private var askedAt = 0L

    fun at(positionMs: Long, speed: Float): Long {
        val now = nanoTime()
        // 隔了很久才来问，中间多半暂停过，那段时间不能算进去
        if (positionMs != reported || now - askedAt > PAUSED_NANOS) {
            reported = positionMs
            reportedAt = now
        }
        askedAt = now
        return positionMs + ((now - reportedAt) / 1_000_000 * speed).toLong().coerceIn(0L, MAX_AHEAD_MILLIS)
    }

    private companion object {
        const val MAX_AHEAD_MILLIS = 5_000L
        const val PAUSED_NANOS = 1_500_000_000L
    }
}

/** 有没有页面开着 */
internal class AppVisibility(application: Application) : Application.ActivityLifecycleCallbacks {
    private var started = 0
    private val shown = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = shown

    init {
        application.registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityStarted(activity: Activity) {
        started++
        shown.value = true
    }

    override fun onActivityStopped(activity: Activity) {
        started = (started - 1).coerceAtLeast(0)
        shown.value = started > 0
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
