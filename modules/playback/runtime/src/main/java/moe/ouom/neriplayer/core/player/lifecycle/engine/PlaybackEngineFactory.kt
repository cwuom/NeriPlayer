@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.lifecycle.engine

import android.app.Application
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.audio.effects.AudioEffectsOwner
import moe.ouom.neriplayer.core.player.audio.effects.AudioOutputRouteMonitor
import moe.ouom.neriplayer.core.player.audio.focus.PlayerManagerSystemMixedPlaybackPort
import moe.ouom.neriplayer.core.player.audio.focus.SystemMixedPlaybackGuard
import moe.ouom.neriplayer.core.player.hold.PlaybackStorageMonitor
import moe.ouom.neriplayer.core.player.hold.StorageVolumeEvent
import moe.ouom.neriplayer.core.player.audio.output.OffloadTrackSelector
import moe.ouom.neriplayer.core.player.audio.output.PlaybackAudioOffload
import moe.ouom.neriplayer.core.player.engine.PlaybackExtractorsFactory
import moe.ouom.neriplayer.core.player.engine.ReactiveRenderersFactory
import moe.ouom.neriplayer.core.player.engine.datasource.CacheReadTrafficDataSource
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.engine.datasource.OwnedMediaSourceFactory
import moe.ouom.neriplayer.core.player.engine.datasource.PlaybackCacheKeyFactory
import moe.ouom.neriplayer.core.player.engine.datasource.PlaybackRouteDiagnostics
import moe.ouom.neriplayer.core.player.engine.datasource.ServerMediaLoadErrorPolicy
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.lifecycle.NeteaseInputFormat
import moe.ouom.neriplayer.core.player.lifecycle.buildAudioLoadControl
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import moe.ouom.neriplayer.data.local.storage.source.PlaybackMediaCacheStorage
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import moe.ouom.neriplayer.network.http.logHttpDiagnostics

internal class PlaybackEngineFactory(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val playerPreferences: PlayerPreferencesOwner,
    private val audioEffectsOwner: AudioEffectsOwner,
    private val audioOffload: PlaybackAudioOffload,
    private val neteaseInputFormat: NeteaseInputFormat,
    private val repositories: () -> PlayerRepositoryDependencies,
    private val port: PlaybackEngineFactoryPort
) {
    fun initializePlaybackEngine(app: Application, effectiveMaxCacheSize: Long?) {
        val mediaSourceFactory = createPlaybackMediaSourceFactory(app, effectiveMaxCacheSize)
        val selector = OffloadTrackSelector(app, engine.systemAudioOffload, audioEffectsOwner::onRouteChanged)
        val decoderStarvation = createDecoderStarvationFallback()
        val routeMonitor = AudioOutputRouteMonitor(app) { output ->
            selector.onRouteChanged(output)
            decoderStarvation.onRouteChanged(output, SystemClock.elapsedRealtime())
        }
        engine.attachPlayer(buildPlaybackPlayer(app, mediaSourceFactory, routeMonitor, selector))
        engine.player.addAnalyticsListener(PlaybackDecoderDiagnosticsListener(neteaseInputFormat))
        engine.player.addAnalyticsListener(decoderStarvation)
        attachPlaybackAudioOutput(routeMonitor)
        attachSystemMixedPlaybackGuard(app)
        runtimeSession.startStorageMonitor(PlaybackStorageMonitor(app, port::onStorageVolumeEvent))
        runtimeSession.mainScope.launch { port.followPlayingSongVolume() }
        nowPlaying.publishPlayWhenReady(engine.player.playWhenReady)
        nowPlaying.publishPlayerPlaybackState(engine.player.playbackState)
        audioOffload.observeAudioOffloadPreferences()

        engine.player.repeatMode = Player.REPEAT_MODE_OFF
        engine.player.addListener(port.createPlaybackPlayerListener())
        engine.player.playWhenReady = false
    }

    private fun createDecoderStarvationFallback() = DecoderStarvationFallback(
        engine = engine,
        sampleThreadLoad = PlaybackThreadLoad({ runtimeSession.ioScope }, SystemClock::elapsedRealtime)::sample,
        applyDecoderChoice = audioOffload::applyDecoderChoice,
        currentMoment = { engine.player.currentPlaybackMoment(SystemClock.elapsedRealtime()) },
        runAfterPositionUpdate = { action -> engine.player.runAfterPositionUpdate(action) },
        usbExclusive = { playerPreferences.output.usbExclusivePlaybackEnabled }
    )

    private fun createPlaybackMediaSourceFactory(
        app: Application,
        effectiveMaxCacheSize: Long?
    ): MediaSource.Factory {
        val okHttpClient = repositories().sharedOkHttpClient.newBuilder()
            .logHttpDiagnostics("playback")
            .addNetworkInterceptor(PlaybackRouteDiagnostics)
            .build()
        val upstreamFactory: HttpDataSource.Factory = OkHttpDataSource.Factory(okHttpClient)
        val conditionalFactory = ConditionalHttpDataSourceFactory(
            upstreamFactory,
            repositories().biliCookieRepo,
            repositories().youtubeAuthRepo,
            trafficStatsRepository = repositories().trafficStatsRepo
        )
        engine.attachConditionalHttpFactory(conditionalFactory)

        val finalDataSourceFactory = createCachedPlaybackDataSourceFactory(
            app,
            effectiveMaxCacheSize,
            conditionalFactory
        )

        val extractorsFactory = PlaybackExtractorsFactory()
        fun mediaSources(data: DataSource.Factory) = OwnedMediaSourceFactory(data) { dataSources ->
            DefaultMediaSourceFactory(dataSources, extractorsFactory).setLoadErrorHandlingPolicy(ServerMediaLoadErrorPolicy())
        }
        return RadioMediaSourceFactory(
            cached = mediaSources(finalDataSourceFactory),
            live = mediaSources(DefaultDataSource.Factory(app, conditionalFactory))
        )
    }

    private fun buildPlaybackPlayer(
        app: Application,
        mediaSourceFactory: MediaSource.Factory,
        routeMonitor: AudioOutputRouteMonitor,
        selector: OffloadTrackSelector
    ): ExoPlayer {
        // USB 独占优先保留解码器的原生整数 PCM, 别在进入 native USB 前强行改成 float
        val enableFloatOutput = shouldEnableFloatPlaybackOutput(
            runtimeSession.playbackSoundOwner.highResolutionEnabled,
            playerPreferences.output.usbExclusivePlaybackEnabled
        )
        val renderersFactory = ReactiveRenderersFactory(app, routeMonitor::onTrackPlayback)
            .setSystemAudioOffload(engine.systemAudioOffload)
            .setDecoderStarvation {
                engine.decoderStarvationFallbackActive && !playerPreferences.output.usbExclusivePlaybackEnabled
            }
            .setEnableAudioFloatOutput(enableFloatOutput)
            // 硬解初始化失败时允许 Media3 尝试低优先级的兼容解码器
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        return ExoPlayer.Builder(app, renderersFactory)
            .setTrackSelector(selector)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(buildAudioLoadControl())
            // 纯音频播放按 AudioTrack 缓冲余量休眠，息屏时不再每 10 ms 唤醒一次播放线程
            .experimentalSetDynamicSchedulingEnabled(true)
            .build()
    }

    private fun attachPlaybackAudioOutput(routeMonitor: AudioOutputRouteMonitor) {
        runtimeSession.playbackTransportOwner.applyInitialWakeMode()
        runtimeSession.playbackSoundOwner.attachPlayer(engine.player)
        runtimeSession.playbackSoundOwner.applyConfig(runtimeSession.playbackSoundOwner.config, persist = false)
        runtimeSession.startAudioOutputRouteMonitor(routeMonitor)
        runtimeSession.mainScope.launch {
            UsbExclusiveSessionController.state.map { state ->
                if (state.opened && state.source == "player_pcm") {
                    // 独占会话在产品名缺失时用总线路径展示设备；路径会在重连后变化。
                    val name = state.selectedDeviceName?.takeUnless { it.startsWith("/dev/") }
                    AudioEffectsOutput.fromProductName(AudioOutputRoute.USB, name)
                } else null
            }.distinctUntilChanged().collect(routeMonitor::onNativeOutputChanged)
        }
        runtimeSession.playbackTransportOwner.applyAudioFocusPolicy()
        runtimeSession.usbPlaybackRouteOwner.applyPolicy()
    }

    private fun attachSystemMixedPlaybackGuard(app: Application) {
        val guard = SystemMixedPlaybackGuard(app, PlayerManagerSystemMixedPlaybackPort)
        engine.player.addListener(guard)
        runtimeSession.startSystemMixedPlaybackGuard(guard)
    }

    private fun createCachedPlaybackDataSourceFactory(
        app: Application,
        maxCacheSize: Long?,
        upstream: ConditionalHttpDataSourceFactory
    ): DataSource.Factory {
        val storage = PlaybackMediaCacheStorage(app.filesDir, app.cacheDir)
        val owner = engine.installPlaybackMediaCacheOwner(storage, StandaloneDatabaseProvider(app), maxCacheSize, runtimeSession.ioScope)
        val cacheDsFactory = owner.createDataSourceFactory(
            upstream,
            CacheReadTrafficDataSource.Factory(repositories().trafficStatsRepo),
            PlaybackCacheKeyFactory
        )
        return DefaultDataSource.Factory(app, cacheDsFactory)
    }
}

internal fun shouldEnableFloatPlaybackOutput(highResolutionOutput: Boolean, usbExclusive: Boolean): Boolean =
    highResolutionOutput && !usbExclusive

internal interface PlaybackEngineFactoryPort {
    fun createPlaybackPlayerListener(): PlaybackPlayerListener
    fun onStorageVolumeEvent(event: StorageVolumeEvent)
    suspend fun followPlayingSongVolume()
}
