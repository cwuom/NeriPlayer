@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.dlna.playback

import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.core.player.STATE_PERSIST_INTERVAL_MS
import moe.ouom.neriplayer.core.player.dlna.protocol.DlnaProtocolInfo
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaUrlResolution
import moe.ouom.neriplayer.core.player.dlna.session.PlayerSyncHost
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.heartbeat.queueSkipsIn
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.lyrics.output.ExternalLyricOutputOwner
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.resumesNext
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshSideEffectGate
import moe.ouom.neriplayer.core.player.service.AudioPlayerService
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.url.cache.OFFLINE_CACHE_URL_PREFIX
import moe.ouom.neriplayer.core.player.url.cache.keepForPart
import moe.ouom.neriplayer.core.player.url.readCachedPlaybackDescriptor
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.songUrlResultLabel
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.queue.QueueNavigationStep
import moe.ouom.neriplayer.data.model.playback.queue.QueueTrackCompletion
import moe.ouom.neriplayer.data.model.server.isServerRadio
import moe.ouom.neriplayer.lyrics.lyricon.LyriconManager

internal fun cacheKeyToExportFileName(cacheKey: String, versionToken: String? = null): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(cacheKey.toByteArray(Charsets.UTF_8))
    val hex = buildString(digest.size * 2) {
        for (b in digest) {
            append(String.format(java.util.Locale.US, "%02x", b.toInt() and 0xFF))
        }
    }
    return if (versionToken.isNullOrBlank()) {
        "exo_$hex.audio"
    } else {
        "exo_${hex}_$versionToken.audio"
    }
}

internal fun computeVerifiedCacheVersionToken(
    mediaCache: androidx.media3.datasource.cache.Cache,
    cacheKey: String,
    contentLength: Long
): String? {
    if (contentLength <= 0L) return null
    val descriptor = mediaCache.readCachedPlaybackDescriptor(cacheKey) ?: return null
    val spans = mediaCache.getCachedSpans(cacheKey).sortedBy { it.position }
    if (spans.isEmpty()) return null
    var covered = 0L
    val sb = StringBuilder(128)
    sb.append(descriptor.representationFingerprint).append('|').append(contentLength)
    for (span in spans) {
        if (!span.isCached || span.length <= 0L) return null
        val backingFile = span.file ?: return null
        covered += span.length
        sb.append('|')
            .append(span.position).append(':')
            .append(span.length).append(':')
            .append(backingFile.name).append(':')
            .append(backingFile.length())
    }
    if (covered < contentLength) return null
    val digest = MessageDigest.getInstance("SHA-256").digest(sb.toString().toByteArray(Charsets.UTF_8))
    return buildString(16) {
        for (i in 0 until 8) {
            append(String.format(java.util.Locale.US, "%02x", digest[i].toInt() and 0xFF))
        }
    }
}

internal class DlnaPlaybackBridge(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val playerPreferences: PlayerPreferencesOwner,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val externalLyricOutput: ExternalLyricOutputOwner,
    private val persistence: PlayerStatePersistence,
    /** 有模组要在播放前决定放不放 */
    private val asksBeforePlay: () -> Boolean,
    private val port: DlnaPlaybackBridgePort
) : PlayerSyncHost {
    override fun onSwitchToDlnaPauseLocal(willAutoPlay: Boolean) {
        if (!engine.initialized) return
        port.runPlayerActionOnMainThread {
            port.pauseImpl(
                forcePersist = false,
                commandSource = PlaybackCommandSource.REMOTE_SYNC,
                allowFadeOut = false,
                debugReason = "dlna_switch",
                flushPlayerOutput = true
            )
            if (willAutoPlay && DlnaCastManager.isCastingActive()) {
                playbackAttempt.finishPendingMediaLoad()
                playbackResume.updateResumeRequested(true)
                nowPlaying.publishPlayWhenReady(true)
                playbackStatus.publishPlaying(PlaybackStatusWriter.DLNA, true)
            }
            AudioPlayerService.startSyncService(
                context = engine.application,
                source = "dlna_switch",
                forceForeground = true
            )
        }
    }

    /**
     * 投送中本地 ExoPlayer 已停，音质刷新若走本地路径只会重载本地播放器，渲染器仍在播旧码流。
     * 这里改为按新音质重新投送当前曲目，保留远端进度和播放意图。
     */
    fun tryRefreshActiveCast(song: SongItem): Boolean {
        if (!DlnaCastManager.isCastingActive()) return false
        val positionMs = DlnaCastManager.castStateFlow.value.remotePositionMs.coerceAtLeast(0L)
        DlnaCastManager.castSong(song = song, startPositionMs = positionMs, autoPlay = DlnaCastManager.isRemotePlaying())
        return true
    }

    override fun castBlockedReason(): String? = when {
        LanPlaybackBinding.externalAudio -> port.getLocalizedString(CoreCommonR.string.dlna_err_listen_together_active)
        nowPlaying.currentSong.value?.isServerRadio() == true -> radioNotCastable()
        else -> null
    }

    private fun radioNotCastable(): String = port.getLocalizedString(CoreCommonR.string.dlna_err_radio)

    override fun onSwitchBackToLocal(resumePositionMs: Long, wasPlaying: Boolean) {
        if (!engine.initialized) return
        port.runPlayerActionOnMainThread {
            val playlist = queueStore.snapshot().playlist
            val idx = queueStore.snapshot().currentIndex
            if (playlist.isNotEmpty() && idx in playlist.indices) {
                port.playAtIndex(
                    index = idx,
                    resumePositionMs = resumePositionMs.coerceAtLeast(0L),
                    commandSource = PlaybackCommandSource.LOCAL,
                    startPaused = !wasPlaying,
                    allowRememberedLongFormPosition = false
                )
            }
        }
    }

    override fun onDlnaPlaybackStateChanged(isPlaying: Boolean, positionMs: Long, durationMs: Long) {
        if (!engine.initialized || !DlnaCastManager.isCastingActive()) return
        rememberRemotePosition(isPlaying, positionMs, durationMs)
        playbackStatus.publishPlaying(PlaybackStatusWriter.DLNA, isPlaying)
        nowPlaying.publishPlayWhenReady(isPlaying)
        playbackResume.updateResumeRequested(isPlaying)
        playbackStatus.publishPosition(PlaybackStatusWriter.DLNA, positionMs.coerceAtLeast(0L))
        if (durationMs > 0L) {
            playbackProgressOwner.setDuration(durationMs)
        }
        syncDlnaRemotePlaybackStats(isPlaying, positionMs)
        if (playerPreferences.lyricOutput.lyriconEnabled) {
            LyriconManager.setPlaybackState(isPlaying)
            LyriconManager.updatePlaybackProgress(
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L),
                speed = 1f
            )
        }
        externalLyricOutput.updateLine(positionMs.coerceAtLeast(0L))
        DlnaCastManager.castStateFlow.value.qualityReport?.let { report ->
            val currentInfo = currentMedia.audioInfo.value
            if (currentInfo != null &&
                (currentInfo.sampleRateHz != report.sampleRateHz ||
                    currentInfo.bitDepth != report.bitDepth ||
                    currentInfo.codecLabel != report.resolvedFormat)
            ) {
                currentMedia.publishAudioInfo(
                    currentInfo.copy(
                        codecLabel = report.resolvedFormat.ifBlank { currentInfo.codecLabel },
                        mimeType = report.mimeType.ifBlank { currentInfo.mimeType },
                        sampleRateHz = report.sampleRateHz ?: currentInfo.sampleRateHz,
                        bitDepth = report.bitDepth ?: currentInfo.bitDepth,
                        channelCount = report.channelCount ?: currentInfo.channelCount
                    )
                )
            }
        }
    }

    /** 投屏时手机自己没有在放，平时的定时记录不会跑，听到哪在这里记。在电视或音响上按暂停时马上记下 */
    internal fun rememberRemotePosition(isPlaying: Boolean, positionMs: Long, durationMs: Long) {
        val changed = isPlaying != playbackStatus.isPlaying.value
        // 投屏出错或在电视上按停止时报上来的是 0，不是听到了开头，沿用之前的位置。自己拖回开头时那里已经是 0
        val place = if (isPlaying || positionMs > 0L) positionMs.coerceAtLeast(0L) else playbackStatus.positionMs.value
        when {
            isPlaying -> playbackProgressOwner.persistPeriodicLongFormProgress(place, STATE_PERSIST_INTERVAL_MS)
            changed -> port.persistLongFormPlaybackProgress(nowPlaying.currentSong.value, place, durationMs)
        }
        // 用遥控器暂停后现场里还记着正在放的话，进程被回收后再启动会在手机上接着放出声音；接着放时也要改回来
        if (changed) {
            persistence.scheduleStatePersist(positionMs = place, shouldResumePlayback = isPlaying, debounceMs = 0L)
        }
    }

    override fun onDlnaTrackEnded(generationId: Long) {
        if (!engine.initialized || !DlnaCastManager.isCastingActive()) return
        if (DlnaCastManager.castStateFlow.value.currentGenerationId != generationId) return
        runtimeSession.playbackStatsOwner.onTrackEnded(writesEnabled = engine.initialized)
        PlayerScriptPort.onSongCompleted(nowPlaying.currentSong.value)
        port.handleTrackEnded()
    }

    override fun peekNextAutoTrack(): SongItem? = nextAutoTrack()?.takeUnless(::goesOnInTheMiddle)

    /** 提前交给渲染器的只能从头放。下一期播客没听完时不预排，放完再走正常的切歌，那里会接着上次的位置 */
    private fun goesOnInTheMiddle(next: SongItem): Boolean =
        resumesNext(false, PlaybackCommandSource.LOCAL, nowPlaying.currentSong.value, next) &&
            playbackProgressOwner.resolveRememberedStartPosition(next, 0L, allowRememberedPosition = true) > 0L

    private fun nextAutoTrack(): SongItem? {
        if (!engine.initialized || queueStore.snapshot().playlist.isEmpty()) return null
        // 提前交给渲染器的歌会自己接着放，来不及问。这时不预排，放完再走正常的切歌
        if (asksBeforePlay()) return null
        if (runtimeSession.sleepTimerManager.shouldStopOnTrackEnd(isLastToPlay())) {
            return null
        }
        return when (val completion = trackCompletion()) {
            QueueTrackCompletion.STOP -> null
            QueueTrackCompletion.REPLAY_CURRENT ->
                queueStore.snapshot().playlist.getOrNull(queueStore.snapshot().currentIndex)
            QueueTrackCompletion.ADVANCE,
            QueueTrackCompletion.WRAP -> {
                val step = nextStepAfter(completion) ?: return null
                // 随机+列表循环在队尾会重新洗牌，0 号位不固定，预排可能指错歌；
                // 但未开启随机时下一首稳定是 0 号位，原来一并 return null 会白白丢掉 SetNextAVTransportURI 兜底。
                if (step.reshuffleAtWrap && engine.player.shuffleModeEnabled) {
                    null
                } else {
                    queueStore.snapshot().playlist.getOrNull(step.index)
                }
            }
        }
    }

    private fun isLastToPlay(): Boolean = queueStore.snapshot().let { queue ->
        PlayerQueueNavigationOwner.isLastToPlay(queue.playlist.size, queue.currentIndex, queueSkipsIn(queue.playlist))
    }

    private fun trackCompletion(): QueueTrackCompletion = queueStore.snapshot().let { queue ->
        PlayerQueueNavigationOwner.trackCompletion(
            queueSize = queue.playlist.size,
            currentIndex = queue.currentIndex,
            repeatMode = nowPlaying.repeatModeSetting,
            skips = queueSkipsIn(queue.playlist)
        )
    }

    private fun nextStepAfter(completion: QueueTrackCompletion): QueueNavigationStep? = queueStore.snapshot().let { queue ->
        PlayerQueueNavigationOwner.nextStep(
            queueSize = queue.playlist.size,
            currentIndex = queue.currentIndex,
            repeatMode = nowPlaying.repeatModeSetting,
            force = PlayerQueueNavigationOwner.forceWrapAfterCompletion(completion),
            skips = queueSkipsIn(queue.playlist)
        )
    }

    override fun onDlnaGaplessTransitionedToNext(expectedSong: SongItem, audioInfo: PlaybackAudioInfo?) {
        if (!engine.initialized || !DlnaCastManager.isCastingActive()) return
        runtimeSession.playbackStatsOwner.onTrackEnded(writesEnabled = engine.initialized)
        PlayerScriptPort.onSongCompleted(nowPlaying.currentSong.value)
        playbackProgressOwner.persistFinished(nowPlaying.currentSong.value)
        // 换到下一首时会再记一次上一首的位置，停在快结束的地方会把刚清掉的又记回去
        playbackStatus.publishPosition(PlaybackStatusWriter.DLNA, 0L)
        if (runtimeSession.sleepTimerManager.shouldStopOnTrackEnd(isLastToPlay())) {
            port.pause()
            PlaybackDislikes.installed?.onTimerStopped(runtimeSession.sleepTimerManager.timerState.value.mode, queueStore.snapshot())
            runtimeSession.sleepTimerManager.cancel()
            DlnaCastManager.onQueueFinishedStop()
            return
        }
        when (val completion = trackCompletion()) {
            QueueTrackCompletion.REPLAY_CURRENT -> {
                port.markAutoTrackAdvance()
                playbackProgressOwner.clearPendingSeekPosition()
                playbackStatus.publishPosition(PlaybackStatusWriter.DLNA, 0L)
                playbackResume.updateResumeRequested(true)
                nowPlaying.publishPlayWhenReady(true)
                playbackStatus.publishPlaying(PlaybackStatusWriter.DLNA, true)
                persistence.scheduleStatePersist(positionMs = 0L, shouldResumePlayback = true)
            }
            QueueTrackCompletion.ADVANCE,
            QueueTrackCompletion.WRAP -> {
                val step = nextStepAfter(completion)
                val targetSong = step?.let { queueStore.snapshot().playlist.getOrNull(it.index) }
                // 与 peekNextAutoTrack 对齐：未开随机时队尾预排的就是 0 号位，渲染器切过去后要按 gapless 晋升，
                // 不能再走 handleTrackEnded() 导致多跳一首。
                val acceptedWrapPrequeue = step?.reshuffleAtWrap == true && !engine.player.shuffleModeEnabled
                if (step != null &&
                    (!step.reshuffleAtWrap || acceptedWrapPrequeue) &&
                    targetSong?.sameIdentityAs(expectedSong) == true
                ) {
                    port.markAutoTrackAdvance()
                    playbackProgressOwner.clearPendingSeekPosition()
                    val before = queueStore.snapshot()
                    queueStore.select(step.index)
                    PlaybackDislikes.installed?.onAdvanced(before, queueStore.snapshot())
                    port.setCurrentSongForPlayback(targetSong, syncLyricon = true)
                    audioInfo?.let { currentMedia.publishAudioInfo(it) }
                    playbackStatus.publishPosition(PlaybackStatusWriter.DLNA, 0L)
                    playbackResume.updateResumeRequested(true)
                    nowPlaying.publishPlayWhenReady(true)
                    playbackStatus.publishPlaying(PlaybackStatusWriter.DLNA, true)
                    persistence.scheduleStatePersist(positionMs = 0L, shouldResumePlayback = true)
                    port.bumpCurrentQueueDisplayRevision()
                } else {
                    port.handleTrackEnded()
                }
            }
            QueueTrackCompletion.STOP -> {
                PlaybackDislikes.installed?.onFinished(queueStore.snapshot())
                DlnaCastManager.onQueueFinishedStop()
            }
        }
    }

    internal fun onQueueStopRequested() {
        if (DlnaCastManager.isCastingActive()) {
            DlnaCastManager.onQueueFinishedStop()
        }
    }

    override fun onDlnaCastError(message: String) {
        if (!engine.initialized) return
        port.postPlayerEvent(PlayerEvent.ShowError(message))
    }

    /** 投送要先把整首歌下载成文件，电台没有结尾，会一直下载到存储空间用完 */
    override suspend fun resolveSongUrlForDlna(song: SongItem, forPrequeue: Boolean): DlnaUrlResolution =
        if (song.isServerRadio()) DlnaUrlResolution.Failure(radioNotCastable()) else resolveCastUrl(song, forPrequeue)

    private suspend fun resolveCastUrl(song: SongItem, forPrequeue: Boolean): DlnaUrlResolution {
        val sinkInfo = DlnaCastManager.castStateFlow.value.activeDevice?.sinkProtocolInfo.orEmpty()
        val silentSideEffects = RefreshResolverSideEffects(RefreshSideEffectGate { false })

        // Check if YouTube normal-playback cache already holds a complete renderer-playable file
        var incompatibleCachedYouTubeMime: String? = null
        if (!port.isLocalSong(song) && PlaybackMediaItemFactory.isYouTubeSource(song)) {
            val m4aKey = port.computeCacheKey(song, youtubePreferM4aOverride = true)
            val m4aCached = port.tryReadVerifiedOfflineCacheResult(m4aKey, song)
            if (m4aCached == null) {
                val normalKey = port.computeCacheKey(song, youtubePreferM4aOverride = false)
                val normalCached = if (normalKey != m4aKey) {
                    port.tryReadVerifiedOfflineCacheResult(normalKey, song)
                } else null
                if (normalCached != null) {
                    if (DlnaProtocolInfo.supportsDeliveryMime(sinkInfo, normalCached.mimeType)) {
                        val extracted = extractFromSimpleCache(normalKey, song)
                        if (extracted != null) {
                            publishResolvedAudioInfoIfCurrent(song, forPrequeue, normalCached)
                            return DlnaUrlResolution.Success(
                                normalCached.copy(url = extracted.absolutePath)
                            )
                        }
                    } else {
                        incompatibleCachedYouTubeMime = normalCached.mimeType ?: "cached"
                    }
                }
            }
        }

        // Suppress generic URL error if we want to report a more specific offline cache-format mismatch
        val resolverSideEffects = if (forPrequeue || incompatibleCachedYouTubeMime != null) {
            silentSideEffects
        } else {
            RefreshResolverSideEffects()
        }

        val initial = port.resolveSongUrl(
            song = song,
            forceRefresh = false,
            sideEffects = resolverSideEffects,
            allowGenericPrefetchCache = false,
            preferYouTubeM4a = true,
            requireYouTubeDirect = true
        )
        return materializeDlnaUrlResult(
            song = song,
            forPrequeue = forPrequeue,
            sinkInfo = sinkInfo,
            initial = initial,
            incompatibleCachedMimeHint = incompatibleCachedYouTubeMime
        )
    }

    private suspend fun materializeDlnaUrlResult(
        song: SongItem,
        forPrequeue: Boolean,
        sinkInfo: String,
        initial: SongUrlResult,
        incompatibleCachedMimeHint: String?
    ): DlnaUrlResolution {
        when (initial) {
            is SongUrlResult.Success -> {
                if (initial.url.startsWith(OFFLINE_CACHE_URL_PREFIX)) {
                    val cacheKey = initial.url.removePrefix(OFFLINE_CACHE_URL_PREFIX)
                    val cachedMime = initial.mimeType ?: initial.audioInfo?.mimeType
                    val isLosslessEligibleForWav = cachedMime?.let {
                        val lower = it.lowercase()
                        lower.contains("flac") || lower.contains("alac") || lower.contains("wav")
                    } == true
                    val rendererCompatible = cachedMime.isNullOrBlank() ||
                        isLosslessEligibleForWav ||
                        DlnaProtocolInfo.supportsDeliveryMime(sinkInfo, cachedMime)

                    if (rendererCompatible) {
                        val extractedFile = extractFromSimpleCache(cacheKey, song)
                        if (extractedFile != null) {
                            publishResolvedAudioInfoIfCurrent(song, forPrequeue, initial)
                            return DlnaUrlResolution.Success(
                                initial.copy(url = extractedFile.absolutePath)
                            )
                        }
                    }

                    val refreshed = port.resolveSongUrl(
                        song = song,
                        forceRefresh = true,
                        sideEffects = RefreshResolverSideEffects(RefreshSideEffectGate { false }),
                        allowGenericPrefetchCache = false,
                        preferYouTubeM4a = true,
                        requireYouTubeDirect = true
                    )
                    if (refreshed is SongUrlResult.Success && !refreshed.url.startsWith(OFFLINE_CACHE_URL_PREFIX)) {
                        publishResolvedAudioInfoIfCurrent(song, forPrequeue, refreshed)
                        return DlnaUrlResolution.Success(refreshed)
                    }
                    NPLogger.w(
                        "NERI-PlayerManager",
                        "no castable source: id=${song.id}, cachedMime=$cachedMime, rendererCompatible=$rendererCompatible, refreshed=${songUrlResultLabel(refreshed)}"
                    )
                    if (!rendererCompatible) {
                        val msg = port.getLocalizedString(
                            CoreCommonR.string.dlna_err_cached_format_unsupported,
                            cachedMime.orEmpty()
                        )
                        return DlnaUrlResolution.Failure(msg)
                    }
                    return DlnaUrlResolution.Failure(null)
                }

                // 接收端要的是一整个文件
                val castable = initial.withoutPlaylists()
                    ?: return DlnaUrlResolution.Failure(port.getLocalizedString(CoreCommonR.string.mod_cast_no_file))
                publishResolvedAudioInfoIfCurrent(song, forPrequeue, castable)
                return DlnaUrlResolution.Success(castable)
            }
            SongUrlResult.RequiresLogin -> return DlnaUrlResolution.RequiresLogin
            else -> {
                val customMsg = incompatibleCachedMimeHint?.let { mime ->
                    port.getLocalizedString(
                        CoreCommonR.string.dlna_err_cached_format_unsupported,
                        mime
                    )
                }
                return DlnaUrlResolution.Failure(customMsg)
            }
        }
    }

    private fun publishResolvedAudioInfoIfCurrent(
        song: SongItem,
        forPrequeue: Boolean,
        result: SongUrlResult.Success
    ) {
        if (forPrequeue) return
        val resolvedInfo = result.audioInfo ?: return
        port.runPlayerActionOnMainThread {
            if (nowPlaying.currentSong.value?.sameIdentityAs(song) == true) {
                currentMedia.publishAudioInfo(resolvedInfo)
            }
        }
    }

    override fun currentSong(): SongItem? = nowPlaying.currentSong.value

    override fun currentPositionMs(): Long = playbackStatus.positionMs.value

    override fun isLocalPlaying(): Boolean =
        !DlnaCastManager.isCastingActive() && (
            playbackStatus.isPlaying.value ||
                nowPlaying.playbackControlPlaying.value ||
                nowPlaying.playWhenReady.value ||
                playbackResume.resumeRequested
            )

    internal fun tryInterceptPlayAtIndex(
        song: SongItem,
        resumePositionMs: Long,
        startPaused: Boolean,
        requestToken: Long,
        admit: suspend () -> Boolean
    ): Boolean {
        if (!DlnaCastManager.isCastingActive()) return false
        NPLogger.d("NERI-PlayerManager", "track start handed to renderer: id=${song.id}, token=$requestToken, positionMs=$resumePositionMs, startPaused=$startPaused")
        runCatching {
            engine.player.playWhenReady = false
            engine.player.stop()
            engine.player.clearMediaItems()
        }.logFallback("NERI-PlayerManager") { "silence local player before casting failed" }
        playbackAttempt.finishPendingMediaLoad()
        playbackResume.updateResumeRequested(!startPaused)
        nowPlaying.publishPlayWhenReady(!startPaused)
        playbackStatus.publishPlaying(PlaybackStatusWriter.DLNA, !startPaused)
        playbackStatus.publishPosition(PlaybackStatusWriter.DLNA, resumePositionMs)
        DlnaCastManager.renewCastLocks(forceRenew = true)
        DlnaCastManager.castSong(
            song = song,
            startPositionMs = resumePositionMs,
            autoPlay = !startPaused,
            admit = admit
        )
        moe.ouom.neriplayer.core.player.audio.wake.PlaybackTransitionWakeLock.release(
            requestToken,
            "dlna_cast_handoff"
        )
        return true
    }

    internal fun tryInterceptPlay(commandSource: PlaybackCommandSource): Boolean {
        if (!DlnaCastManager.isCastingActive()) return false
        playbackResume.updateResumeRequested(true)
        nowPlaying.publishPlayWhenReady(true)
        playbackStatus.publishPlaying(PlaybackStatusWriter.DLNA, true)
        DlnaCastManager.renewCastLocks(forceRenew = true)
        DlnaCastManager.playRemote()
        persistence.scheduleStatePersist(
            positionMs = playbackStatus.positionMs.value,
            shouldResumePlayback = true
        )
        port.emitPlaybackCommand(
            type = "PLAY",
            source = commandSource,
            positionMs = playbackStatus.positionMs.value,
            currentIndex = queueStore.snapshot().currentIndex
        )
        return true
    }

    internal fun tryInterceptPause(
        commandSource: PlaybackCommandSource,
        debugReason: String
    ): Boolean {
        if (debugReason.startsWith("dlna_switch") || !DlnaCastManager.isCastingActive()) return false
        val posMs = playbackStatus.positionMs.value.coerceAtLeast(0L)
        playbackResume.updateResumeRequested(false)
        nowPlaying.publishPlayWhenReady(false)
        playbackStatus.publishPlaying(PlaybackStatusWriter.DLNA, false)
        DlnaCastManager.pauseRemote()
        val currentSong = nowPlaying.currentSong.value
        if (currentSong != null) {
            val durationMs = maxOf(
                currentSong.durationMs.coerceAtLeast(0L),
                playbackProgressOwner.duration.value
            )
            port.persistLongFormPlaybackProgress(currentSong, posMs, durationMs)
            persistence.scheduleStatePersist(positionMs = posMs, shouldResumePlayback = false)
        }
        port.emitPlaybackCommand(
            type = "PAUSE",
            source = commandSource,
            positionMs = posMs,
            currentIndex = queueStore.snapshot().currentIndex
        )
        return true
    }

    internal fun tryInterceptTogglePlayPause(): Boolean {
        if (!DlnaCastManager.isCastingActive()) return false
        if (DlnaCastManager.isRemotePlaying()) {
            port.pauseImpl(allowFadeOut = false, debugReason = "dlna_toggle_pause")
        } else {
            port.playImpl(allowFadeIn = false)
        }
        return true
    }

    internal fun tryInterceptSeek(
        positionMs: Long,
        commandSource: PlaybackCommandSource,
        syncSeekOutputs: (Long) -> Unit
    ): Boolean {
        if (!DlnaCastManager.isCastingActive()) return false
        syncSeekOutputs(positionMs)
        DlnaCastManager.seekRemote(positionMs)
        port.emitPlaybackCommand(
            type = "SEEK",
            source = commandSource,
            positionMs = positionMs,
            currentIndex = queueStore.snapshot().currentIndex
        )
        return true
    }

    private suspend fun extractFromSimpleCache(cacheKey: String, song: SongItem): File? = withContext(Dispatchers.IO) {
        val mediaCache = engine.awaitPlaybackMediaCache() ?: return@withContext null
        val contentLength = ContentMetadata.getContentLength(mediaCache.getContentMetadata(cacheKey))
        if (contentLength <= 0L) return@withContext null
        // 预排的下一首也算用上了，宁可别的歌重新下载，也不能两首都放这一份
        if (!mediaCache.keepForPart(cacheKey, song)) return@withContext null
        val stagingDir = File(engine.application.cacheDir, "dlna_staging").apply { mkdirs() }
        val keyPrefix = cacheKeyToExportFileName(cacheKey).removeSuffix(".audio")
        val versionToken = computeVerifiedCacheVersionToken(mediaCache, cacheKey, contentLength)
        val fileName = if (versionToken != null) {
            cacheKeyToExportFileName(cacheKey, versionToken)
        } else {
            "${keyPrefix}_fresh_${java.util.UUID.randomUUID().toString().take(8)}.audio"
        }
        val target = File(stagingDir, fileName)
        if (versionToken != null && target.isFile && target.length() == contentLength) {
            cleanupStaleCacheExports(stagingDir, keyPrefix, keepName = target.name)
            return@withContext target
        }
        val tmp = File(
            stagingDir,
            "${keyPrefix}_${java.util.UUID.randomUUID().toString().take(8)}.tmp"
        )
        var committed = false
        return@withContext try {
            runCatching {
                val cacheDataSource = CacheDataSource.Factory()
                    .setCache(mediaCache)
                    .setUpstreamDataSourceFactory(null)
                    .createDataSource()
                val dataSpec = DataSpec.Builder()
                    .setUri(android.net.Uri.EMPTY)
                    .setKey(cacheKey)
                    .setPosition(0L)
                    .setLength(contentLength)
                    .build()
                cacheDataSource.open(dataSpec)
                try {
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val read = cacheDataSource.read(buf, 0, buf.size)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                        }
                    }
                } finally {
                    runCatching { cacheDataSource.close() }
                }
                if (tmp.length() != contentLength) {
                    NPLogger.w("NERI-PlayerManager", "cached audio export is incomplete: key=$cacheKey, copied=${tmp.length()}/$contentLength")
                    return@runCatching null
                }
                if (target.exists()) target.delete()
                if (tmp.renameTo(target)) {
                    committed = true
                    cleanupStaleCacheExports(stagingDir, keyPrefix, keepName = target.name)
                    target
                } else if (versionToken != null && target.isFile && target.length() == contentLength) {
                    target
                } else {
                    null
                }
            }.logFailure("NERI-PlayerManager") { "export cached audio for casting failed: key=$cacheKey" }.getOrNull()
        } finally {
            if (!committed && tmp.exists()) {
                tmp.delete()
            }
        }
    }

    private fun cleanupStaleCacheExports(stagingDir: File, keyPrefix: String, keepName: String) {
        val siblings = stagingDir.listFiles() ?: return
        for (f in siblings) {
            val name = f.name
            if (!f.isFile || name == keepName || name.endsWith(".tmp")) continue
            if (name == "$keyPrefix.audio" || (name.startsWith("${keyPrefix}_") && name.endsWith(".audio"))) {
                runCatching { f.delete() }
            }
        }
    }

    // 投送期间本地 ExoPlayer 回调被屏蔽，统计只能由远端状态驱动，否则整首经 DLNA 播放的歌不计时长和次数
    internal fun syncDlnaRemotePlaybackStats(isPlaying: Boolean, positionMs: Long) {
        port.syncPlaybackStatsPlayingState(isPlaying, reason = "dlna_remote")
        if (isPlaying) runtimeSession.playbackStatsOwner.onProgress(positionMs.coerceAtLeast(0L), writesEnabled = engine.initialized)
    }
}

internal interface DlnaPlaybackBridgePort {
    fun runPlayerActionOnMainThread(action: () -> Unit)
    fun pauseImpl(forcePersist: Boolean = false, commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL, allowFadeOut: Boolean = true, debugReason: String, flushPlayerOutput: Boolean = false)
    fun getLocalizedString(resId: Int, vararg formatArgs: Any): String
    fun playAtIndex(index: Int, resumePositionMs: Long = 0L, commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL, forceStartupProtectionFade: Boolean = false, startPaused: Boolean = false, allowRememberedLongFormPosition: Boolean = commandSource == PlaybackCommandSource.LOCAL)
    fun handleTrackEnded()
    fun pause()
    fun markAutoTrackAdvance()
    fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean = true)
    fun bumpCurrentQueueDisplayRevision()
    fun postPlayerEvent(event: PlayerEvent)
    fun isLocalSong(song: SongItem): Boolean
    fun computeCacheKey(song: SongItem, youtubePreferM4aOverride: Boolean): String
    suspend fun tryReadVerifiedOfflineCacheResult(cacheKey: String, song: SongItem): SongUrlResult.Success?
    suspend fun resolveSongUrl(song: SongItem, forceRefresh: Boolean, sideEffects: RefreshResolverSideEffects, allowGenericPrefetchCache: Boolean, preferYouTubeM4a: Boolean, requireYouTubeDirect: Boolean): SongUrlResult
    fun persistLongFormPlaybackProgress(song: SongItem?, positionMs: Long, durationMs: Long)
    fun emitPlaybackCommand(type: String, source: PlaybackCommandSource, queue: List<SongItem>? = null, currentIndex: Int? = null, positionMs: Long? = null, shouldPlay: Boolean? = null)
    fun playImpl(commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL, allowFadeIn: Boolean = true, resumePositionOverrideMs: Long? = null)
    fun syncPlaybackStatsPlayingState(playing: Boolean, reason: String)
}
