package moe.ouom.neriplayer.lyrics.lyricon

import android.content.Context
import android.os.SystemClock
import androidx.annotation.DrawableRes
import io.github.proify.lyricon.provider.LyriconFactory
import io.github.proify.lyricon.provider.LyriconProvider
import io.github.proify.lyricon.provider.ProviderLogo
import io.github.proify.lyricon.lyric.model.LyricWord
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song
import io.github.proify.lyricon.provider.service.addConnectionListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.parser.matchTranslationsToLineIndices
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.common.logging.NPLogger
import kotlin.time.Duration.Companion.milliseconds

internal class LyriconController(
    private var provider: LyriconProvider? = null,
    private val superLyric: SuperLyricOutput = SuperLyricOutput(),
) {
    @Volatile
    private var enabled: Boolean = false
    private var feedScope: CoroutineScope? = null
    private var feedJob: Job? = null
    @Volatile
    private var positionAnchor: LyriconPositionAnchor? = null
    @Volatile
    private var feedRunning: Boolean = false
    @Volatile
    private var songDurationMs: Long = 0L
    @Volatile
    private var playbackSpeed: Float = 1f
    @Volatile
    private var effectiveLyricOffsetMs: Long = 0L
    @Volatile
    private var screenInteractive: Boolean = true
    @Volatile
    private var playbackActive: Boolean = false

    /** [logoRes] 是状态栏歌词用的单色图标，只在创建时读取，换图标后要等下次创建才更新 */
    fun initialize(context: Context, @DrawableRes logoRes: Int) {
        if (provider != null) return
        try {
            provider = LyriconFactory.createProvider(
                context = context.applicationContext,
                // Lyricon 的状态栏歌词会优先使用 ProviderLogo。
                // 使用与前台通知相同的纯白透明图标，便于中心服务按状态栏颜色统一着色。
                logo = ProviderLogo.fromDrawable(context.applicationContext, logoRes)
            )
            provider?.register()

            provider?.service?.addConnectionListener {
                onConnected { NPLogger.d("LyriconManager", "Connected") }
                onReconnected { NPLogger.d("LyriconManager", "Reconnected") }
                onDisconnected { NPLogger.d("LyriconManager", "Disconnected") }
                onConnectTimeout { NPLogger.d("LyriconManager", "ConnectTimeout") }
            }
            NPLogger.i("LyriconManager", "Lyric output registered")

        } catch (e: Exception) {
            NPLogger.e("LyriconManager", "Failed to initialize LyriconProvider", e)
        }
    }

    fun setEnabled(isEnabled: Boolean) {
        NPLogger.d("LyriconManager", "Lyric output enabled: $enabled -> $isEnabled, providerReady=${provider != null}")
        enabled = isEnabled
        // 启用时不用做什么，真正播放时由 setPlaybackState(true) 启动 feed
        if (!isEnabled) release()
    }

    fun isInitialized(): Boolean = provider != null

    fun release() {
        // 先关再撤：后台可能正在准备歌词，撤完才提交就没有人再撤它了
        enabled = false
        stopFeedLoop()
        cancelFeedScope()
        clearPositionAnchor()
        songDurationMs = 0L
        effectiveLyricOffsetMs = 0L
        superLyric.release()
        runCatching { provider?.player?.setPlaybackState(false) }
        runCatching { provider?.unregister() }
        runCatching { provider?.destroy() }
        provider = null
    }

    fun setPlaybackState(isPlaying: Boolean) {
        if (!enabled && isPlaying) return
        playbackActive = isPlaying
        try {
            provider?.player?.setPlaybackState(isPlaying)
            // provider 初始化失败时没有接收方，空转的 200ms 循环只会持续唤醒主线程
            if (isPlaying && provider != null && screenInteractive) {
                startFeedLoop()
            } else {
                stopFeedLoop()
            }
        } catch (e: Exception) {
            NPLogger.e("LyriconManager", "setPlaybackState failed", e)
        }
    }

    fun setPosition(positionMs: Long) {
        if (!enabled) return
        try {
            // 锚点用真实媒体进度
            val mediaPositionMs = mediaLyriconPositionMs(
                positionMs = positionMs,
                durationMs = songDurationMs,
            )
            updatePositionAnchor(mediaPositionMs)
            // 显示层加 lead，补偿词幕延迟
            val displayPositionMs = displayLyriconPositionMs(
                mediaPositionMs = mediaPositionMs,
                durationMs = songDurationMs,
                lyricOffsetMs = effectiveLyricOffsetMs,
            )
            if (screenInteractive) {
                runCatching { provider?.player?.setPosition(displayPositionMs) }
            }
            superLyric.updatePosition(displayPositionMs)
        } catch (e: Exception) {
            // NPLogger.e("LyriconManager", "setPosition failed", e)
        }
    }

    /**
     * 熄屏时状态栏歌词不可见，停掉 200 ms 的跨进程位置推送，只保留锚点；
     * 亮屏后立刻按锚点重推一次再恢复节奏
     */
    fun setScreenInteractive(interactive: Boolean) {
        if (screenInteractive == interactive) return
        screenInteractive = interactive
        if (!interactive) {
            stopFeedLoop()
            return
        }
        if (playbackActive && enabled && provider != null) {
            startFeedLoop()
        }
    }

    fun updatePlaybackProgress(positionMs: Long, durationMs: Long, speed: Float) {
        setPlaybackSpeed(speed)
        setPosition(mediaLyriconPositionMs(positionMs = positionMs, durationMs = durationMs))
    }

    fun setPlaybackSpeed(speed: Float) {
        val normalized = normalizeLyriconPlaybackSpeed(speed)
        if (normalized == playbackSpeed) return
        playbackSpeed = normalized
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        positionAnchor = rebaseLyriconPositionAnchor(
            anchor = positionAnchor,
            newSpeed = normalized,
            nowElapsedRealtimeNanos = nowNanos,
            durationMs = songDurationMs,
        ) ?: return
        // 改速后立刻对齐，显示层仍带 lead
        val mediaSynced = resolveLyriconFeedPosition(positionAnchor, nowNanos) ?: return
        val displaySynced = displayLyriconPositionMs(
            mediaPositionMs = mediaSynced,
            durationMs = songDurationMs,
            lyricOffsetMs = effectiveLyricOffsetMs,
        )
        runCatching { provider?.player?.setPosition(displaySynced) }
    }

    fun setLyricOffset(lyricOffsetMs: Long) {
        effectiveLyricOffsetMs = lyricOffsetMs
        superLyric.setLyricOffset(lyricOffsetMs)
    }

    fun updateSong(
        song: SongItem?,
        lyrics: List<LyricEntry>?,
        translatedLyrics: List<LyricEntry>?,
        lyricOffsetMs: Long = 0L,
    ) {
        if (!enabled) return
        if (song == null) return superLyric.release()
        try {
            effectiveLyricOffsetMs = lyricOffsetMs
            val translationMatchesByIndex = if (lyrics.isNullOrEmpty()) {
                emptyMap()
            } else {
                matchTranslationsToLineIndices(
                    lines = lyrics,
                    translations = translatedLyrics.orEmpty().filter { it.text.isNotBlank() }
                )
            }
            // 和 release 用同一把锁，要么赶在撤下之前，要么看到已经关了
            synchronized(superLyric) {
                if (!enabled) return
                superLyric.updateSong(song, lyrics, translationMatchesByIndex, lyricOffsetMs)
            }
            songDurationMs = song.durationMs.coerceAtLeast(0L)
            positionAnchor = positionAnchor?.copy(durationMs = songDurationMs)
            val lyriconLyrics = lyrics?.mapIndexed { index, entry ->
                val words = entry.words?.let {
                    entry.timedWords().map { word -> LyricWord(text = word.text, begin = word.startTimeMs, end = word.endTimeMs) }
                }

                RichLyricLine(
                    begin = entry.startTimeMs,
                    end = entry.endTimeMs,
                    text = entry.text,
                    words = words,
                    translation = translationMatchesByIndex[index]?.text
                )
            } ?: emptyList()

            val lyriconSong = Song(
                id = song.id.toString(),
                name = song.name,
                artist = song.artist,
                duration = song.durationMs,
                lyrics = lyriconLyrics
            )

            NPLogger.d("LyriconManager", "Lyric output song: id=${song.id}, lines=${lyriconLyrics.size}, " +
                "translated=${translationMatchesByIndex.size}, offsetMs=$lyricOffsetMs")

            // 先同步显示选项，避免接收方按占位歌词或上一首的设置处理本次歌词
            provider?.player?.setDisplayTranslation(translatedLyrics?.isNotEmpty() == true)
            provider?.player?.setSong(lyriconSong)

        } catch (e: Exception) {
            NPLogger.e("LyriconManager", "updateSong failed", e)
        }
    }

    private fun updatePositionAnchor(positionMs: Long) {
        positionAnchor = LyriconPositionAnchor(
            positionMs = positionMs.coerceAtLeast(0L),
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos(),
            durationMs = songDurationMs,
            playbackSpeed = playbackSpeed,
        )
    }

    private fun clearPositionAnchor() {
        positionAnchor = null
    }

    private fun startFeedLoop() {
        if (feedJob?.isActive == true) {
            feedRunning = true
            return
        }
        val scope = feedScope
            ?: CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { feedScope = it }
        feedRunning = true
        feedJob = scope.launch {
            try {
                while (isActive) {
                    // 重新启用或重新初始化后会由 setPlaybackState 再次启动
                    val activeProvider = provider ?: return@launch
                    if (!enabled) return@launch
                    val mediaPositionMs = resolveLyriconFeedPosition(
                        anchor = positionAnchor,
                        nowElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos(),
                    )
                    if (mediaPositionMs != null) {
                        val displayPositionMs = displayLyriconPositionMs(
                            mediaPositionMs = mediaPositionMs,
                            durationMs = songDurationMs,
                            lyricOffsetMs = effectiveLyricOffsetMs,
                        )
                        runCatching { activeProvider.player.setPosition(displayPositionMs) }
                    }
                    delay(LYRICON_FEED_INTERVAL_MS.milliseconds)
                }
            } finally {
                feedRunning = false
            }
        }
    }

    private fun stopFeedLoop() {
        feedJob?.cancel()
        feedJob = null
        feedRunning = false
        // 保留锚点，避免暂停/seek/恢复时跳到曲末
    }

    private fun cancelFeedScope() {
        feedScope?.cancel()
        feedScope = null
    }
}
