package moe.ouom.neriplayer.core.player.persistence.metadata

import moe.ouom.neriplayer.core.player.persistence.LocalMetadataBaseline
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerFeedback
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.metadata.PlayerLyricsCaches
import moe.ouom.neriplayer.core.player.metadata.PlayerLyricsProvider
import moe.ouom.neriplayer.core.player.metadata.SongMetadataApplyOptions
import moe.ouom.neriplayer.core.player.metadata.SongMetadataApplyStage
import moe.ouom.neriplayer.core.player.metadata.applyManualSearchMetadata
import moe.ouom.neriplayer.core.player.metadata.applySelectedSongMetadata
import moe.ouom.neriplayer.core.player.metadata.SelectedSongMetadataLyrics
import moe.ouom.neriplayer.core.player.metadata.fetchSelectedSongMetadataLyrics
import moe.ouom.neriplayer.core.player.metadata.hasUsableLyrics
import moe.ouom.neriplayer.core.player.metadata.shouldAutoMatchExternalLyrics
import moe.ouom.neriplayer.core.player.metadata.toBasicSongDetails
import moe.ouom.neriplayer.core.player.metadata.withUpdatedLyricsPreservingOriginal
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.metadata.SongMetadataRequestCoordinator
import moe.ouom.neriplayer.core.player.runtime.metadata.SongMetadataRequestToken
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.CustomSongCoverStorage
import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.curation.LocalMediaWriteAccess
import moe.ouom.neriplayer.data.local.media.localMediaUri
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthState
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongDetails
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.data.model.playback.storage.PlayerDownloadedMetadataSyncOutcome
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.platform.lyrics.repository.QQMusicLyricsRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.search.api.client.CloudMusicSearchApi

internal class SongMetadataSearch(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val publication: SongMetadataPublication,
    private val assetWriter: LocalSongAssetWriter,
    private val mutations: SongMetadataMutations,
    private val localMetadataBaseline: LocalMetadataBaseline,
    private val lyricsCaches: PlayerLyricsCaches,
    private val localRepo: () -> LocalPlaylistRepository,
    private val neteaseClient: () -> NeteaseClient,
    private val cloudMusicSearchApi: () -> CloudMusicSearchApi,
    private val qqMusicSearchApi: () -> QQMusicLyricsRepository,
    private val downloads: () -> PlayerDownloadAccess,
    private val repositories: () -> PlayerRepositoryDependencies,
    private val port: SongMetadataSearchPort
) {
    private val songMetadataRequestCoordinator = SongMetadataRequestCoordinator()

    private fun dispatchMetadataReplacementCompletion(
        onComplete: ((Boolean) -> Unit)?,
        applied: Boolean
    ) {
        val callback = onComplete ?: return
        engine.application.mainExecutor.execute { callback(applied) }
    }

    internal fun replaceMetadataFromSearchImpl(
        originalSong: SongItem,
        selectedSong: SongSearchInfo,
        isAuto: Boolean = false,
        onComplete: ((Boolean) -> Unit)? = null,
        options: SongMetadataApplyOptions? = null,
        onProgress: ((SongMetadataApplyStage) -> Unit)? = null
    ): Job? {
        val requestToken = songMetadataRequestCoordinator.begin(
            songKey = originalSong.stableKey(),
            isAuto = isAuto
        )
        if (requestToken == null) {
            NPLogger.d("NERI-PlayerManager", "replaceMetadataFromSearch skipped: another request owns this song, id=${originalSong.id}, isAuto=$isAuto")
            dispatchMetadataReplacementCompletion(onComplete, applied = false)
            return null
        }

        val applied = AtomicBoolean(false)
        val replacementJob = runtimeSession.ioScope.launch {
            NPLogger.d(
                "NERI-PlayerManager",
                "replaceMetadataFromSearch: originalSong=${originalSong.name}, selectedId=${selectedSong.id}, source=${selectedSong.source}, isAuto=$isAuto, stack=[${port.debugStackHint()}]"
            )
            try {
                val platform = selectedSong.source
                if (
                    platform == MusicPlatform.CLOUD_MUSIC &&
                    repositories().neteaseCookieRepo.getAuthHealthOnce().state == SavedCookieAuthState.Missing
                ) {
                    runtimeSession.mainScope.launch {
                        PlayerFeedback.show(
                            context = engine.application,
                            message = port.getLocalizedString(CoreCommonR.string.netease_login_required_metadata)
                        )
                    }
                    return@launch
                }

                if (options != null && !isAuto) {
                    val requestContext = coroutineContext
                    applied.set(applyManualMetadataSelection(
                        originalSong = originalSong,
                        selectedSong = selectedSong,
                        options = options,
                        isLatestRequest = { songMetadataRequestCoordinator.isLatest(requestToken) },
                        onProgress = { stage ->
                            val callback = onProgress
                            if (callback != null) withContext(Dispatchers.Main.immediate) {
                                requestContext.ensureActive()
                                if (!songMetadataRequestCoordinator.isLatest(requestToken)) {
                                    throw CancellationException("metadata request superseded")
                                }
                                callback(stage)
                            }
                        },
                        onApplied = { applied.set(true) }
                    ))
                    return@launch
                }

                val api = when (platform) {
                    MusicPlatform.CLOUD_MUSIC -> cloudMusicSearchApi()
                    MusicPlatform.QQ_MUSIC -> qqMusicSearchApi()
                }

                val (newDetails, usedSearchSummaryFallback) = try {
                    api.getSongInfo(selectedSong.id) to false
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (isAuto) throw error
                    NPLogger.w(
                        "NERI-PlayerManager",
                        "Song detail lookup failed, applying search summary: source=${selectedSong.source}, selectedId=${selectedSong.id}",
                        error
                    )
                    selectedSong.toBasicSongDetails() to true
                }
                applied.set(mutations.runSongMetadataMutation {
                    applySearchResult(
                        originalSong, selectedSong, requestToken, isAuto, newDetails, usedSearchSummaryFallback
                    )
                })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (songMetadataRequestCoordinator.isLatest(requestToken)) {
                    runtimeSession.mainScope.launch {
                        PlayerFeedback.show(
                            context = engine.application,
                            message = port.getLocalizedString(CoreCommonR.string.toast_match_failed, e.message.orEmpty())
                        )
                        NPLogger.e(
                            "NERI-PlayerManager",
                            "replaceMetadataFromSearch failed: id=${originalSong.id}, source=${selectedSong.source}, selectedId=${selectedSong.id}, auto=$isAuto",
                            e
                        )
                    }
                }
            }
        }
        replacementJob.invokeOnCompletion {
            songMetadataRequestCoordinator.complete(requestToken)
            dispatchMetadataReplacementCompletion(onComplete, applied.get())
        }
        return replacementJob
    }

    private suspend fun applySearchResult(
        originalSong: SongItem,
        selectedSong: SongSearchInfo,
        requestToken: SongMetadataRequestToken,
        isAuto: Boolean,
        newDetails: SongDetails,
        usedSearchSummaryFallback: Boolean
    ): Boolean {
        if (!songMetadataRequestCoordinator.isLatest(requestToken)) {
            NPLogger.d(
                "NERI-PlayerManager",
                "Skipping stale metadata replacement: song=${originalSong.name}, selectedId=${selectedSong.id}"
            )
            return false
        }

        val latestOriginalSong = queueStore.snapshot().playlist.firstOrNull {
            it.sameIdentityAs(originalSong)
        } ?: nowPlaying.currentSong.value?.takeIf {
            it.sameIdentityAs(originalSong)
        } ?: originalSong

        if (
            isAuto &&
            !shouldAutoMatchExternalLyrics(
                song = latestOriginalSong,
                isYouTubeMusicTrack = PlaybackMediaItemFactory.isYouTubeSource(latestOriginalSong)
            )
        ) {
            NPLogger.d(
                "NERI-PlayerManager",
                "Skipping obsolete auto metadata replacement: song=${latestOriginalSong.name}"
            )
            return false
        }

        val updatedSong = if (isAuto) {
            if (!newDetails.hasUsableLyrics()) {
                NPLogger.d(
                    "NERI-PlayerManager",
                    "Skipping automatic metadata replacement without lyrics: selectedId=${selectedSong.id}"
                )
                return false
            }
            latestOriginalSong.withUpdatedLyricsPreservingOriginal(
                newLyrics = newDetails.lyric ?: latestOriginalSong.matchedLyric,
                newTranslatedLyric = newDetails.translatedLyric
                    ?: latestOriginalSong.matchedTranslatedLyric,
                userEdited = false
            ).copy(
                matchedLyricSource = selectedSong.source,
                matchedSongId = selectedSong.id
            )
        } else {
            val selectedCoverUrl = newDetails.coverUrl?.let { coverUrl ->
                if (
                    port.isLocalSong(latestOriginalSong) &&
                    CustomSongCoverStorage.isRemoteReference(coverUrl)
                ) {
                    CustomSongCoverStorage.persistManuallySelectedRemoteCover(
                        context = engine.application,
                        sourceUrl = coverUrl
                    ) ?: coverUrl
                } else {
                    coverUrl
                }
            }
            val preparedOriginalSong = localMetadataBaseline.preserveLocalSongMetadataOriginals(
                song = latestOriginalSong,
                preserveCover = true
            )
            applyManualSearchMetadata(
                originalSong = preparedOriginalSong,
                songName = newDetails.songName,
                singer = newDetails.singer,
                coverUrl = selectedCoverUrl,
                lyric = newDetails.lyric,
                translatedLyric = newDetails.translatedLyric,
                matchedSource = selectedSong.source,
                matchedSongId = selectedSong.id,
                useCustomOverride = shouldApplySearchMetadataAsCustomOverride(latestOriginalSong),
                preserveExistingMatchedLyrics = usedSearchSummaryFallback,
                lyricRevision = localRepo().nextUserLyricSyncRevision(latestOriginalSong),
                captureMatchedOriginals = !LocalSongSupport.isLocalSong(preparedOriginalSong, engine.application)
            )
        }

        publication.updateSongInAllPlaces(
            originalSong = latestOriginalSong,
            updatedSong = updatedSong,
            triggerSync = !isAuto
        )
        return true
    }

    private fun shouldApplySearchMetadataAsCustomOverride(song: SongItem): Boolean {
        return port.isLocalSong(song) || downloads().getLocalPlaybackUri(engine.application, song) != null
    }

    internal suspend fun applyManualMetadataSelection(
        originalSong: SongItem,
        selectedSong: SongSearchInfo,
        options: SongMetadataApplyOptions,
        isLatestRequest: () -> Boolean,
        onProgress: suspend (SongMetadataApplyStage) -> Unit,
        onApplied: () -> Unit = {}
    ): Boolean {
        suspend fun report(stage: SongMetadataApplyStage) {
            currentCoroutineContext().ensureActive()
            if (!isLatestRequest()) throw CancellationException("metadata request superseded")
            onProgress(stage)
        }
        report(SongMetadataApplyStage.FETCHING_DETAILS)
        val details = try {
            when (selectedSong.source) {
                MusicPlatform.CLOUD_MUSIC -> repositories().cloudMusicSearchApi.getSongMetadataOnly(selectedSong.id)
                MusicPlatform.QQ_MUSIC -> repositories().qqMusicSearchApi.getSongMetadataOnly(selectedSong.id)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w("NERI-PlayerManager", "Song detail lookup failed, using search summary: source=${selectedSong.source}, selectedId=${selectedSong.id}", error)
            selectedSong.toBasicSongDetails()
        }
        if (options.fetchesLyrics) report(SongMetadataApplyStage.FETCHING_LYRICS)
        val lyrics = fetchManualLyrics(originalSong, selectedSong, details, options)
        if (!options.applySongInfo && !lyrics.hasUpdates) return rejectLyricsOnlyApplyWithoutLyrics(isLatestRequest)
        if (options.applySongInfo) report(SongMetadataApplyStage.PREPARING_COVER)
        val base = latestManualMetadataSong(originalSong)
        val isLocal = LocalSongSupport.isLocalSong(base, engine.application)
        val cover = details.coverUrl?.takeIf { options.applySongInfo && it.isNotBlank() }?.let { reference ->
            if (isLocal && CustomSongCoverStorage.isRemoteReference(reference)) {
                CustomSongCoverStorage.persistManuallySelectedRemoteCover(engine.application, reference)
                    ?: return false
            } else reference
        }
        report(SongMetadataApplyStage.PREPARING_METADATA)
        val prepared = localMetadataBaseline.preserveLocalSongMetadataOriginals(
            song = base,
            preserveCover = cover != null,
            preserveLyrics = lyrics.hasUpdates
        )
        return mutations.runSongMetadataMutation {
            currentCoroutineContext().ensureActive()
            if (!isLatestRequest()) return@runSongMetadataMutation false
            // 取消只在准备阶段生效，文件提交和内存发布必须完成同一轮更新
            withContext(NonCancellable) {
                onProgress(SongMetadataApplyStage.APPLYING)
                if (!isLatestRequest()) return@withContext false
                val latest = latestManualMetadataSong(originalSong).withPreparedOriginals(prepared)
                val local = LocalSongSupport.isLocalSong(latest, engine.application)
                val updated = applySelectedSongMetadata(
                    originalSong = latest,
                    selectedSong = selectedSong,
                    details = details,
                    coverReference = cover ?: latest.customCoverUrl ?: latest.coverUrl,
                    lyrics = lyrics,
                    useCustomOverride = local || downloads().getLocalPlaybackUri(engine.application, latest) != null,
                    lyricRevision = if (lyrics.hasUpdates) localRepo().nextUserLyricSyncRevision(latest) else latest.lyricSyncRevision,
                    captureMatchedOriginals = !local && lyrics.hasUpdates,
                    applySongInfo = options.applySongInfo
                )
                if (local) {
                    val coverReference = if (options.applySongInfo) updated.customCoverUrl ?: cover else null
                    val outcome = if (options.writeLocalMetadata) {
                        assetWriter.writeLocalEditableMetadata(
                            song = updated,
                            coverReference = coverReference,
                            writeCover = coverReference != null,
                            writeLyrics = lyrics.hasUpdates,
                            writeSongInfo = options.applySongInfo
                        )
                    } else {
                        val saved = assetWriter.resolveLocalSidecarWriteSong(updated)?.let { writable ->
                            val needsFolderGrant = withContext(Dispatchers.IO) {
                                writable.localMediaUri()?.let { uri ->
                                    LocalMediaWriteAccess.requiresDocumentFolderGrant(engine.application, uri)
                                } == true
                            }
                            // 只读目录也可以通过应用的歌单和播放状态保存匹配结果
                            needsFolderGrant || LocalMediaSupport.writeLocalMetadataSidecar(
                                context = engine.application,
                                song = writable,
                                writeLyrics = lyrics.hasUpdates,
                                coverReference = coverReference,
                                writeSongInfo = options.applySongInfo
                            )
                        } == true
                        if (saved) LocalMediaMetadataWriteOutcome.SUCCESS else LocalMediaMetadataWriteOutcome.FAILED
                    }
                    if (outcome != LocalMediaMetadataWriteOutcome.SUCCESS) {
                        assetWriter.showLocalEditableMetadataWriteFeedback(outcome, PlayerDownloadedMetadataSyncOutcome.NOT_DOWNLOADED)
                        return@withContext false
                    }
                }
                publication.updateSongInAllPlaces(
                    originalSong = latest,
                    updatedSong = updated,
                    triggerSync = true,
                    syncDownloadedMetadata = shouldSyncDownloadedMetadataAfterMetadataUpdate(
                        writeLocalMetadata = options.writeLocalMetadata,
                        isLocalSong = local
                    ),
                    fastLocalUsageSync = true
                )
                onApplied()
                true
            }
        }
    }

    private suspend fun fetchManualLyrics(
        originalSong: SongItem,
        selectedSong: SongSearchInfo,
        details: SongDetails,
        options: SongMetadataApplyOptions
    ): SelectedSongMetadataLyrics = fetchSelectedSongMetadataLyrics(
        originalSong = originalSong,
        selectedSong = selectedSong,
        details = details,
        options = options,
        matchLyrics = { repositories().editableLyricsMatcher.matchLyrics(it) },
        loadRomanized = { id ->
            PlayerLyricsProvider.getNeteaseRomanizedLyrics(id, neteaseClient(), lyricsCaches.netease)
        }
    )

    /** 只换歌词却没找到歌词时没有内容可应用，提示用户并按失败处理；被新请求取代时不提示 */
    private fun rejectLyricsOnlyApplyWithoutLyrics(isLatestRequest: () -> Boolean): Boolean {
        if (isLatestRequest()) runtimeSession.mainScope.launch {
            PlayerFeedback.show(
                context = engine.application,
                message = port.getLocalizedString(CoreCommonR.string.lyrics_match_empty)
            )
        }
        return false
    }

    private fun latestManualMetadataSong(song: SongItem): SongItem =
        queueStore.snapshot().playlist.firstOrNull { it.sameIdentityAs(song) }
            ?: nowPlaying.currentSong.value?.takeIf { it.sameIdentityAs(song) }
            ?: localRepo().playlists.value.firstNotNullOfOrNull { playlist ->
                playlist.songs.firstOrNull { it.sameIdentityAs(song) }
            }
            ?: song
}

internal interface SongMetadataSearchPort {
    fun debugStackHint(): String
    fun getLocalizedString(resId: Int, vararg formatArgs: Any): String
    fun isLocalSong(song: SongItem): Boolean
}

private fun SongItem.withPreparedOriginals(prepared: SongItem): SongItem = copy(
    originalName = originalName ?: prepared.originalName,
    originalArtist = originalArtist ?: prepared.originalArtist,
    originalCoverUrl = originalCoverUrl ?: prepared.originalCoverUrl,
    originalLyric = originalLyric ?: prepared.originalLyric,
    originalTranslatedLyric = originalTranslatedLyric ?: prepared.originalTranslatedLyric,
    originalRomanizedLyric = originalRomanizedLyric ?: prepared.originalRomanizedLyric
)
