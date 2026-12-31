@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.spatial

import android.content.Context
import android.os.Process
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsRuntimeState
import moe.ouom.neriplayer.core.player.audio.processing.PlaybackVolumeBalanceState
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.inference.InferenceThreadPoolGate
import moe.ouom.neriplayer.core.player.insight.AppLocalInsightPort
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.insight.TrackAudioDecoder
import moe.ouom.neriplayer.core.player.karaoke.Karaoke
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntime
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntimeState
import moe.ouom.neriplayer.core.player.karaoke.device.adviseKaraoke
import moe.ouom.neriplayer.core.player.karaoke.device.readKaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.spatial.sink.NativeSurroundRenderer
import moe.ouom.neriplayer.core.player.spatial.sink.SpatialSinkHost
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** 空间音频：提前算好每首歌的摆法，戴耳机播放时再按它把立体声铺开 */
object SpatialAudio {
    private const val DIRECTORY = "spatial-maps"
    private val headphones = setOf(AudioOutputRoute.BLUETOOTH, AudioOutputRoute.WIRED, AudioOutputRoute.USB)

    private class Parts(context: Context) {
        val output = SpatialOutput.of(context)
        val store = SpatialMapStore(File(context.noBackupFilesDir, DIRECTORY))
        val playback = SpatialPlayback(store, output, placementReader(), ::allowed, NativeSurroundRenderer::create)
        val preparer = SpatialPreparer(
            store = store,
            openVocals = { openVocals(context) },
            listener = object : SongListener {
                private val decoder = TrackAudioDecoder(context)
                override fun <R : Any> listen(audio: TrackAudio, consumer: (Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R? =
                    decoder.decode(audio, consumer, mayContinue)
            },
            dispatcher = AppLocalInsightPort.analysisDispatcher
        )
    }

    private val parts by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { Parts(PlayerDependencies.applicationContext) }

    /** 这台手机有没有系统空间音频；没有时不用给用户看这个功能 */
    fun supported(): Boolean = PlayerDependencies.isInitialized() && parts.output.supported

    /** 现在接着的耳机能不能放出来，还没开始用时也能看 */
    val playable: Flow<Boolean> by lazy {
        combine(parts.output.state, AudioEffectsRuntimeState.stats) { ready, stats -> ready && stats.route in headphones }.distinctUntilChanged()
    }

    internal val sinkHost: SpatialSinkHost get() = parts.playback
    internal val store: SpatialMapStore get() = parts.store
    internal val preparer: SpatialPreparer get() = parts.preparer

    /** 一起听时要和别人对齐，独占输出和左右平衡都只认双声道，正在消除人声时摆法对不上 */
    private fun allowed(): Boolean = PlayerManager.playerPreferences.output.spatialAudioEnabled &&
        AudioEffectsRuntimeState.current().route in headphones &&
        !LanPlaybackBinding.active &&
        !KaraokeRuntimeState.current().separates &&
        PlaybackVolumeBalanceState.current() == 0f

    private fun placementReader(): Executor = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            task.run()
        }, "neri-spatial-map").apply { isDaemon = true }
    }

    private suspend fun openVocals(context: Context): OpenVocals? {
        val model = Karaoke.controllerOrNull()?.backgroundModel() ?: return null
        val threads = adviseKaraoke(readKaraokeDeviceProfile(context)).balanced.threads
        val vocals = BackgroundVocals(model, shouldYield = { model.busyWithPlayback() }) { KaraokeRuntime.openForBackground(it, threads) }
        return OpenVocals(vocals, vocals::close)
    }

    private fun KaraokeModelSpec.busyWithPlayback(): Boolean =
        if (accelerated == null) InferenceThreadPoolGate.shared.backgroundShouldYield else KaraokeRuntimeState.current().separates
}
