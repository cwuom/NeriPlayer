@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.spatial

import android.content.Context
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsRuntimeState
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.insight.AppLocalInsightPort
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.insight.TrackAudioDecoder
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.prepare.PrepareItem
import moe.ouom.neriplayer.core.player.prepare.SongPreparation
import moe.ouom.neriplayer.core.player.spatial.calibration.HeadphoneCalibration
import moe.ouom.neriplayer.core.player.spatial.probe.ProbedRenderer
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialSpeed
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialSpeedTest
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialTakeFile
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialTakes
import moe.ouom.neriplayer.core.player.spatial.probe.SurroundProbe
import moe.ouom.neriplayer.core.player.spatial.sink.NativeSurroundRenderer
import moe.ouom.neriplayer.core.player.spatial.sink.SpatialSinkHost
import moe.ouom.neriplayer.data.settings.update.gitHubProxyPreferenceFlow
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** 空间音频：提前算好每首歌的摆法，戴耳机播放时再按它把立体声铺开 */
object SpatialAudio {
    private const val DIRECTORY = "spatial-maps"
    private const val MODEL_DIRECTORY = "spatial-model"

    /** 再多就轮到小核，几乎不再变快 */
    private const val MOST_LANES = 4

    private val lanes = Runtime.getRuntime().availableProcessors().coerceIn(1, MOST_LANES)

    private class Parts(context: Context) {
        val output = SpatialOutput.of(context)
        val store = SpatialMapStore(File(context.noBackupFilesDir, DIRECTORY))
        val playback = SpatialPlayback(
            store, output, placementReader(), PlayerManagerSpatialPort::allowed, PlayerManagerSpatialPort::rendersInApp,
            onDamaged = { SongPreparation.redo(it, PrepareItem.SPATIAL) }
        ) { map, format, route ->
            NativeSurroundRenderer.create(map, format, route, PlayerManagerSpatialPort::taste, HeadphoneCalibration::earsNow)?.let { ProbedRenderer(it, format, probe) }
        }
        val model = SpatialModel(
            files = KaraokeAssetStore(File(context.noBackupFilesDir, MODEL_DIRECTORY)),
            downloader = { permitted ->
                val all = PlayerDependencies.repositories
                KaraokeDownloader(all.sharedOkHttpClient, all.settingsRepo.gitHubProxyPreferenceFlow.map { it.proxies }, permitted)
            },
            dispatcher = Dispatchers.IO
        )

        init {
            // 播放线程要用，先在后台从磁盘读好
            PlayerDependencies.launchBackgroundIo { HeadphoneCalibration.warmUp() }
        }

        val listener = object : SongListener {
            private val decoder = TrackAudioDecoder(context)
            override fun <R : Any> listen(audio: TrackAudio, consumer: (Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R? =
                decoder.decode(audio, consumer, mayContinue)
        }
        val preparer = SpatialPreparer(
            store = store,
            listener = listener,
            dispatcher = AppLocalInsightPort.analysisDispatcher,
            model = model::load,
            onPrepared = playback::placed
        ) { rate, network -> NativeSpatialMapBuilder(rate, network, lanes) }
        private val followPort = PlayerManagerSpatialFollowPort(context, store, model, playback.systemPlays)
        private val follower = SpatialFollower(followPort, preparer)
        val song: StateFlow<SpatialSong> get() = follower.state

        suspend fun follow() = follower.follow(followPort.songs)
    }

    private val alwaysFits = MutableStateFlow(true)
    private val nothingPlaying = MutableStateFlow(SpatialSong.OFF)
    private val nothingMissing = MutableStateFlow(SpatialModelState.READY)

    internal val probe = SurroundProbe()

    private val parts by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { Parts(PlayerDependencies.applicationContext) }

    /** 系统没有空间音频时还可以由应用渲染，所以只看有没有核心库 */
    fun supported(): Boolean = PlayerDependencies.isInitialized() && SpatialNativeBridge.available

    /** 这台手机自己有没有空间音频 */
    fun systemSupported(): Boolean = supported() && parts.output.supported

    /** 现在接着耳机没有，还没开始用时也能看 */
    val onHeadphones: Flow<Boolean> by lazy {
        AudioEffectsRuntimeState.stats.map { it.route in PlayerManagerSpatialPort.headphones }.distinctUntilChanged()
    }

    /** 现在接着的耳机，系统能不能放出来 */
    val playable: Flow<Boolean> by lazy {
        combine(parts.output.state, onHeadphones) { ready, worn -> ready && worn }.distinctUntilChanged()
    }

    /** 正在放的这首能不能铺开，单声道的不能 */
    val fits: StateFlow<Boolean> get() = if (supported()) parts.playback.fits else alwaysFits

    /** 正在放的这首拆开了没有 */
    val song: StateFlow<SpatialSong> get() = if (supported()) parts.song else nothingPlaying

    /** 认乐器的模型下载了没有 */
    val model: StateFlow<SpatialModelState> get() = if (supported()) parts.model.state else nothingMissing

    /** 用户点了重试；离开页面也接着下 */
    fun downloadModel() {
        if (supported()) PlayerDependencies.launchBackgroundIo { parts.model.retry() }
    }

    /** 模型在不在手机上，不在时先下载 */
    internal suspend fun hasModel(permitted: () -> Boolean): Boolean = supported() && parts.model.load(permitted) != null

    /** 开着的时候一直跟着正在放的歌算 */
    internal fun follow(scope: CoroutineScope, enabled: Flow<Boolean>) {
        if (!supported()) return
        scope.launch { parts.follow() }
        scope.launch { enabled.distinctUntilChanged().collectLatest { if (it) parts.model.load() } }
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

    /** 从一个线程试到平时用的那么多；模型没下成时返回假 */
    internal suspend fun measure(audio: TrackAudio, report: (SpatialSpeed) -> Unit): Boolean {
        val network = parts.model.load() ?: return false
        val choices = generateSequence(1) { it * 2 }.takeWhile { it <= lanes }.toList()
        SpatialSpeedTest(parts.listener, AppLocalInsightPort.analysisDispatcher, { rate, lanes -> NativeSpatialMapBuilder(rate, network, lanes) })
            .run(audio, choices, report)
        return true
    }

    /** 把这首歌从 [from] 秒起的一段做成三个版本；还没算过摆法时先算。模型没下成、没有声音时为空 */
    internal suspend fun takes(recording: String, audio: TrackAudio, from: Double): List<SpatialTakeFile>? {
        val network = parts.model.load() ?: return null
        if (!preparer.prepare(recording, network) { audio }) return null
        val placement = withContext(Dispatchers.IO) { store.read(recording) } ?: return null
        return SpatialTakes(parts.listener, AppLocalInsightPort.analysisDispatcher) { map, excerpt, lead ->
            SpatialNativeBridge.nativeTakes(map, excerpt.stereo, excerpt.frames, excerpt.sampleRate, excerpt.seconds, lead)?.toList()
        }.make(audio, placement, from)
    }

    private fun placementReader(): Executor = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            task.run()
        }, "neri-spatial-map").apply { isDaemon = true }
    }
}
