package moe.ouom.neriplayer.core.player.lyrics.output

import android.graphics.Bitmap
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.isBluetoothOutputType
import moe.ouom.neriplayer.core.player.lan.LanSharedPresentationStore
import moe.ouom.neriplayer.core.player.lan.restoreLanLyricLine
import moe.ouom.neriplayer.core.player.lyrics.LyricSourceDefaultOffsets
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContentSource
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.metadata.PreferredLyricSourceResult
import moe.ouom.neriplayer.core.player.metadata.externalLyricTimeMs
import moe.ouom.neriplayer.core.player.metadata.findExternalBluetoothLyricLine
import moe.ouom.neriplayer.core.player.metadata.findFloatingTranslatedLyricLine
import moe.ouom.neriplayer.core.player.metadata.lastStartedLyricIndex
import moe.ouom.neriplayer.core.player.metadata.msUntilNextExternalLyricLine
import moe.ouom.neriplayer.core.player.metadata.resolveExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_PROGRESS_INTERACTIVE_UPDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.player.policy.progress.resolveLyricBoundaryProgressIntervalMs
import moe.ouom.neriplayer.core.player.service.lyrics.LiveLyricNotificationBridge
import moe.ouom.neriplayer.core.player.service.lyrics.LiveUpdateFrame
import moe.ouom.neriplayer.core.player.service.lyrics.XiaomiSuperIslandLyricBridge
import moe.ouom.neriplayer.core.player.service.lyrics.coloros.ColorOsLyricRequest
import moe.ouom.neriplayer.core.player.service.lyrics.coloros.ColorOsLyricTimeline
import moe.ouom.neriplayer.core.player.service.lyrics.coloros.ColorOsLyricTimelineOwner
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.settings.XiaomiSuperIslandSettings
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics
import moe.ouom.neriplayer.lyrics.output.LyriconPlaybackOutput
import moe.ouom.neriplayer.lyrics.output.LyriconPreferences
import moe.ouom.neriplayer.lyrics.parser.matchTranslationsToLineIndices

/** 外部歌词输出读取的播放器状态、开关与歌词加载；每次调用都现读，作用域在重新初始化和测试里会被替换 */
internal interface ExternalLyricOutputPort {
    val ioScope: CoroutineScope
    val mainScope: CoroutineScope
    val isPlaying: StateFlow<Boolean>
    val playbackControlPlaying: StateFlow<Boolean>
    fun currentSong(): SongItem?
    fun playbackPositionMs(): Long
    fun requestProgressRefresh()
    fun playbackDurationMs(): Long
    fun playbackSpeed(): Float
    fun enginePlaybackSpeed(): Float
    fun currentAudioDeviceType(): Int?
    fun isBiliCcSubtitleLyricsActive(song: SongItem): Boolean

    val externalBluetoothLyricsEnabled: Boolean
    val externalBluetoothTranslationEnabled: Boolean
    val dynamicIslandLyricsEnabled: Boolean
    var colorOsLockscreenLyricsEnabled: Boolean
    var xiaomiSuperIslandLyricEnabled: Boolean
    var liveUpdateLyricEnabled: Boolean

    /** ColorOS、超级岛、实况通知三个开关一起关闭，顺序与写入方式由偏好 owner 决定 */
    fun disableLiveLyricSurfaces()
    val statusBarLyricsEnabled: Boolean
    val floatingLyricsEnabled: Boolean
    val floatingLyricsShowTranslation: Boolean
    val lyriconEnabled: Boolean
    val defaultLyricSource: LyricSourcePreference
    val lyricDefaultOffsets: LyricSourceDefaultOffsets

    fun colorOsLockscreenLyricsSetting(): Flow<Boolean>
    fun liveUpdateLyricSetting(): Flow<Boolean>
    fun xiaomiSuperIslandLyricSetting(): Flow<Boolean>
    fun xiaomiSuperIslandSettings(): Flow<XiaomiSuperIslandSettings>
    fun createXiaomiSuperIslandBridge(): XiaomiSuperIslandLyricBridge
    fun createLiveUpdateBridge(): LiveLyricNotificationBridge

    suspend fun preferredLyricSourceResult(
        song: SongItem,
        preference: LyricSourcePreference
    ): PreferredLyricSourceResult?
    suspend fun lyrics(song: SongItem, skipPreferredSource: Boolean): List<LyricEntry>
    suspend fun translatedLyrics(song: SongItem, skipPreferredSource: Boolean): List<LyricEntry>

    /** 服务器歌曲自动匹配到的在线歌词来源，用于套用该来源的默认偏移 */
    fun resolvedServerLyricSource(song: SongItem): LyricSourcePreference?

    /** 给逐行歌词补上逐字时间；没有开启或者对不上时返回 null，歌词没缓存完时会等 */
    suspend fun alignedLyrics(song: SongItem, lyrics: List<LyricEntry>, lyricOffsetMs: () -> Long): AlignedLyrics?

    /** 对齐认的是原文，换字形要放在对齐以后 */
    fun inReaderScript(lyrics: List<LyricEntry>): List<LyricEntry> = lyrics
}

/**
 * 当前歌曲在播放器之外的歌词输出：蓝牙/AVRCP 歌词行与载荷、悬浮歌词翻译、ColorOS 锁屏时间轴、
 * 小米超级岛、Live Update 与 Lyricon。歌词加载任务、请求号和发布出去的流都由这里持有。
 * [monitor] 是播放器释放流程也在用的锁，释放时清空歌词不会与正在进行的歌词同步交错。
 */
internal class ExternalLyricOutputOwner(
    private val port: ExternalLyricOutputPort,
    private val monitor: Any,
    private val lyricon: LyriconPlaybackOutput,
) {
    var lyricsLoadJob: Job? = null
        private set
    var translationLoadJob: Job? = null
        private set
    var superIslandBridge: XiaomiSuperIslandLyricBridge? = null
        private set
    var liveUpdateBridge: LiveLyricNotificationBridge? = null
        private set

    @Volatile
    var lyricsSongKey: String? = null
        private set
    @Volatile
    private var preferredLyricSource: LyricSourcePreference? = null
    /** 只有偏好来源请求真正命中时，翻译才走偏好来源；服务器回退的来源只用于偏移 */
    @Volatile
    private var lyricsFromPreferredResult = false
    @Volatile
    var lyrics: List<LyricEntry> = emptyList()
        private set
    @Volatile
    private var translatedLyrics: List<LyricEntry> = emptyList()
    /** 补过逐字时间的歌词，以及还没有跟着调整的翻译；两者谁先到都可以 */
    private var alignedLyrics: AlignedLyrics? = null
    private var loadedTranslations: List<LyricEntry> = emptyList()
    @Volatile
    private var translationMatchesByIndex: Map<Int, LyricEntry> = emptyMap()
    private val mutableLyricLine = MutableStateFlow<String?>(null)
    val lyricLine: StateFlow<String?> = mutableLyricLine
    private val mutableTranslatedLyricLine = MutableStateFlow<String?>(null)
    val translatedLyricLine: StateFlow<String?> = mutableTranslatedLyricLine
    private val floatingLyricsContentSource = FloatingLyricsContentSource()
    val floatingLyricsContent: StateFlow<FloatingLyricsContent> = floatingLyricsContentSource.content
    private val mutablePayload = MutableStateFlow(ExternalBluetoothLyricPayload())
    val payload: StateFlow<ExternalBluetoothLyricPayload> = mutablePayload
    val modLyricLines = ModLyricLineFeed()
    val colorOsLyricTimelineOwner = ColorOsLyricTimelineOwner()
    val colorOsLyricTimeline: StateFlow<ColorOsLyricTimeline?> = colorOsLyricTimelineOwner.timeline
    private var lyricRequest: ColorOsLyricRequest? = null
    private var translationRequestId = 0L

    fun syncLyrics(song: SongItem?): Unit = synchronized(monitor) {
        val currentSong = port.currentSong()
        if (currentSong != null && !currentSong.sameIdentityAs(song)) return@synchronized
        val request = colorOsLyricTimelineOwner.begin(song?.stableKey())
        lyricRequest = request
        translationRequestId++
        lyricsLoadJob?.cancel()
        lyricsLoadJob = null
        translationLoadJob?.cancel()
        translationLoadJob = null
        forgetLyrics()
        lyricsSongKey = song?.stableKey()
        clearLine()
        onLiveSurfaceSongChanged()

        if (!shouldProvideLyricLine() || song == null) {
            return@synchronized
        }

        val songKey = song.stableKey()
        lyricsLoadJob = port.ioScope.launch {
            val (loadedLyrics, preferredSource, fromPreferredResult) = loadLyrics(song)
            val sortedLyrics = loadedLyrics.sortedBy { it.startTimeMs }
            val shownLyrics = port.inReaderScript(sortedLyrics)
            currentCoroutineContext().ensureActive()
            NPLogger.d(
                "NERI-PlayerManager",
                "external lyrics loaded: id=${song.id}, song=${song.name}, lines=${sortedLyrics.size}, " +
                    "source=$preferredSource, fromPreferred=$fromPreferredResult"
            )

            synchronized(monitor) {
                if (!shouldProvideLyricLine() || !isStillShowing(song, request)) return@launch

                lyricsSongKey = songKey
                lyrics = shownLyrics
                preferredLyricSource = preferredSource
                lyricsFromPreferredResult = fromPreferredResult
                publishColorOsLyricTimeline(song)
                updateLine(port.playbackPositionMs())
                if (isRealtimeCadenceActive()) port.requestProgressRefresh()
                if (shouldProvideTranslatedLyricLine()) {
                    startTranslationLoad(song, songKey)
                }
            }
            showAlignedLyrics(song, sortedLyrics, request)
        }
    }

    /** 加载期间没有换歌，也没有重新加载过歌词 */
    private fun isStillShowing(song: SongItem, request: ColorOsLyricRequest): Boolean =
        port.currentSong()?.sameIdentityAs(song) == true && colorOsLyricTimelineOwner.isCurrent(request)

    /** 逐行歌词先照常显示，逐字时间算好以后再换上 */
    private suspend fun showAlignedLyrics(song: SongItem, plain: List<LyricEntry>, request: ColorOsLyricRequest) {
        val aligned = port.alignedLyrics(song, plain) {
            // 等待期间用户可能调过偏移
            lyricOffsetMs(port.currentSong()?.takeIf { it.sameIdentityAs(song) } ?: song)
        } ?: return
        val shownLyrics = port.inReaderScript(aligned.lyrics)
        currentCoroutineContext().ensureActive()
        synchronized(monitor) {
            if (!isStillShowing(song, request)) return
            alignedLyrics = aligned
            lyrics = shownLyrics
            showTranslations(loadedTranslations)
            publishColorOsLyricTimeline(song)
            updateLine(port.playbackPositionMs())
            if (isRealtimeCadenceActive()) port.requestProgressRefresh()
        }
    }

    private fun showTranslations(loaded: List<LyricEntry>) {
        loadedTranslations = loaded
        val shown = alignedLyrics?.follow(loaded) ?: loaded
        translatedLyrics = shown
        translationMatchesByIndex = matchTranslationsToLineIndices(
            lines = lyrics,
            translations = shown.filter { it.text.isNotBlank() }
        )
    }

    fun syncTranslatedLyrics(song: SongItem?): Unit = synchronized(monitor) {
        val currentSong = port.currentSong()
        if (currentSong != null && !currentSong.sameIdentityAs(song)) return@synchronized
        translationRequestId++
        translationLoadJob?.cancel()
        translationLoadJob = null
        if (!shouldProvideTranslatedLyricLine()) {
            clearFloatingTranslatedLyricLine()
            song?.let { publishColorOsLyricTimeline(it) }
            updateLine(port.playbackPositionMs())
            return@synchronized
        }
        reloadTranslatedLyrics(song)
    }

    /** 翻译输出开启时：歌词已属于这首歌就只重载翻译，否则连同歌词一起重新加载 */
    private fun reloadTranslatedLyrics(song: SongItem?) {
        if (!shouldProvideLyricLine() || song == null) {
            clearLine()
            return
        }

        val songKey = song.stableKey()
        if (lyricsSongKey != songKey || lyrics.isEmpty()) {
            syncLyrics(song)
            return
        }

        startTranslationLoad(song, songKey)
    }

    private fun startTranslationLoad(song: SongItem, songKey: String) {
        translationLoadJob?.cancel()
        val requestId = ++translationRequestId
        val request = lyricRequest
        val skipPreferredSource = !lyricsFromPreferredResult
        translationLoadJob = port.ioScope.launch {
            val translations = port.inReaderScript(
                loadTranslatedLyrics(song, skipPreferredSource = skipPreferredSource).sortedBy { it.startTimeMs }
            )
            currentCoroutineContext().ensureActive()
            NPLogger.d("NERI-PlayerManager", "external translated lyrics loaded: id=${song.id}, lines=${translations.size}")

            synchronized(monitor) {
                val currentSong = port.currentSong()
                if (
                    !shouldProvideTranslatedLyricLine() ||
                    currentSong?.sameIdentityAs(song) != true ||
                    lyricsSongKey != songKey ||
                    translationRequestId != requestId ||
                    request == null || !colorOsLyricTimelineOwner.isCurrent(request)
                ) return@launch

                showTranslations(translations)
                publishColorOsLyricTimeline(song)
                updateLine(port.playbackPositionMs())
            }
        }
    }

    private suspend fun loadLyrics(song: SongItem): Triple<List<LyricEntry>, LyricSourcePreference?, Boolean> {
        LanSharedPresentationStore.forSong(song)?.let {
            return Triple(it.lyrics.map(::restoreLanLyricLine), null, false)
        }
        return try {
            val preferred = port.preferredLyricSourceResult(song, port.defaultLyricSource)
            if (preferred != null) return Triple(preferred.lyrics, preferred.source, true)
            val lyrics = port.lyrics(song, skipPreferredSource = true)
            Triple(lyrics, port.resolvedServerLyricSource(song), false)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                "NERI-PlayerManager",
                "external lyrics load failed: song=${song.name}/${song.id}",
                error
            )
            Triple(emptyList(), null, false)
        }
    }

    private suspend fun loadTranslatedLyrics(
        song: SongItem,
        skipPreferredSource: Boolean
    ): List<LyricEntry> {
        return try {
            port.translatedLyrics(song, skipPreferredSource)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                "NERI-PlayerManager",
                "external translated lyrics load failed: song=${song.name}/${song.id}",
                error
            )
            emptyList()
        }
    }

    private fun lyricOffsetMs(song: SongItem): Long = port.lyricDefaultOffsets.effectiveFor(
        song, preferredLyricSource, isBiliCcSubtitleLyrics = port.isBiliCcSubtitleLyricsActive(song)
    )

    /** 当前歌曲外部歌词的下一行距离；歌词不属于当前歌曲时返回 null */
    fun msUntilNextLine(positionMs: Long): Long? {
        val song = port.currentSong() ?: return null
        if (lyricsSongKey != song.stableKey()) return null
        return msUntilNextExternalLyricLine(lyrics, positionMs, lyricOffsetMs(song))
    }

    /** 只有外部歌词需要进度时的下一次刷新间隔；读不到位置时保持交互间隔 */
    fun lyricBoundaryProgressIntervalMs(positionMs: Long?): Long {
        positionMs ?: return PLAYBACK_PROGRESS_INTERACTIVE_UPDATE_INTERVAL_MS
        return resolveLyricBoundaryProgressIntervalMs(
            msUntilNextLine = msUntilNextLine(positionMs),
            playbackSpeed = port.enginePlaybackSpeed()
        )
    }

    fun updateLine(positionMs: Long, fromSeek: Boolean = false): Unit = synchronized(monitor) {
        if (!shouldProvideLyricLine()) {
            clearLine()
            return@synchronized
        }

        val song = port.currentSong()
        val songKey = lyricsSongKey
        if (song == null || songKey == null || songKey != song.stableKey()) {
            clearLine()
            return@synchronized
        }

        val lyricOffsetMs = lyricOffsetMs(song)
        colorOsLyricTimelineOwner.updateOffset(lyricOffsetMs)
        if (port.floatingLyricsEnabled) {
            floatingLyricsContentSource.update(
                songKey = songKey,
                lyrics = lyrics,
                translations = translationMatchesByIndex,
                positionMs = positionMs,
                offsetMs = lyricOffsetMs,
                fromSeek = fromSeek
            )
        } else {
            floatingLyricsContentSource.clear()
        }
        modLyricLines.update(songKey, lyrics, translationMatchesByIndex, positionMs, lyricOffsetMs, port.playbackSpeed())

        val line = findExternalBluetoothLyricLine(
            lyrics = lyrics,
            positionMs = positionMs,
            lyricOffsetMs = lyricOffsetMs
        )
        val translatedLine = findFloatingTranslatedLyricLine(
            lyrics = lyrics,
            translations = translatedLyrics,
            positionMs = positionMs,
            lyricOffsetMs = lyricOffsetMs,
            translationMatchesByIndex = translationMatchesByIndex
        )
        publishLines(line, translatedLine)
        publishLiveSurfaces(song, positionMs, lyricOffsetMs)
    }

    private fun publishLines(line: String?, translatedLine: String?) {
        if (mutableLyricLine.value != line) {
            mutableLyricLine.value = line
        }
        if (mutableTranslatedLyricLine.value != translatedLine) {
            mutableTranslatedLyricLine.value = translatedLine
        }
        val payload = resolveExternalBluetoothLyricPayload(
            lyricEnabled = port.externalBluetoothLyricsEnabled || port.dynamicIslandLyricsEnabled,
            translationEnabled = port.externalBluetoothTranslationEnabled ||
                port.dynamicIslandLyricsEnabled,
            lyricLine = line,
            translationLine = translatedLine
        )
        if (mutablePayload.value != payload) {
            mutablePayload.value = payload
        }
    }

    fun clearLine(): Unit = synchronized(monitor) {
        colorOsLyricTimelineOwner.clear()
        floatingLyricsContentSource.clear()
        modLyricLines.clear()
        if (mutableLyricLine.value != null) {
            mutableLyricLine.value = null
        }
        clearFloatingTranslatedLyricLine()
        if (mutablePayload.value != ExternalBluetoothLyricPayload()) {
            mutablePayload.value = ExternalBluetoothLyricPayload()
        }
        clearLiveUpdateLyric()
    }

    private fun clearFloatingTranslatedLyricLine() {
        forgetTranslations()
        if (mutableTranslatedLyricLine.value != null) {
            mutableTranslatedLyricLine.value = null
        }
    }

    private fun shouldProvideLyricLine(): Boolean =
        hasBluetoothLyricPayload() || hasOnDeviceLineOutput() || port.colorOsLockscreenLyricsEnabled

    /** 模组开始或不再需要逐行歌词。开始时可能还没有加载过，要重新来一遍 */
    fun provideLinesToMods(wanted: Boolean) {
        if (modLyricLines.wanted == wanted) return
        modLyricLines.wanted = wanted
        syncLyrics(port.currentSong())
    }

    private fun shouldProvideTranslatedLyricLine(): Boolean {
        return modLyricLines.wanted || shouldProvideExternalTranslatedLyricLine(
            externalBluetoothTranslationEnabled = port.externalBluetoothTranslationEnabled,
            floatingLyricsEnabled = port.floatingLyricsEnabled,
            floatingLyricsShowTranslation = port.floatingLyricsShowTranslation,
            dynamicIslandLyricsEnabled = port.dynamicIslandLyricsEnabled,
            xiaomiSuperIslandLyricEnabled = port.xiaomiSuperIslandLyricEnabled,
            liveUpdateLyricEnabled = port.liveUpdateLyricEnabled,
            colorOsLockscreenLyricsEnabled = port.colorOsLockscreenLyricsEnabled,
        )
    }

    private fun publishColorOsLyricTimeline(song: SongItem) {
        if (!port.colorOsLockscreenLyricsEnabled || lyricsSongKey != song.stableKey()) return
        val request = lyricRequest ?: return
        colorOsLyricTimelineOwner.publish(
            request, lyrics, translatedLyrics, lyricOffsetMs(song),
        )
    }

    fun isRealtimeCadenceActive(): Boolean {
        if (lyrics.isEmpty()) return false
        return hasOnDeviceLineOutput() || (hasBluetoothLyricPayload() && hasBluetoothOutputDevice())
    }

    private fun hasBluetoothOutputDevice(): Boolean {
        val deviceType = port.currentAudioDeviceType()
        return deviceType != null && isBluetoothOutputType(deviceType)
    }

    private fun hasBluetoothLyricPayload(): Boolean =
        port.externalBluetoothLyricsEnabled || port.externalBluetoothTranslationEnabled

    private fun hasOnDeviceLineOutput(): Boolean =
        port.floatingLyricsEnabled || port.statusBarLyricsEnabled || port.dynamicIslandLyricsEnabled ||
            port.xiaomiSuperIslandLyricEnabled || port.liveUpdateLyricEnabled || modLyricLines.wanted

    // 释放期间取消任务与清空歌词必须共用歌词同步的监视器
    fun withReleaseMonitor(action: () -> Unit) = synchronized(monitor, action)

    /** 播放器释放时丢弃已加载的歌词与进行中的加载；调用方同时持有 [monitor] 完成整段释放 */
    fun discardLyricsForRelease(): Unit = synchronized(monitor) {
        cancelLyriconUpdate()
        lyricsLoadJob?.cancel()
        lyricsLoadJob = null
        translationLoadJob?.cancel()
        translationLoadJob = null
        forgetLyrics()
        lyricsSongKey = null
    }

    private fun forgetLyrics() {
        lyrics = emptyList()
        alignedLyrics = null
        preferredLyricSource = null
        lyricsFromPreferredResult = false
        forgetTranslations()
    }

    private fun forgetTranslations() {
        loadedTranslations = emptyList()
        translatedLyrics = emptyList()
        translationMatchesByIndex = emptyMap()
    }

    /** 厂商歌词输出随播放器会话初始化和释放，避免保留已取消的协程作用域及上首歌词 */
    fun attachLiveSurfaces() {
        port.disableLiveLyricSurfaces()
        val superIsland = port.createXiaomiSuperIslandBridge()
        val liveUpdate = port.createLiveUpdateBridge()
        superIslandBridge = superIsland
        liveUpdateBridge = liveUpdate
        observeLiveSurfaceSettings(superIsland, liveUpdate)
        observeLiveSurfacePlayback(superIsland)
    }

    private fun observeLiveSurfaceSettings(
        superIsland: XiaomiSuperIslandLyricBridge,
        liveUpdate: LiveLyricNotificationBridge
    ) {
        port.ioScope.launch {
            port.colorOsLockscreenLyricsSetting().collect { enabled ->
                port.colorOsLockscreenLyricsEnabled = enabled
                syncLyrics(port.currentSong())
            }
        }
        port.ioScope.launch {
            port.liveUpdateLyricSetting().collect { enabled ->
                port.liveUpdateLyricEnabled = enabled
                liveUpdate.setEnabled(enabled)
                syncLyrics(port.currentSong())
            }
        }
        port.ioScope.launch {
            port.xiaomiSuperIslandLyricSetting().collect { enabled ->
                port.xiaomiSuperIslandLyricEnabled = enabled
                superIsland.setEnabled(enabled)
                syncLyrics(port.currentSong())
            }
        }
        port.ioScope.launch {
            port.xiaomiSuperIslandSettings().collect(superIsland::setSettings)
        }
    }

    private fun observeLiveSurfacePlayback(superIsland: XiaomiSuperIslandLyricBridge) {
        port.mainScope.launch {
            port.isPlaying.collect { isPlaying ->
                if (!port.xiaomiSuperIslandLyricEnabled) return@collect
                if (isPlaying) {
                    updateLine(port.playbackPositionMs())
                } else {
                    superIsland.onPlaybackPaused()
                }
            }
        }
        port.mainScope.launch {
            // 缓冲与切歌时引擎会短暂停止，按播放意图判断才不会闪出暂停态
            combine(port.isPlaying, port.playbackControlPlaying) { engine, control -> engine || control }
                .distinctUntilChanged()
                .collect { playing ->
                    if (!port.liveUpdateLyricEnabled) return@collect
                    if (playing) {
                        updateLine(port.playbackPositionMs())
                    } else {
                        // 暂停态只更新已显示的 Live Update，由桥接层保留一段时间后收起
                        publishLiveUpdateNowPlaying()
                    }
                }
        }
    }

    private fun isLiveUpdatePlaying(): Boolean =
        port.isPlaying.value || port.playbackControlPlaying.value

    fun releaseLiveSurfaces() {
        colorOsLyricTimelineOwner.begin(null)
        lyricRequest = null
        translationRequestId++
        port.disableLiveLyricSurfaces()
        superIslandBridge?.destroy()
        superIslandBridge = null
        liveUpdateBridge?.setEnabled(false)
        liveUpdateBridge = null
    }

    private fun onLiveSurfaceSongChanged() {
        if (port.xiaomiSuperIslandLyricEnabled) {
            superIslandBridge?.clear(preserveAggressiveIsolation = port.isPlaying.value)
        }
    }

    fun publishLiveSurfaces(
        song: SongItem,
        positionMs: Long,
        lyricOffsetMs: Long
    ) {
        val superIsland = activeSuperIslandBridge()
        val liveUpdateActive = isLiveUpdateActive()
        // 暂停中拖动进度也要更新还在保留期内的卡片；桥接层不会因暂停帧新建通知
        if (port.liveUpdateLyricEnabled && !liveUpdateActive) publishLiveUpdateNowPlaying(song, positionMs)
        if (superIsland == null && !liveUpdateActive) return
        // 与歌词页、蓝牙歌词一致：偏移为正表示歌词提前显示
        val lyricPositionMs = externalLyricTimeMs(positionMs, lyricOffsetMs)
        val lyricIndex = lastStartedLyricIndex(lyrics, lyricPositionMs)
        val currentEntry = lyrics.getOrNull(lyricIndex)
        if (currentEntry == null) {
            clearLiveSurfaceLyric(superIsland, liveUpdateActive, song, positionMs)
            return
        }
        sendLiveSurfaceLyric(superIsland, liveUpdateActive, song, positionMs, lyricIndex, currentEntry)
    }

    private fun activeSuperIslandBridge(): XiaomiSuperIslandLyricBridge? =
        superIslandBridge.takeIf { port.xiaomiSuperIslandLyricEnabled && port.isPlaying.value }

    private fun isLiveUpdateActive(): Boolean = port.liveUpdateLyricEnabled && isLiveUpdatePlaying()

    private fun clearLiveSurfaceLyric(
        superIsland: XiaomiSuperIslandLyricBridge?,
        liveUpdateActive: Boolean,
        song: SongItem,
        positionMs: Long
    ) {
        superIsland?.clear()
        // 前奏、间奏或无歌词时仍保留正在播放信息，不让 Live Update 反复消失再出现
        if (liveUpdateActive) publishLiveUpdateNowPlaying(song, positionMs)
    }

    private fun sendLiveSurfaceLyric(
        superIsland: XiaomiSuperIslandLyricBridge?,
        liveUpdateActive: Boolean,
        song: SongItem,
        positionMs: Long,
        lyricIndex: Int,
        currentEntry: LyricEntry
    ) {
        val translation = translationMatchesByIndex[lyricIndex]
        superIsland?.sendLyric(
            song = song,
            line = currentEntry,
            translation = translation,
            positionMs = positionMs,
            durationMs = liveSurfaceDurationMs(song)
        )
        if (liveUpdateActive) {
            publishLiveUpdateNowPlaying(
                song = song,
                positionMs = positionMs,
                lyric = currentEntry.text,
                translation = translation?.text ?: currentEntry.translation
            )
        }
    }

    /** 歌词被清空（切歌、加载中、歌词不可用）时退回歌曲信息；没有当前歌曲才真正收起 */
    fun clearLiveUpdateLyric() {
        publishLiveUpdateNowPlaying()
    }

    fun publishLiveUpdateNowPlaying(
        song: SongItem? = port.currentSong(),
        positionMs: Long = port.playbackPositionMs(),
        lyric: String? = null,
        translation: String? = null,
    ) {
        val bridge = liveUpdateBridge.takeIf { port.liveUpdateLyricEnabled } ?: return
        if (song == null) {
            bridge.clear()
            return
        }
        bridge.publish(
            LiveUpdateFrame(
                songKey = song.stableKey(),
                songTitle = song.displayName(),
                artist = song.displayArtist(),
                lyric = lyric,
                translation = translation,
                playing = isLiveUpdatePlaying(),
                advancing = port.isPlaying.value,
                positionMs = positionMs,
                durationMs = liveSurfaceDurationMs(song),
                playbackSpeed = port.playbackSpeed(),
            )
        )
    }

    /**
     * 封面由播放服务的封面管线解析后转交，本地、下载和远程歌曲共用同一来源。
     * 关闭期间也转交：封面只在切歌或播放状态变化时送达，开启后才能立即带上当前封面。
     */
    fun updateLiveUpdateArtwork(song: SongItem?, artwork: Bitmap?, coverSource: String?) {
        val bridge = liveUpdateBridge ?: return
        song ?: return
        bridge.setArtwork(song.stableKey(), artwork, coverSource)
    }

    private fun liveSurfaceDurationMs(song: SongItem): Long =
        port.playbackDurationMs().takeIf { it > 0L } ?: song.durationMs

    fun publishLyriconSong(song: SongItem?) {
        lyricon.publishSong(song)
    }

    fun syncLyriconSong(
        song: SongItem?,
        lyricOffsetOverrideMs: Long? = null,
    ) {
        lyricon.syncSong(port.ioScope, song, lyriconPreferences(), lyricOffsetOverrideMs)
    }

    fun cancelLyriconUpdate() {
        lyricon.cancel()
    }

    fun hasPendingLyriconUpdate(): Boolean {
        return lyricon.hasPendingUpdate()
    }

    fun updateLyriconLyricOffset(song: SongItem? = port.currentSong()) {
        lyricon.updateOffset(song, lyriconPreferences(), port.playbackPositionMs())
    }

    private fun lyriconPreferences(): LyriconPreferences {
        val offsets = port.lyricDefaultOffsets
        return LyriconPreferences(
            enabled = port.lyriconEnabled,
            preferredSource = port.defaultLyricSource,
            cloudMusicOffsetMs = offsets.cloudMusicMs,
            qqMusicOffsetMs = offsets.qqMusicMs,
            kugouOffsetMs = offsets.kugouMs,
            lrcLibOffsetMs = offsets.lrclibMs,
            amllTtmlOffsetMs = offsets.amllTtmlMs,
            biliCcSubtitleOffsetMs = offsets.biliCcSubtitleMs,
        )
    }

    @VisibleForTesting
    fun replaceLoadedLyricsForTest(songKey: String?, lyrics: List<LyricEntry>) = synchronized(monitor) {
        lyricsSongKey = songKey
        this.lyrics = lyrics
    }

    @VisibleForTesting
    fun replacePublishedLinesForTest(
        line: String? = lyricLine.value,
        translatedLine: String? = translatedLyricLine.value,
        payload: ExternalBluetoothLyricPayload = this.payload.value,
    ) = synchronized(monitor) {
        mutableLyricLine.value = line
        mutableTranslatedLyricLine.value = translatedLine
        mutablePayload.value = payload
    }

    @VisibleForTesting
    fun replaceLiveSurfaceBridgesForTest(
        superIsland: XiaomiSuperIslandLyricBridge?,
        liveUpdate: LiveLyricNotificationBridge?,
    ) {
        superIslandBridge = superIsland
        liveUpdateBridge = liveUpdate
    }
}

internal fun shouldProvideExternalTranslatedLyricLine(
    externalBluetoothTranslationEnabled: Boolean,
    floatingLyricsEnabled: Boolean,
    floatingLyricsShowTranslation: Boolean,
    dynamicIslandLyricsEnabled: Boolean,
    xiaomiSuperIslandLyricEnabled: Boolean = false,
    liveUpdateLyricEnabled: Boolean = false,
    colorOsLockscreenLyricsEnabled: Boolean = false,
): Boolean {
    return externalBluetoothTranslationEnabled ||
        dynamicIslandLyricsEnabled ||
        xiaomiSuperIslandLyricEnabled ||
        liveUpdateLyricEnabled ||
        colorOsLockscreenLyricsEnabled ||
        (floatingLyricsEnabled && floatingLyricsShowTranslation)
}
