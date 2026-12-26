@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.refresh

import android.os.SystemClock
import androidx.media3.common.PlaybackException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.MAX_CONSECUTIVE_FAILURES
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.debug.debugStackHint
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.hold.PlaybackSourceHold
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.policy.command.PlaybackStartPlan
import moe.ouom.neriplayer.core.player.policy.command.resolvePlaybackStartPlan
import moe.ouom.neriplayer.core.player.resolver.netease.NeteaseFallbackResolver
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshDeferredCompletion
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshRequestHandle
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshRequestSemantics
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResultKind
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResultSideEffects
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshSideEffectGate
import moe.ouom.neriplayer.core.player.runtime.refresh.YouTubePlaybackRecoveryStrategy
import moe.ouom.neriplayer.core.player.runtime.refresh.resolveRefreshApplyAction
import moe.ouom.neriplayer.core.player.runtime.refresh.resolveRefreshedMediaStartPosition
import moe.ouom.neriplayer.core.player.runtime.refresh.shouldApplyRefreshResult
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.url.playbackAudioDescription
import moe.ouom.neriplayer.core.player.url.songUrlResultLabel
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl
import moe.ouom.neriplayer.data.model.extension.ModUrlReason
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest
import moe.ouom.neriplayer.data.model.extension.isModSong
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.fixedTimeMs
import moe.ouom.neriplayer.core.player.url.PlaybackCacheDescriptors
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.allowsCustomCacheKey
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.resolve.SongUrlResolver
import moe.ouom.neriplayer.core.player.url.resolvePlaybackAudioInfoForListenTogetherStreamCandidate

internal class PlaybackUrlRefresher(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val playbackProgressOwner: PlaybackProgressOwner,
    private val urlRefresh: PlaybackUrlRefreshState,
    private val playbackMediaItems: PlaybackMediaItems,
    private val playbackCacheDescriptors: PlaybackCacheDescriptors,
    private val playbackUrlCache: PlaybackUrlCache,
    private val songUrlResolver: SongUrlResolver,
    private val playbackCandidates: PlaybackCandidateFailover,
    private val playbackStartupWatchdog: PlaybackStartupWatchdog,
    private val neteaseFallbackResolver: NeteaseFallbackResolver,
    private val sourceHold: PlaybackSourceHold,
    private val statePersistence: PlayerStatePersistence,
    private val queueStore: PlayerQueueStateStore,
    private val downloads: () -> PlayerDownloadAccess,
    private val events: PlaybackUrlEventsPort,
    private val port: PlaybackUrlRefreshPort
) {
    internal fun tryBeginUrlRefreshAfterPlaybackError(
        error: PlaybackException,
        song: SongItem?,
        isOfflineCache: Boolean
    ): Boolean {
        if (song == null) return false
        val isLocal = LocalSongSupport.isLocalSong(song, engine.application)
        if (!shouldAttemptCachedPlaybackRepair(
                error = error,
                isOfflineCache = isOfflineCache,
                isYouTubeTrack = PlaybackMediaItemFactory.isYouTubeSource(song),
                isLocalSong = isLocal,
                missingReferenceFailure = { downloads().isMissingReferenceFailure(it) }
            )
        ) return false

        if (isOfflineCache || isLocal || error.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) return true

        if (!mayRepeatRejectedUrl(song)) return true
        val requestToken = playbackAttempt.requestToken
        val claimed = urlRefresh.tryClaimHttpErrorRefresh(requestToken)
        if (!claimed) NPLogger.w("NERI-PlayerManager", "url already refreshed once for this request: id=${song.id}, token=$requestToken")
        return claimed
    }

    /** 重新取流可能仍返回同一组被拒绝的地址：B 站的 CDN 是这样，自己存着地址的模组也是 */
    private fun mayRepeatRejectedUrl(song: SongItem): Boolean = when (currentMedia.audioInfo.value?.source) {
        PlaybackAudioSource.BILIBILI, PlaybackAudioSource.MOD -> true
        null -> PlaybackMediaItemFactory.isBiliSource(song) || song.isModSong()
        else -> false
    }

    private fun resumePlaybackFallback(
        gate: RefreshSideEffectGate,
        seekPositionMs: Long?,
        resumePlaybackAfterRefresh: Boolean
    ) {
        runtimeSession.mainScope.launch {
            val resolvedSeekPositionMs = seekPositionMs?.coerceAtLeast(0L)
            if (resolvedSeekPositionMs != null) {
                if (!gate.runMutation {
                        engine.player.seekTo(resolvedSeekPositionMs)
                        playbackStatus.publishPosition(PlaybackStatusWriter.URL_REFRESH, resolvedSeekPositionMs)
                    }
                ) return@launch
            }
            gate.runMutation {
                engine.player.playWhenReady = resumePlaybackAfterRefresh
                if (resumePlaybackAfterRefresh) {
                    runtimeSession.playbackTransportOwner.applyAudioFocusPolicyOnMainThread()
                    engine.player.play()
                    port.startProgressUpdates()
                    playbackStartupWatchdog.schedule(reason = "refresh_fallback")
                } else {
                    engine.player.pause()
                }
            }
        }
    }

    private fun refreshCooldownSideEffectGate(
        semantics: RefreshRequestSemantics,
        song: SongItem
    ): RefreshSideEffectGate {
        val resumeRequested = playbackResume.resumeRequested
        // 冷却回退没有在途刷新句柄，也必须在主线程执行前确认用户没有改动播放状态
        return RefreshSideEffectGate {
            nowPlaying.currentSong.value?.sameIdentityAs(song) == true &&
                playbackAttempt.requestToken == semantics.requestGeneration &&
                playbackAttempt.positionGeneration == semantics.positionGeneration &&
                playbackResume.resumeRequested == resumeRequested &&
                !urlRefresh.hasInFlightRefresh()
        }
    }

    internal fun cancelUrlRefreshIfNotReusableForPendingLoad(
        song: SongItem,
        resumePositionMs: Long,
        requestGeneration: Long,
        commandSource: PlaybackCommandSource
    ) {
        val semantics = buildRefreshRequestSemantics(
            songKey = playbackMediaItems.computeCacheKey(song),
            requestGeneration = requestGeneration,
            resumePositionMs = resumePositionMs,
            positionGeneration = playbackAttempt.positionGeneration,
            allowFallback = false,
            reason = "playAtIndex_pending_load",
            fallbackSeekPositionMs = null,
            resumePlaybackAfterRefresh = true,
            resumedPlaybackCommandSource = commandSource
        )
        urlRefresh.cancelIfNotReusable(semantics)
    }

    internal fun refreshCurrentSongUrlImpl(
        resumePositionMs: Long,
        allowFallback: Boolean,
        reason: String,
        bypassCooldown: Boolean = false,
        fallbackSeekPositionMs: Long? = null,
        resumePlaybackAfterRefresh: Boolean = true,
        resumedPlaybackCommandSource: PlaybackCommandSource? = null,
        youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy? = null,
        cacheKeyToInvalidateBeforeResolve: String? = null,
        allowLocalSongRecovery: Boolean = false,
        failedNeteaseAutoBiliCandidateId: String? = null,
        rejected: ModRejectedUrl? = null
    ) {
        val song = nowPlaying.currentSong.value ?: return
        if (LocalSongSupport.isLocalSong(song, engine.application) && !allowLocalSongRecovery) return
        NPLogger.d(
            "NERI-PlayerManager",
            "refreshCurrentSongUrl: id=${song.id}, song=${song.name}, token=${playbackAttempt.requestToken}, resumePositionMs=$resumePositionMs, allowFallback=$allowFallback, reason=$reason, bypassCooldown=$bypassCooldown, resumePlaybackAfterRefresh=$resumePlaybackAfterRefresh, commandSource=$resumedPlaybackCommandSource, stack=[${debugStackHint()}]"
        )
        val cacheKey = playbackMediaItems.computeCacheKey(
            song = song,
            youtubeQualityOverride = youtubeRecoveryStrategy?.preferredQualityOverride,
            youtubePreferM4aOverride = youtubeRecoveryStrategy?.preferM4a
        )
        val semantics = buildRefreshRequestSemantics(
            songKey = cacheKey,
            requestGeneration = playbackAttempt.requestToken,
            resumePositionMs = resumePositionMs,
            positionGeneration = playbackAttempt.positionGeneration,
            allowFallback = allowFallback,
            reason = reason,
            fallbackSeekPositionMs = fallbackSeekPositionMs,
            resumePlaybackAfterRefresh = resumePlaybackAfterRefresh,
            resumedPlaybackCommandSource = resumedPlaybackCommandSource,
            youtubeRecoveryStrategy = youtubeRecoveryStrategy,
            cacheKeyToInvalidateBeforeResolve = cacheKeyToInvalidateBeforeResolve,
            failedNeteaseAutoBiliCandidateId = failedNeteaseAutoBiliCandidateId
        ).copy(rejected = rejected)
        val now = SystemClock.elapsedRealtime()
        if (urlRefresh.isCoolingDown(cacheKey, now, bypassCooldown)) {
            NPLogger.w(
                "NERI-PlayerManager",
                "refreshCurrentSongUrl throttled by cooldown: key=$cacheKey, reason=$reason, delta=${now - urlRefresh.lastRefreshAtMs}ms"
            )
            val gate = refreshCooldownSideEffectGate(semantics, song)
            if (allowFallback) {
                resumePlaybackFallback(
                    gate = gate,
                    seekPositionMs = fallbackSeekPositionMs,
                    resumePlaybackAfterRefresh = resumePlaybackAfterRefresh
                )
            } else {
                runtimeSession.mainScope.launch {
                    gate.runMutation {
                        playbackProgressOwner.clearPendingSeekPosition()
                        if (resumePlaybackAfterRefresh && sourceHold.holdIfSourceLost("refresh_cooldown")) {
                            return@runMutation
                        }
                        playbackAttempt.recordPlayFailure()
                        events.postPlayerEvent(PlayerEvent.ShowError(refreshFailureMessage(song)))
                        if (!resumePlaybackAfterRefresh || !playbackResume.resumeRequested ||
                            playbackAttempt.consecutivePlayFailures >= MAX_CONSECUTIVE_FAILURES
                        ) {
                            port.stopPlaybackPreservingQueue(clearMediaUrl = true)
                        } else {
                            port.advanceAfterPlaybackFailure(source = "refresh_cooldown")
                        }
                    }
                }
            }
            return
        }

        urlRefresh.markRefreshStarted(cacheKey, now)

        urlRefresh.startOrJoin(semantics) { request, deferred ->
            runRefreshOperation(
                request = request,
                song = song,
                deferred = deferred
            )
        }
    }

    private suspend fun runRefreshOperation(
        request: RefreshRequestHandle,
        song: SongItem,
        deferred: CompletableDeferred<SongUrlResult>
    ) {
        val semantics = request.semantics
        try {
            NPLogger.d("NERI-PlayerManager", "Refreshing stream url (${semantics.reason}): ${semantics.songKey}")
            semantics.cacheKeyToInvalidateBeforeResolve?.let { staleCacheKey ->
                playbackUrlCache.invalidateCachedResourceForPlaybackRecovery(
                    cacheKey = staleCacheKey,
                    reason = semantics.reason,
                    shouldApplyMutation = { canApplyRefreshResult(request, song) }
                )
            }
            val budget = SongUrlRetryBudget(modRequest = modRequestOf(semantics))
            val failedBiliMatch = semantics.failedNeteaseAutoBiliCandidateId
            val result = if (failedBiliMatch != null) {
                neteaseFallbackResolver.tryResolveNeteaseAutoBiliSource(song, failedCandidate = failedBiliMatch)
                    ?: SongUrlResult.Failure
            } else {
                songUrlResolver.resolveSongUrl(
                    song = song,
                    forceRefresh = PlaybackMediaItemFactory.isYouTubeSource(song),
                    youtubeRecoveryStrategy = semantics.youtubeRecoveryStrategy,
                    sideEffects = RefreshResolverSideEffects(refreshSideEffectGate(request, song)),
                    playbackRequestTokenOverride = semantics.requestGeneration,
                    shouldApplyCacheMutation = { canApplyRefreshResult(request, song) },
                    retryBudget = budget
                )
            }
            deferred.complete(result)
            // 本地歌曲的解析失败时已经提示过文件打不开
            handleRefreshResult(request, song, result, explained = budget.limit != null || isLocalSong(song))
        } catch (error: CancellationException) {
            RefreshDeferredCompletion(deferred).cancel(error)
            throw error
        } catch (error: Exception) {
            RefreshDeferredCompletion(deferred).completeExceptionally(error)
            NPLogger.e("NERI-PlayerManager", "refresh stream url failed (${semantics.reason})", error)
            handleRefreshResult(request, song, SongUrlResult.Failure)
        }
    }

    private suspend fun handleRefreshResult(
        request: RefreshRequestHandle,
        song: SongItem,
        result: SongUrlResult,
        explained: Boolean = false
    ) {
        val semantics = request.semantics
        val accepted = canApplyRefreshResult(request, song)
        NPLogger.d(
            "NERI-PlayerManager",
            "refresh stream url finished: reason=${semantics.reason}, id=${song.id}, token=${semantics.requestGeneration}, " +
                "result=${songUrlResultLabel(result)}, accepted=$accepted, allowFallback=${semantics.allowFallback}"
        )
        when {
            result is SongUrlResult.Success -> {
                val action = resolveRefreshApplyAction(
                    accepted = accepted,
                    resultKind = RefreshResultKind.SUCCESS
                )
                val gate = refreshSideEffectGate(request, song)
                if (!action.updateDuration ||
                    !RefreshResultSideEffects(gate).updateDuration {
                        playbackProgressOwner.maybeUpdateSongDuration(song, result.durationMs ?: 0L)
                    }
                ) return
                val newlyLimited = result.isPreviewClip && currentMedia.audioInfo.value?.limit == null
                withContext(Dispatchers.Main) {
                    val applied = applyResolvedMediaItem(
                        gate = gate,
                        semantics = semantics,
                        song = nowPlaying.currentSong.value ?: song,
                        result = result,
                        mimeType = result.mimeType,
                        expectedContentLength = result.expectedContentLength,
                        audioInfo = result.audioInfo,
                        cacheKeyOverride = result.cacheKeyOverride,
                        resumePositionMs = semantics.resumePositionMs,
                        resumePlaybackAfterRefresh = semantics.resumePlaybackAfterRefresh
                    )
                    if (!applied) {
                        NPLogger.d("NERI-PlayerManager", "refreshed media dropped: request changed, reason=${semantics.reason}, id=${song.id}")
                        return@withContext
                    }
                    if (!gate.runMutation {}) return@withContext
                    if (newlyLimited) publishPreviewNotice(result)
                    val resumedCommandSource = semantics.resumedPlaybackCommandSource
                    if (
                        semantics.resumePlaybackAfterRefresh &&
                        resumedCommandSource == PlaybackCommandSource.LOCAL
                    ) {
                        gate.runMutation {
                            port.emitPlaybackCommand(
                                type = "PLAY",
                                source = resumedCommandSource,
                                positionMs = semantics.resumePositionMs.coerceAtLeast(0L),
                                currentIndex = queueStore.snapshot().currentIndex
                            )
                        }
                    }
                }
            }
            semantics.allowFallback -> {
                val action = resolveRefreshApplyAction(
                    accepted = accepted,
                    resultKind = RefreshResultKind.FALLBACK
                )
                if (action.fallbackPlayPause) {
                    withContext(Dispatchers.Main) {
                        val gate = refreshSideEffectGate(request, song)
                        val resolvedSeekPositionMs = semantics.fallbackSeekPositionMs?.coerceAtLeast(0L)
                        if (resolvedSeekPositionMs != null) {
                            if (!gate.runMutation {
                                    engine.player.seekTo(resolvedSeekPositionMs)
                                    playbackStatus.publishPosition(PlaybackStatusWriter.URL_REFRESH, resolvedSeekPositionMs)
                                }
                            ) return@withContext
                        }
                        gate.runMutation {
                            engine.player.playWhenReady = semantics.resumePlaybackAfterRefresh
                            if (semantics.resumePlaybackAfterRefresh) {
                                runtimeSession.playbackTransportOwner.applyAudioFocusPolicyOnMainThread()
                                engine.player.play()
                                port.startProgressUpdates()
                            } else {
                                engine.player.pause()
                            }
                        }
                    }
                }
            }
            else -> {
                val action = resolveRefreshApplyAction(
                    accepted = accepted,
                    resultKind = RefreshResultKind.FAILURE
                )
                if (!action.emitFailureError) return
                val gate = refreshSideEffectGate(request, song)
                if (!gate.runMutation { playbackProgressOwner.clearPendingSeekPosition() }) return
                if (semantics.resumePlaybackAfterRefresh && heldForLostSource(request, song)) return
                // 来源说过为什么的，已经提示过了
                if (!explained && !gate.runMutation {
                        events.postPlayerEvent(PlayerEvent.ShowError(refreshFailureMessage(song)))
                    }
                ) return
                withContext(Dispatchers.Main) {
                    refreshSideEffectGate(request, song).runMutation {
                        port.pause(commandSource = PlaybackCommandSource.REMOTE_SYNC)
                    }
                }
            }
        }
    }

    private fun isLocalSong(song: SongItem): Boolean = LocalSongSupport.isLocalSong(song, engine.application)

    /** 本地文件打不开和网络没有关系，不能提示成网络错误 */
    private fun refreshFailureMessage(song: SongItem): String = events.getLocalizedString(
        if (isLocalSong(song)) {
            CoreCommonR.string.player_playback_local_file_unavailable
        } else {
            CoreCommonR.string.player_playback_network_error
        }
    )

    /** 断网或者存储卡被拔掉时先停着，回来再接着放 */
    private suspend fun heldForLostSource(request: RefreshRequestHandle, song: SongItem): Boolean {
        val reason = request.semantics.reason
        var held = false
        withContext(Dispatchers.Main) {
            refreshSideEffectGate(request, song).runMutation {
                held = sourceHold.holdIfSourceLost("refresh_failed:$reason")
            }
        }
        if (held) NPLogger.d("NERI-PlayerManager", "refresh failed because the source is gone, waiting for it: reason=$reason")
        return held
    }

    /** 换了音质或者续了地址以后只剩试听，要让用户知道 */
    private fun publishPreviewNotice(result: SongUrlResult.Success) {
        result.noticeMessage?.let { events.postPlayerEvent(PlayerEvent.ShowNotice(it, result.noticeAction)) }
    }

    private fun refreshSideEffectGate(
        request: RefreshRequestHandle,
        song: SongItem
    ) = RefreshSideEffectGate { canApplyRefreshResult(request, song) }

    private fun canApplyRefreshResult(
        request: RefreshRequestHandle,
        song: SongItem
    ): Boolean {
        val semantics = request.semantics
        return nowPlaying.currentSong.value?.sameIdentityAs(song) == true &&
            shouldApplyRefreshResult(
                owner = semantics,
                current = semantics.copy(requestGeneration = playbackAttempt.requestToken),
                currentRequestGeneration = playbackAttempt.requestToken,
                ownerActive = urlRefresh.isCurrent(request)
            )
    }

    private suspend fun applyResolvedMediaItem(
        gate: RefreshSideEffectGate,
        semantics: RefreshRequestSemantics,
        song: SongItem,
        result: SongUrlResult.Success,
        mimeType: String?,
        expectedContentLength: Long?,
        audioInfo: PlaybackAudioInfo?,
        cacheKeyOverride: String?,
        resumePositionMs: Long,
        resumePlaybackAfterRefresh: Boolean
    ): Boolean {
        if (!gate.runMutation {}) return false
        val cacheKey = cacheKeyOverride ?: playbackMediaItems.computeCacheKey(song)
        playbackCandidates.configure(
            result = result,
            resumePositionMs = resumePositionMs,
            commandSource = semantics.resumedPlaybackCommandSource ?: PlaybackCommandSource.LOCAL,
            resetRecoveryAttempts = !semantics.reason.startsWith("startup_stall_") &&
                !semantics.reason.startsWith("runtime_stall_")
        )
        val selectedCandidate = playbackAttempt.currentCandidate()
        val selectedUrl = selectedCandidate?.url ?: result.url
        val selectedAudioInfo = resolvePlaybackAudioInfoForListenTogetherStreamCandidate(
            candidate = selectedCandidate,
            resolvedAudioInfo = audioInfo,
            existingAudioInfo = currentMedia.audioInfo.value
        )
        val selectedMimeType = selectedCandidate?.mimeType ?: mimeType
        val selectedExpectedContentLength =
            selectedCandidate?.expectedContentLength ?: expectedContentLength
        val selectedRepresentationIdentity =
            selectedCandidate?.representationIdentity ?: result.representationIdentity
        val cacheSynchronization = playbackCacheDescriptors.synchronizeCachedPlaybackDescriptor(
            cacheKey = cacheKey,
            ownerSong = song,
            audioInfo = selectedAudioInfo,
            expectedContentLength = selectedExpectedContentLength,
            representationIdentity = selectedRepresentationIdentity,
            shouldApplyMutation = { gate.runMutation {} }
        )
        if (!gate.runMutation {}) return false
        val mediaItem = playbackMediaItems.buildMediaItem(
            song = song,
            url = selectedUrl,
            cacheKey = cacheKey,
            mimeType = selectedMimeType,
            allowCustomCacheKey = cacheSynchronization.allowsCustomCacheKey()
        )

        if (!gate.runMutation { currentMedia.publishMediaUrl(selectedUrl) }) return false
        if (!gate.runMutation { currentMedia.publishAudioInfo(selectedAudioInfo) }) return false
        if (!gate.runMutation { currentMedia.markResolvedAt(SystemClock.elapsedRealtime(), result.expiresAtMs) }) return false
        if (!gate.runSuspendingMutation { statePersistence.persistStateImpl() }) return false

        var applied = false
        withContext(Dispatchers.Main) {
            val observedPositionBelongsToRequestedMedia =
                playbackAttempt.loadedMediaRequestToken == semantics.requestGeneration
            if (!gate.runMutation {
                    port.updateAudioOffloadPreferences("refreshed_stream_source")
                }
            ) return@withContext
            if (!gate.runMutation {
                    port.preparePlayerForManagedStart(
                        resolvePlaybackStartPlan(shouldFadeIn = false, fadeDurationMs = 0L)
                    )
                }
            ) return@withContext
            if (!gate.runMutation { playbackAttempt.resetTrackEndDeduplication() }) return@withContext
            if (!gate.runMutation { runtimeSession.playbackTransportOwner.applyWakeModeForUrl(selectedUrl) }) return@withContext
            if (!gate.runMutation { engine.player.setMediaItem(mediaItem) }) return@withContext
            if (!gate.runMutation { playbackAttempt.recordLoadedMediaRequest(semantics.requestGeneration) }) return@withContext
            if (!gate.runMutation { playbackAttempt.finishPendingMediaLoad() }) return@withContext
            if (!gate.runMutation { port.syncExoRepeatMode() }) return@withContext
            val startPositionMs = song.fixedTimeMs(resolveRefreshedMediaStartPosition(
                pendingSeekPositionMs = playbackProgressOwner.pendingSeekPositionOrNull(),
                requestedResumePositionMs = resumePositionMs,
                observedPlaybackPositionMs = playbackStatus.positionMs.value,
                requestedPositionGeneration = semantics.positionGeneration,
                currentPositionGeneration = playbackAttempt.positionGeneration,
                observedPositionBelongsToRequestedMedia = observedPositionBelongsToRequestedMedia
            ))
            if (startPositionMs > 0) {
                if (!gate.runMutation {
                        engine.player.seekTo(startPositionMs)
                        playbackStatus.publishPosition(PlaybackStatusWriter.URL_REFRESH, startPositionMs)
                    }
                ) return@withContext
            }
            if (!gate.runMutation { playbackAttempt.resetProgressBaseline(startPositionMs) }) return@withContext
            if (!gate.runMutation { playbackProgressOwner.clearPendingSeekPosition() }) return@withContext
            if (!gate.runMutation { engine.player.prepare() }) return@withContext
            if (!gate.runMutation { engine.player.playWhenReady = resumePlaybackAfterRefresh }) return@withContext
            if (!gate.runMutation {
                    if (resumePlaybackAfterRefresh) {
                        runtimeSession.playbackTransportOwner.applyAudioFocusPolicyOnMainThread()
                        engine.player.play()
                        port.startProgressUpdates()
                        playbackStartupWatchdog.schedule(reason = "refresh_applied")
                    } else {
                        engine.player.pause()
                    }
                }
            ) return@withContext
            applied = true
            NPLogger.i(
                "NERI-PlayerManager",
                "refreshed media applied: reason=${semantics.reason}, id=${song.id}, token=${semantics.requestGeneration}, " +
                    "audio=${playbackAudioDescription(selectedAudioInfo)}, positionMs=$startPositionMs, " +
                    "resume=$resumePlaybackAfterRefresh, url=${playbackLogReference(selectedUrl)}"
            )
        }
        return applied
    }
}

private fun buildRefreshRequestSemantics(
    songKey: String,
    requestGeneration: Long,
    resumePositionMs: Long,
    positionGeneration: Long,
    allowFallback: Boolean,
    reason: String,
    fallbackSeekPositionMs: Long?,
    resumePlaybackAfterRefresh: Boolean,
    resumedPlaybackCommandSource: PlaybackCommandSource?,
    youtubeRecoveryStrategy: YouTubePlaybackRecoveryStrategy? = null,
    cacheKeyToInvalidateBeforeResolve: String? = null,
    failedNeteaseAutoBiliCandidateId: String? = null
) = RefreshRequestSemantics(
    songKey = songKey,
    requestGeneration = requestGeneration,
    resumePositionMs = resumePositionMs.coerceAtLeast(0L),
    positionGeneration = positionGeneration,
    fallbackSeekPositionMs = fallbackSeekPositionMs?.coerceAtLeast(0L),
    resumePlaybackAfterRefresh = resumePlaybackAfterRefresh,
    allowFallback = allowFallback,
    reason = reason,
    resumedPlaybackCommandSource = resumedPlaybackCommandSource,
    youtubeRecoveryStrategy = youtubeRecoveryStrategy,
    cacheKeyToInvalidateBeforeResolve = cacheKeyToInvalidateBeforeResolve,
    failedNeteaseAutoBiliCandidateId = failedNeteaseAutoBiliCandidateId
)

/** 换音质要的是另一个文件，不是原来那个地址坏了 */
private fun modRequestOf(semantics: RefreshRequestSemantics): ModUrlRequest =
    if (semantics.reason.endsWith(QUALITY_CHANGED)) ModUrlRequest() else ModUrlRequest(ModUrlReason.Refresh, semantics.rejected)

private const val QUALITY_CHANGED = "quality_changed"

internal interface PlaybackUrlRefreshPort {
    fun startProgressUpdates()
    fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean)
    fun advanceAfterPlaybackFailure(source: String)
    fun emitPlaybackCommand(type: String, source: PlaybackCommandSource, positionMs: Long, currentIndex: Int)
    fun pause(commandSource: PlaybackCommandSource)
    fun updateAudioOffloadPreferences(reason: String)
    fun preparePlayerForManagedStart(plan: PlaybackStartPlan)
    fun syncExoRepeatMode()
}
