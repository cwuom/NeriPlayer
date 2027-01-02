@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.spatial

import android.content.Context
import android.os.Process
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsRuntimeState
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.inference.InferenceThreadPoolGate
import moe.ouom.neriplayer.core.player.insight.AppLocalInsightPort
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.insight.TrackAudioDecoder
import moe.ouom.neriplayer.core.player.karaoke.Karaoke
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntime
import moe.ouom.neriplayer.core.player.karaoke.device.adviseKaraoke
import moe.ouom.neriplayer.core.player.karaoke.device.readKaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.prefetch.isOnFreeNetwork
import moe.ouom.neriplayer.core.player.prepare.PrepareItem
import moe.ouom.neriplayer.core.player.prepare.SongPreparation
import moe.ouom.neriplayer.core.player.spatial.probe.ProbedRenderer
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialSpeed
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialSpeedTest
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialStep
import moe.ouom.neriplayer.core.player.spatial.probe.SurroundProbe
import moe.ouom.neriplayer.core.player.spatial.probe.VocalWay
import moe.ouom.neriplayer.core.player.spatial.sink.NativeSurroundRenderer
import moe.ouom.neriplayer.core.player.spatial.sink.SpatialSinkHost
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** 空间音频：提前算好每首歌的摆法，戴耳机播放时再按它把立体声铺开 */
object SpatialAudio {
    private const val DIRECTORY = "spatial-maps"
    private const val BACKGROUND_THREADS = 2

    private class Parts(context: Context) {
        val output = SpatialOutput.of(context)
        val store = SpatialMapStore(File(context.noBackupFilesDir, DIRECTORY))
        val playback = SpatialPlayback(
            store, output, placementReader(), PlayerManagerSpatialPort::allowed, onDamaged = { SongPreparation.redo(it, PrepareItem.SPATIAL) }
        ) { map, format ->
            NativeSurroundRenderer.create(map, format)?.let { ProbedRenderer(it, format, probe) }
        }
        val listener = object : SongListener {
            private val decoder = TrackAudioDecoder(context)
            override fun <R : Any> listen(audio: TrackAudio, consumer: (Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R? =
                decoder.decode(audio, consumer, mayContinue)
        }
        val preparer = SpatialPreparer(
            store = store,
            openVocals = { openVocals(context) },
            listener = listener,
            dispatcher = AppLocalInsightPort.analysisDispatcher
        )
    }

    internal val probe = SurroundProbe()

    private val parts by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { Parts(PlayerDependencies.applicationContext) }

    /** 这台手机有没有系统空间音频；没有时不用给用户看这个功能 */
    fun supported(): Boolean = PlayerDependencies.isInitialized() && parts.output.supported

    /** 现在接着的耳机能不能放出来，还没开始用时也能看 */
    val playable: Flow<Boolean> by lazy {
        combine(parts.output.state, AudioEffectsRuntimeState.stats) { ready, stats ->
            ready && stats.route in PlayerManagerSpatialPort.headphones
        }.distinctUntilChanged()
    }

    internal val sinkHost: SpatialSinkHost get() = parts.playback

    /** 开关变了；之前打不开过的输出可以再试 */
    internal fun onSwitched() {
        if (supported()) parts.playback.tryAgain()
    }

    internal val store: SpatialMapStore get() = parts.store
    internal val preparer: SpatialPreparer get() = parts.preparer

    internal fun statusWith(song: SpatialSongState, stored: SpatialUsage) = SpatialAudioStatus(
        supported = parts.output.supported,
        ready = parts.output.ready,
        allowed = PlayerManagerSpatialPort.allowed(),
        refused = parts.playback.refused,
        song = song,
        playing = probe.playing,
        storedSongs = stored.songs,
        storedBytes = stored.bytes,
        system = parts.output.describe()
    )

    /** 处理器上从一个线程试到这台手机建议的上限，再试现在用的加速芯片 */
    internal suspend fun measure(audio: TrackAudio, report: (SpatialSpeed) -> Unit) {
        val most = adviseKaraoke(readKaraokeDeviceProfile(PlayerDependencies.applicationContext)).maxThreads
        val ways = Karaoke.controllerOrNull()?.backgroundChoices().orEmpty().flatMap { model ->
            if (model.accelerated != null) listOf(model.way(SpatialStep.ACCELERATOR, threads = 1))
            else listOf(1, 2, 4).filter { it <= most }.map { model.way(SpatialStep.PROCESSOR, it) }
        }
        SpatialSpeedTest(parts.listener, AppLocalInsightPort.analysisDispatcher, ::NativeSpatialMapBuilder).run(audio, ways, report)
    }

    private fun KaraokeModelSpec.way(step: SpatialStep, threads: Int) = VocalWay(step, threads, id) {
        val vocals = BackgroundVocals(this, shouldYield = { busyWithPlayback() }) { KaraokeRuntime.openForBackground(it, threads) }
        OpenVocals(vocals, vocals.threads, vocals::close)
    }

    private fun placementReader(): Executor = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            task.run()
        }, "neri-spatial-map").apply { isDaemon = true }
    }

    private suspend fun openVocals(context: Context): OpenVocals? {
        val karaoke = Karaoke.controllerOrNull() ?: return null
        if (context.isOnFreeNetwork()) karaoke.addLightModel()
        val model = karaoke.backgroundModel() ?: return null
        // 两个线程快一半；再加线程几乎不再变快，只会更热
        val threads = minOf(BACKGROUND_THREADS, adviseKaraoke(readKaraokeDeviceProfile(context)).maxThreads)
        val vocals = BackgroundVocals(model, shouldYield = { model.busyWithPlayback() }) { KaraokeRuntime.openForBackground(it, threads) }
        return OpenVocals(vocals, vocals.threads, vocals::close)
    }

    private fun KaraokeModelSpec.busyWithPlayback(): Boolean =
        if (accelerated == null) InferenceThreadPoolGate.shared.backgroundShouldYield else KaraokeRuntime.separatesPlayback
}
