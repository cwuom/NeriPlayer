@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.persistence.metadata

import moe.ouom.neriplayer.core.player.persistence.LocalMetadataBaseline
import moe.ouom.neriplayer.core.player.persistence.LocalSongAssetEmbedding
import moe.ouom.neriplayer.core.player.persistence.withLyricProvenance
import androidx.annotation.VisibleForTesting
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerFeedback
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.metadata.LocalMetadataWritePlaybackAction
import moe.ouom.neriplayer.core.player.metadata.normalizeCustomMetadataValue
import moe.ouom.neriplayer.core.player.metadata.resolveLocalMetadataWritePlaybackAction
import moe.ouom.neriplayer.core.player.metadata.withUpdatedLyricsPreservingOriginal
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.data.identity.localFileNameFromFileReference
import moe.ouom.neriplayer.data.identity.isSameCopyAs
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.media.CustomSongCoverStorage
import android.content.Context
import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.data.local.media.LocalLyricsScanMetadata
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.inspection.sidecarContentFileName
import moe.ouom.neriplayer.data.local.media.isMediaStoreCoverReference
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.editing.withDetailsOf
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.storage.PlayerDownloadedMetadataSyncOutcome

/** 改 [song] 时从哪里改起：播放器里的内容最新，但要是同一份，否则会改到在线版或者另一次下载的文件 */
internal fun PlayerQueueStateStore.songToEdit(song: SongItem, playing: SongItem?): SongItem =
    songMatching(song) ?: playing?.takeIf { it.isSameCopyAs(song) } ?: song

/** 下载目录记的是文件。改的是在线版时，交给它的是队列里下载好的那一份，否则文件也会换成在线版的名字 */
internal fun PlayerQueueStateStore.copyForDownloads(edited: SongItem): SongItem =
    if (LocalSongSupport.isLocalSong(edited)) edited
    else snapshot().playlist.firstOrNull { LocalSongSupport.isLocalSong(it) && it.sameIdentityAs(edited) } ?: edited

internal class LocalSongAssetWriter(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val publication: SongMetadataPublication,
    private val mutations: SongMetadataMutations,
    private val localMetadataBaseline: LocalMetadataBaseline,
    private val localRepo: () -> LocalPlaylistRepository,
    private val downloads: () -> PlayerDownloadAccess,
    private val port: LocalSongAssetWriterPort
) {
    /**
     * 批量嵌入词图。耗时的文件复制与标签写入不占用全局元数据锁，不同文件可以并行，
     * 同一文件仍由本地媒体层按目标排队；锁内只基于最新副本合并歌词与封面字段后发布，
     * 不会覆盖期间对同一首歌的其他修改。
     */
    internal suspend fun embedLocalSongAssetsImpl(
        song: SongItem,
        embedding: LocalSongAssetEmbedding
    ): LocalMediaMetadataWriteOutcome {
        if (!embedding.writesLyrics && !embedding.writesCover) return LocalMediaMetadataWriteOutcome.SUCCESS
        val base = latestSongCopy(song)
        if (!LocalSongSupport.isLocalSong(base, engine.application)) return LocalMediaMetadataWriteOutcome.NOT_WRITABLE
        val prepared = localMetadataBaseline.preserveLocalSongMetadataOriginals(base)
        // 原封面必须在改写文件前备份，写入后再取就只能拿到新封面
        val originalCoverBackup = if (embedding.writesCover) backupOriginalCoverBeforeEmbedding(prepared) else null
        val target = prepared.copy(
            matchedLyric = if (embedding.writesLyrics) embedding.lyrics else prepared.matchedLyric,
            matchedTranslatedLyric = if (embedding.writesLyrics) embedding.translatedLyrics else prepared.matchedTranslatedLyric,
            matchedRomanizedLyric = if (embedding.writesLyrics) embedding.romanizedLyrics else prepared.matchedRomanizedLyric,
            customCoverUrl = embedding.coverReference ?: prepared.customCoverUrl,
            originalCoverUrl = originalCoverBackup ?: prepared.originalCoverUrl
        )
        val outcome = writeLocalEditableMetadata(
            song = target,
            coverReference = embedding.coverReference,
            writeCover = embedding.writesCover,
            writeLyrics = embedding.writesLyrics
        )
        if (outcome != LocalMediaMetadataWriteOutcome.SUCCESS) return outcome
        return mutations.runSongMetadataMutation {
            val latest = latestSongCopy(song)
            val withOriginals = latest.copy(
                originalLyric = latest.originalLyric ?: prepared.originalLyric,
                originalTranslatedLyric = latest.originalTranslatedLyric ?: prepared.originalTranslatedLyric,
                originalRomanizedLyric = latest.originalRomanizedLyric ?: prepared.originalRomanizedLyric,
                originalCoverUrl = if (latest.originalCoverUrl == base.originalCoverUrl) {
                    target.originalCoverUrl
                } else {
                    latest.originalCoverUrl ?: target.originalCoverUrl
                }
            )
            val updated = withEmbeddedAssets(withOriginals, embedding)
            val repairOutcome = if (latest != base) {
                rewriteTagsEditedDuringEmbedding(updated)
            } else {
                LocalMediaMetadataWriteOutcome.SUCCESS
            }
            // 词图已经写进文件，内存仍要同步；补写失败时把结果交给调用方标记失败，重试会按最新副本重写
            publication.updateSongInAllPlaces(
                originalSong = song.withDetailsOf(latest),
                updatedSong = updated,
                triggerSync = true,
                syncDownloadedMetadata = shouldSyncDownloadedMetadataAfterMetadataUpdate(
                    writeLocalMetadata = true,
                    isLocalSong = true
                ),
                fastLocalUsageSync = true
            )
            repairOutcome
        }
    }

    /**
     * 单曲编辑在全局锁内写文件，可能恰好发生在本次读取副本与写文件之间，
     * 文件里的标题、歌手等随后会被旧副本覆盖；这里在锁内按最新副本补写一次，
     * 刚嵌入的歌词与封面保持不动
     */
    private suspend fun rewriteTagsEditedDuringEmbedding(
        updated: SongItem
    ): LocalMediaMetadataWriteOutcome {
        val outcome = writeLocalEditableMetadata(song = updated, writeCover = false, writeLyrics = false)
        if (outcome != LocalMediaMetadataWriteOutcome.SUCCESS) {
            NPLogger.w(
                "NERI-PlayerManager",
                "rewrite tags edited during embedding failed: outcome=$outcome, song=${updated.name}"
            )
        }
        return outcome
    }

    private suspend fun withEmbeddedAssets(
        latest: SongItem,
        embedding: LocalSongAssetEmbedding
    ): SongItem {
        val withLyrics = if (embedding.writesLyrics) {
            val revision = if (embedding.userEditedLyrics) {
                localRepo().nextUserLyricSyncRevision(latest)
            } else {
                latest.lyricSyncRevision
            }
            latest.withUpdatedLyricsPreservingOriginal(
                newLyrics = embedding.lyrics,
                newTranslatedLyric = embedding.translatedLyrics,
                newRomanizedLyric = embedding.romanizedLyrics,
                // 嵌入现有歌词不改变来源，用户改过的歌词仍要受保护，不能被之后的自动匹配或同步覆盖
                userEdited = embedding.userEditedLyrics || latest.lyricSyncEdited == true,
                revision = revision,
                captureMatchedOriginals = false
            ).withLyricProvenance(embedding)
        } else {
            latest
        }
        if (!embedding.writesCover) return withLyrics
        return withLyrics.copy(
            customCoverUrl = normalizeCustomMetadataValue(embedding.coverReference, withLyrics.coverUrl)
        )
    }

    /** 批量任务可能持续很久，不在播放队列里的歌也要取歌单里的最新副本，避免用批次开始时的快照覆盖期间的编辑 */
    private fun latestSongCopy(song: SongItem): SongItem = sequence {
        yield(queueStore.songMatching(song))
        yield(nowPlaying.currentSong.value)
        localRepo().playlists.value.forEach { yieldAll(it.songs) }
    }.firstOrNull { it?.isSameCopyAs(song) == true } ?: song

    fun songToEdit(song: SongItem): SongItem = queueStore.songToEdit(song, nowPlaying.currentSong.value)

    /** 与单曲编辑一致的原封面来源顺序；备份按歌曲身份只保留第一份，多次替换仍能恢复最初的封面 */
    private suspend fun backupOriginalCoverBeforeEmbedding(song: SongItem): String? {
        if (song.originalCoverUrl == "") return ""
        song.originalCoverUrl?.takeUnless(::isMediaStoreCoverReference)?.let { original ->
            return CustomSongCoverStorage.persistOriginalCover(engine.application, song, original) ?: original
        }
        val discovered = withContext(Dispatchers.IO) {
            sequenceOf(
                { downloads().peekLocalCoverUri(song) },
                { LocalMediaSupport.resolveNearbyCoverUri(engine.application, song) },
                { LocalMediaSupport.peekCachedEmbeddedCoverUri(engine.application, song) },
                { LocalMediaSupport.resolveCoverUri(engine.application, song) }
            ).map { it() }.firstOrNull { reference ->
                !reference.isNullOrBlank() &&
                    !CustomSongCoverStorage.isRemoteReference(reference) &&
                    !isMediaStoreCoverReference(reference)
            }
        }
        return localMetadataBaseline.confirmLocalCoverBaseline(
            song,
            CustomSongCoverStorage.persistOriginalCover(engine.application, song, discovered)
                ?.takeUnless(CustomSongCoverStorage::isRemoteReference)
        )
    }

    private data class LocalMetadataWritePlaybackSnapshot(
        val song: SongItem,
        val index: Int,
        val positionMs: Long,
        val commandSource: PlaybackCommandSource,
        val requestToken: Long,
        val resumePlayback: Boolean
    )

    private suspend fun parkCurrentPlaybackForLocalMetadataWrite(
        targetSong: SongItem
    ): LocalMetadataWritePlaybackSnapshot? = withContext(Dispatchers.Main.immediate) {
        if (!engine.isPlayerInitialized() || queueStore.snapshot().currentIndex !in queueStore.snapshot().playlist.indices) {
            return@withContext null
        }
        val action = resolveLocalMetadataWritePlaybackAction(
            isCurrentSong = port.isCurrentSong(targetSong),
            hasActiveMedia = engine.player.mediaItemCount > 0 ||
                playbackAttempt.pendingMediaLoadActive || playbackAttempt.isPlayJobActive(),
            shouldResumePlayback = engine.player.playWhenReady || engine.player.isPlaying ||
                playbackResume.resumeRequested
        )
        if (action == LocalMetadataWritePlaybackAction.NONE) {
            return@withContext null
        }

        val snapshot = LocalMetadataWritePlaybackSnapshot(
            song = nowPlaying.currentSong.value ?: targetSong,
            index = queueStore.snapshot().currentIndex,
            positionMs = port.resumePositionMs(),
            commandSource = playbackAttempt.commandSource,
            requestToken = playbackAttempt.requestToken,
            resumePlayback = action == LocalMetadataWritePlaybackAction.RELEASE_AND_RESUME
        )
        NPLogger.i(
            "NERI-PlayerManager",
            "release current audio before writing its metadata: id=${targetSong.id}, positionMs=${snapshot.positionMs}, resume=${snapshot.resumePlayback}"
        )
        port.stopPlaybackPreservingQueue(clearMediaUrl = true)
        snapshot.copy(requestToken = playbackAttempt.requestToken)
    }

    private suspend fun resumePlaybackAfterLocalMetadataWrite(
        snapshot: LocalMetadataWritePlaybackSnapshot?
    ) {
        if (snapshot == null) return
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            val queue = queueStore.snapshot()
            // 写文件时停下来的那一份可能离开了队列，同一首歌的另一份不能顶替它接着播
            val stopped = queue.playlist.getOrNull(queue.currentIndex)?.takeIf { it.isSameCopyAs(snapshot.song) }
            if (
                !engine.isPlayerInitialized() ||
                    playbackAttempt.requestToken != snapshot.requestToken ||
                    stopped == null ||
                    !port.isCurrentSong(snapshot.song)
            ) {
                NPLogger.d("NERI-PlayerManager", "skip resume after metadata write: playback changed meanwhile, id=${snapshot.song.id}")
                return@withContext
            }
            port.playAtIndex(
                index = queue.currentIndex,
                resumePositionMs = snapshot.positionMs,
                commandSource = snapshot.commandSource,
                startPaused = !snapshot.resumePlayback,
                allowRememberedLongFormPosition = false
            )
        }
    }

    @Volatile
    private var writeOverrideForTest: ((SongItem, String?, Boolean, Boolean, Boolean) -> LocalMediaMetadataWriteOutcome)? = null

    @VisibleForTesting
    fun replaceWriteForTest(write: ((SongItem, String?, Boolean, Boolean, Boolean) -> LocalMediaMetadataWriteOutcome)?)
        : ((SongItem, String?, Boolean, Boolean, Boolean) -> LocalMediaMetadataWriteOutcome)? =
        writeOverrideForTest.also { writeOverrideForTest = write }

    internal suspend fun writeLocalEditableMetadata(
        song: SongItem,
        coverReference: String? = song.customCoverUrl,
        writeCover: Boolean = coverReference != null,
        writeLyrics: Boolean = false,
        /** false 时保留音频文件里已有的标题和艺人，只写歌词和封面 */
        writeSongInfo: Boolean = true,
        inspectEmbeddedLyrics: (Context, SongItem) -> LocalLyricsScanMetadata? = LocalMediaSupport::inspectEmbeddedLyrics,
        writeMetadata: suspend (Context, SongItem, String?, Boolean, Boolean) -> LocalMediaMetadataWriteOutcome =
            { context, target, cover, updateCover, updateLyrics ->
                LocalMediaSupport.writeEditableMetadata(
                    context, target, cover, updateCover, updateLyrics, writeSongInfo = writeSongInfo
                )
            }
    ): LocalMediaMetadataWriteOutcome {
        writeOverrideForTest?.let { return it(song, coverReference, writeCover, writeLyrics, writeSongInfo) }
        val writableSong = resolveLocalSidecarWriteSong(song, sidecarsOnly = false)
            ?.takeIf { LocalSongSupport.isLocalSong(it, engine.application) }
            .also { if (it == null) NPLogger.w("NERI-PlayerManager", "local metadata write skipped: audio file is not writable, id=${song.id}, song=${song.name}") }
            ?: return LocalMediaMetadataWriteOutcome.NOT_WRITABLE
        val writeSong = if (writeLyrics) {
            completeUnknownLocalWriteLyrics(writableSong, inspectEmbeddedLyrics)
                ?: return LocalMediaMetadataWriteOutcome.FAILED
        } else {
            writableSong
        }
        val playbackSnapshot = parkCurrentPlaybackForLocalMetadataWrite(song)
        return try {
            writeMetadata(engine.application, writeSong, coverReference, writeCover, writeLyrics).also { outcome ->
                NPLogger.d(
                    "NERI-PlayerManager",
                    "local metadata write finished: outcome=$outcome, id=${song.id}, cover=$writeCover, lyrics=$writeLyrics, songInfo=$writeSongInfo"
                )
            }
        } finally {
            resumePlaybackAfterLocalMetadataWrite(playbackSnapshot)
        }
    }

    private suspend fun completeUnknownLocalWriteLyrics(
        song: SongItem,
        inspectEmbeddedLyrics: (Context, SongItem) -> LocalLyricsScanMetadata?
    ): SongItem? {
        val missingOriginal = song.matchedLyric == null && song.originalLyric == null
        val missingTranslated = song.matchedTranslatedLyric == null && song.originalTranslatedLyric == null
        val missingRomanized = song.matchedRomanizedLyric == null && song.originalRomanizedLyric == null
        if (!missingOriginal && !missingTranslated && !missingRomanized) return song
        val embedded = try {
            withContext(Dispatchers.IO) { inspectEmbeddedLyrics(engine.application, song) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w("PlayerManager", "本地回写前未能确认现有歌词，跳过回写: id=${song.id}, song=${song.name}", error)
            null
        }
        if (embedded?.embeddedSourceResolved != true) return null
        // 当前文件里的未知轨只用于本次回写，不能冒充已经丢失的原始恢复数据
        return song.copy(
            matchedLyric = if (missingOriginal) embedded.lyric.orEmpty() else song.matchedLyric,
            matchedTranslatedLyric = if (missingTranslated) embedded.translatedLyric.orEmpty() else song.matchedTranslatedLyric,
            matchedRomanizedLyric = if (missingRomanized) embedded.romanizedLyric.orEmpty() else song.matchedRomanizedLyric
        )
    }

    private suspend fun resolveLocalMetadataWriteReference(
        song: SongItem,
        sidecarsOnly: Boolean
    ): String? {
        val file = if (sidecarsOnly) ResolvedLocalMediaSource.writableSidecarFile(engine.application, song) else null
        val sourceContext = file ?: port.localMediaSourceContext(song)
        val directReference = sourceContext?.reference
        if (directReference != null) {
            return downloads().resolvePermittedLocalPlaybackUri(
                context = engine.application,
                song = song,
                rawLocalReference = directReference,
                sourceContext = sourceContext
            )
        }
        return downloads().getLocalPlaybackUri(engine.application, song)
    }

    /** 要写进文件和侧载的内容。模组改过的歌名和封面只拿来显示，不能写进去 */
    internal suspend fun resolveLocalSidecarWriteSong(song: SongItem, sidecarsOnly: Boolean = true): SongItem? {
        val playbackReference = resolveLocalMetadataWriteReference(song, sidecarsOnly) ?: return null
        return SongLabels.original(song).copy(
            mediaUri = playbackReference,
            localFilePath = if (playbackReference.startsWith('/')) playbackReference else null,
            localFileName = song.localFileName?.takeIf(String::isNotBlank)
                ?: localFileNameFromFileReference(playbackReference)
                ?: sidecarContentFileName(engine.application, playbackReference.toUri())
        )
    }

    internal fun acceptSingleSongWrite(outcome: LocalMediaMetadataWriteOutcome): Boolean {
        if (outcome == LocalMediaMetadataWriteOutcome.SUCCESS) return true
        showLocalEditableMetadataWriteFeedback(outcome, PlayerDownloadedMetadataSyncOutcome.NOT_DOWNLOADED)
        // 侧载已校验并提交，单曲编辑应更新播放队列，批量嵌入仍需确认音频写入成功
        return outcome == LocalMediaMetadataWriteOutcome.SIDECAR_ONLY
    }

    internal fun showLocalEditableMetadataWriteFeedback(
        outcome: LocalMediaMetadataWriteOutcome,
        downloadSyncOutcome: PlayerDownloadedMetadataSyncOutcome
    ) {
        val messageResId = when (outcome) {
            LocalMediaMetadataWriteOutcome.SUCCESS -> when (downloadSyncOutcome) {
                PlayerDownloadedMetadataSyncOutcome.FAILED -> {
                    CoreCommonR.string.local_song_metadata_write_catalog_sync_failed
                }
                else -> CoreCommonR.string.local_song_metadata_write_success
            }
            LocalMediaMetadataWriteOutcome.SIDECAR_ONLY -> {
                CoreCommonR.string.local_song_metadata_write_sidecar_only
            }
            LocalMediaMetadataWriteOutcome.NOT_WRITABLE -> CoreCommonR.string.local_song_metadata_write_not_writable
            LocalMediaMetadataWriteOutcome.UNSUPPORTED_OR_UNREADABLE,
            LocalMediaMetadataWriteOutcome.UNSUPPORTED_EMBEDDED_COVER -> {
                CoreCommonR.string.local_song_metadata_write_unsupported
            }
            LocalMediaMetadataWriteOutcome.FAILED -> CoreCommonR.string.local_song_metadata_write_failed
        }
        runtimeSession.mainScope.launch {
            PlayerFeedback.show(
                context = engine.application,
                message = port.getLocalizedString(messageResId)
            )
        }
    }
}

internal interface LocalSongAssetWriterPort {
    fun isCurrentSong(song: SongItem): Boolean
    fun resumePositionMs(): Long
    fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean)
    fun playAtIndex(index: Int, resumePositionMs: Long = 0L, commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL, forceStartupProtectionFade: Boolean = false, startPaused: Boolean = false, allowRememberedLongFormPosition: Boolean = commandSource == PlaybackCommandSource.LOCAL)
    fun localMediaSourceContext(song: SongItem): ResolvedLocalMediaSource?
    fun getLocalizedString(resId: Int, vararg formatArgs: Any): String
}
