package moe.ouom.neriplayer.core.player.persistence.metadata

import moe.ouom.neriplayer.core.player.persistence.LocalMetadataBaseline
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.metadata.firstUsableLocalCoverReference
import moe.ouom.neriplayer.core.player.metadata.normalizeCustomMetadataValue
import moe.ouom.neriplayer.core.player.metadata.resolveLocalCoverWriteReference
import moe.ouom.neriplayer.core.player.metadata.resolveRestoredBaseCoverUrl
import moe.ouom.neriplayer.core.player.metadata.shouldMaterializeRemoteLocalCover
import moe.ouom.neriplayer.core.player.metadata.shouldSkipSongMetadataMutation
import moe.ouom.neriplayer.core.player.metadata.shouldWriteLocalCoverMetadata
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.media.CustomSongCoverStorage
import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.isMediaStoreCoverReference
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.storage.PlayerDownloadedMetadataSyncOutcome
import moe.ouom.neriplayer.data.model.playback.storage.PlayerMetadataClearRequest as RestorableMetadataClearPolicy

internal enum class EditableMetadataWriteMode {
    APP_ONLY,
    BACKGROUND_LOCAL_WRITE
}

internal fun resolveEditableMetadataWriteMode(
    writeLocalMetadata: Boolean
): EditableMetadataWriteMode {
    return if (writeLocalMetadata) {
        EditableMetadataWriteMode.BACKGROUND_LOCAL_WRITE
    } else {
        EditableMetadataWriteMode.APP_ONLY
    }
}

internal fun shouldPersistLyricsSidecarsSynchronously(
    writeLocalMetadata: Boolean,
    persistLocalSidecars: Boolean
): Boolean {
    return persistLocalSidecars && !writeLocalMetadata
}

internal fun shouldSyncDownloadedMetadataAfterLyricsUpdate(
    writeLocalMetadata: Boolean,
    isLocalSong: Boolean,
    syncDownloadedMetadata: Boolean
): Boolean {
    return syncDownloadedMetadata && (isLocalSong || !writeLocalMetadata)
}

internal fun shouldSyncDownloadedMetadataAfterMetadataUpdate(
    writeLocalMetadata: Boolean,
    isLocalSong: Boolean,
    syncDownloadedMetadata: Boolean = true
): Boolean {
    return syncDownloadedMetadata && (isLocalSong || !writeLocalMetadata)
}

internal fun shouldSyncDownloadedMetadataAfterPlaybackHydration(): Boolean = false

internal class SongCustomMetadata(
    private val engine: PlayerEngineHandles,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val publication: SongMetadataPublication,
    private val assetWriter: LocalSongAssetWriter,
    private val mutations: SongMetadataMutations,
    private val localMetadataBaseline: LocalMetadataBaseline,
    private val localRepo: () -> LocalPlaylistRepository,
    private val downloads: () -> PlayerDownloadAccess,
    private val port: SongCustomMetadataPort
) {
    internal suspend fun updateSongCustomInfoImpl(
        originalSong: SongItem,
        customCoverUrl: String?,
        customName: String?,
        customArtist: String?,
        restoreBaseCover: Boolean = false,
        restoreBaseName: Boolean = false,
        restoreBaseArtist: Boolean = false,
        clearMatchedMetadata: Boolean = false,
        writeLocalMetadata: Boolean = false,
        writeLyrics: Boolean = false,
        persistManualRemoteCover: Boolean = false,
        restoreBaseLyrics: Boolean = false
    ): Boolean = mutations.runSongMetadataMutation {
        NPLogger.d(
            "PlayerManager",
            "updateSongCustomInfo: id=${originalSong.id}, album='${originalSong.album}', customName=${customName?.take(32)}, customArtist=${customArtist?.take(32)}, customCoverUrl=${customCoverUrl?.take(64)}, restoreBase=[$restoreBaseName,$restoreBaseArtist,$restoreBaseCover], clearMatched=$clearMatchedMetadata, stack=[${port.debugStackHint()}]"
        )

        val latestSong = queueStore.snapshot().playlist.firstOrNull { it.sameIdentityAs(originalSong) }
            ?: nowPlaying.currentSong.value?.takeIf { it.sameIdentityAs(originalSong) }
            ?: originalSong
        val currentSong = localMetadataBaseline.preserveLocalSongMetadataOriginals(latestSong, preserveLyrics = writeLyrics)
        val isLocalSong = LocalSongSupport.isLocalSong(currentSong, engine.application)

        val baseName = currentSong.name
        val baseArtist = currentSong.artist
        val cover = prepareCover(currentSong, customCoverUrl, restoreBaseCover, writeLocalMetadata, persistManualRemoteCover, isLocalSong)
            ?: return@runSongMetadataMutation false
        val restoredBaseName = customName.normalizedManualMetadataValue()
            ?: currentSong.originalName
            ?: baseName
        val restoredBaseArtist = customArtist.normalizedManualMetadataValue()
            ?: currentSong.originalArtist
            ?: baseArtist

        val nextBaseName = if (restoreBaseName) restoredBaseName else baseName
        val nextBaseArtist = if (restoreBaseArtist) restoredBaseArtist else baseArtist
        val nextBaseCoverUrl = if (restoreBaseCover) cover.restoredBaseCoverUrl else cover.baseCoverUrl
        val originalName = currentSong.originalName ?: nextBaseName
        val originalArtist = currentSong.originalArtist ?: nextBaseArtist
        val originalCoverUrl = if (restoreBaseCover && isLocalSong) {
            (nextBaseCoverUrl ?: cover.preservedOriginalCoverUrl)
                ?.takeUnless(CustomSongCoverStorage::isRemoteReference)
        } else {
            cover.preservedOriginalCoverUrl ?: nextBaseCoverUrl
        }

        val normalizedCustomName = if (restoreBaseName) {
            null
        } else {
            normalizeCustomMetadataValue(
                desiredValue = customName,
                baseValue = baseName
            )
        }
        val normalizedCustomArtist = if (restoreBaseArtist) {
            null
        } else {
            normalizeCustomMetadataValue(
                desiredValue = customArtist,
                baseValue = baseArtist
            )
        }
        val normalizedCustomCoverUrl = if (restoreBaseCover) {
            null
        } else {
            normalizeCustomMetadataValue(
                desiredValue = cover.requestedCoverReference,
                baseValue = cover.baseCoverUrl
            )
        }

        val updatedSong = currentSong.copy(
            name = nextBaseName,
            artist = nextBaseArtist,
            coverUrl = nextBaseCoverUrl,
            customName = normalizedCustomName,
            customArtist = normalizedCustomArtist,
            customCoverUrl = normalizedCustomCoverUrl,
            originalName = originalName,
            originalArtist = originalArtist,
            originalCoverUrl = originalCoverUrl,
            lyricSyncEdited = if (restoreBaseLyrics || clearMatchedMetadata) false else currentSong.lyricSyncEdited,
            lyricSyncRevision = if (restoreBaseLyrics || clearMatchedMetadata) {
                localRepo().nextUserLyricSyncRevision(currentSong)
            } else currentSong.lyricSyncRevision,
            matchedLyricSource = if (clearMatchedMetadata) null else currentSong.matchedLyricSource,
            matchedSongId = if (clearMatchedMetadata) null else currentSong.matchedSongId
        )

        if (shouldSkipSongMetadataMutation(
                currentSong, updatedSong, writeLyrics,
                writeLocalMetadata = writeLocalMetadata && isLocalSong
            )) {
            NPLogger.d("PlayerManager", "skip unchanged song metadata mutation")
            return@runSongMetadataMutation true
        }

        if (isLocalSong && !writeLocalChange(updatedSong, cover, writeLocalMetadata, writeLyrics)) {
            return@runSongMetadataMutation false
        }

        publication.updateSongInAllPlaces(
            originalSong = originalSong,
            updatedSong = updatedSong,
            triggerSync = true,
            syncDownloadedMetadata = shouldSyncDownloadedMetadataAfterMetadataUpdate(
                writeLocalMetadata = writeLocalMetadata,
                isLocalSong = isLocalSong
            ),
            fastLocalUsageSync = true,
            clearRestorableOverrides = RestorableMetadataClearPolicy(
                title = restoreBaseName,
                artist = restoreBaseArtist,
                cover = restoreBaseCover,
                lyrics = restoreBaseLyrics || clearMatchedMetadata
            )
        )
        true
    }

    private data class PreparedCustomCover(
        val baseCoverUrl: String?,
        val requestedCoverReference: String?,
        val preservedOriginalCoverUrl: String?,
        val restoredBaseCoverUrl: String?,
        val coverWriteReference: String?,
        val shouldWriteCoverToAudio: Boolean
    )

    private data class CoverBaseline(
        val coverChanged: Boolean,
        val discoveredLocalCoverUrl: String?,
        val preservedOriginalCoverUrl: String?
    )

    private suspend fun prepareCover(
        currentSong: SongItem,
        customCoverUrl: String?,
        restoreBaseCover: Boolean,
        writeLocalMetadata: Boolean,
        persistManualRemoteCover: Boolean,
        isLocalSong: Boolean
    ): PreparedCustomCover? {
        val baseCoverUrl = currentSong.coverUrl
            ?.takeUnless { CustomSongCoverStorage.isDirectoryReference(it) }
            ?.takeUnless(::isMediaStoreCoverReference)
        val existingOriginalCoverUrl = currentSong.originalCoverUrl
            ?.takeUnless { CustomSongCoverStorage.isDirectoryReference(it) }
            ?.takeUnless(::isMediaStoreCoverReference)
        val requestedCoverInput = customCoverUrl
            .normalizedManualMetadataValue()
            ?.takeUnless { CustomSongCoverStorage.isDirectoryReference(it) }
            ?.takeUnless(::isMediaStoreCoverReference)
        val requestedCoverReference = requestedCoverInput?.let { reference ->
            if (
                shouldMaterializeRemoteLocalCover(
                    isLocalSong = isLocalSong,
                    requestedCoverReference = reference,
                    restoreBaseCover = restoreBaseCover,
                    persistManualRemoteCover = persistManualRemoteCover
                )
            ) {
                CustomSongCoverStorage.persistManuallySelectedRemoteCover(
                    context = engine.application,
                    sourceUrl = reference
                ) ?: return null
            } else {
                reference
            }
        }
        val original = preserveCoverBaseline(
            currentSong, baseCoverUrl, existingOriginalCoverUrl, requestedCoverReference,
            restoreBaseCover, writeLocalMetadata, isLocalSong
        )
        val restoredBaseCoverUrl = if (restoreBaseCover) {
            resolveRestoredBaseCoverUrl(
                originalCoverUrl = original.preservedOriginalCoverUrl ?: existingOriginalCoverUrl,
                baseCoverUrl = baseCoverUrl,
                currentCustomCoverUrl = currentSong.customCoverUrl
                    ?.takeUnless { CustomSongCoverStorage.isDirectoryReference(it) }
                    ?: requestedCoverReference,
                preferredLocalCoverUrl = original.discoveredLocalCoverUrl
                    ?: requestedCoverReference
                        ?.takeUnless(CustomSongCoverStorage::isRemoteReference),
                requestedRestoreCoverUrl = requestedCoverReference,
                localOnly = isLocalSong
            )
        } else {
            customCoverUrl.normalizedManualMetadataValue()
                ?: original.preservedOriginalCoverUrl
        }
        val coverWriteReference = resolveLocalCoverWriteReference(
            restoreBaseCover = restoreBaseCover,
            requestedCoverReference = requestedCoverReference,
            restoredBaseCoverReference = restoredBaseCoverUrl
        )
        // null is a deliberate clear when the user restores or removes a cover
        val shouldWriteCoverToAudio = original.coverChanged ||
            (writeLocalMetadata && requestedCoverReference != null) ||
            (writeLocalMetadata && isLocalSong && currentSong.originalCoverUrl == "" &&
                requestedCoverReference == null && currentSong.customCoverUrl.isNullOrBlank() &&
                baseCoverUrl.isNullOrBlank())

        return PreparedCustomCover(
            baseCoverUrl, requestedCoverReference, original.preservedOriginalCoverUrl, restoredBaseCoverUrl,
            coverWriteReference, shouldWriteCoverToAudio
        )
    }

    private suspend fun preserveCoverBaseline(
        currentSong: SongItem,
        baseCoverUrl: String?,
        existingOriginalCoverUrl: String?,
        requestedCoverReference: String?,
        restoreBaseCover: Boolean,
        writeLocalMetadata: Boolean,
        isLocalSong: Boolean
    ): CoverBaseline {
        // 侧载封面是本地歌曲的应用内持久化格式, 不应依赖是否回写嵌入元信息
        val coverChanged = shouldWriteLocalCoverMetadata(
            restoreBaseCover = restoreBaseCover,
            nextCustomCover = requestedCoverReference,
            previousCustomCover = currentSong.customCoverUrl
        )
        val lightweightOriginalCoverUrl = existingOriginalCoverUrl
            ?.takeIf { it != currentSong.customCoverUrl }
            ?: baseCoverUrl?.takeIf { it != currentSong.customCoverUrl }
        val shouldResolveLocalCover = isLocalSong &&
            (coverChanged || restoreBaseCover)
        val discoveredLocalCoverUrl = if (shouldResolveLocalCover) {
            firstUsableLocalCoverReference(
                // 下载歌曲的 Covers 侧载是本地恢复的第一来源, 不要让远程标签覆盖它
                { downloads().peekLocalCoverUri(currentSong) },
                { LocalMediaSupport.resolveNearbyCoverUri(engine.application, currentSong) },
                { LocalMediaSupport.peekCachedEmbeddedCoverUri(engine.application, currentSong) },
                { LocalMediaSupport.resolveCoverUri(engine.application, currentSong) }
            )
        } else {
            null
        }
        val legacyOriginalCoverUrl = if (coverChanged && isLocalSong) {
            CustomSongCoverStorage.resolveLegacyOriginalCoverReference(
                context = engine.application,
                song = currentSong,
                references = listOf(
                    currentSong.originalCoverUrl,
                    currentSong.coverUrl
                )
            )
        } else {
            null
        }
        val originalCoverReference = if (coverChanged && isLocalSong) {
            if (writeLocalMetadata) {
                discoveredLocalCoverUrl ?: lightweightOriginalCoverUrl
            } else {
                existingOriginalCoverUrl
                    ?.takeIf { reference ->
                        LocalSongSupport.isLocalMediaUri(reference) &&
                            reference != currentSong.customCoverUrl
                    }
                    ?: legacyOriginalCoverUrl
                    ?: discoveredLocalCoverUrl
                    ?: lightweightOriginalCoverUrl
            }
        } else {
            null
        }
        val preservedOriginalCoverUrl = if (existingOriginalCoverUrl == "") {
            ""
        } else if (coverChanged && isLocalSong) {
            if (restoreBaseCover) {
                existingOriginalCoverUrl
            } else {
                localMetadataBaseline.confirmLocalCoverBaseline(
                    currentSong,
                    legacyOriginalCoverUrl ?: CustomSongCoverStorage.persistOriginalCover(
                        context = engine.application,
                        song = currentSong,
                        reference = originalCoverReference
                    ) ?: existingOriginalCoverUrl
                )
            }
        } else {
            existingOriginalCoverUrl
        }
        return CoverBaseline(coverChanged, discoveredLocalCoverUrl, preservedOriginalCoverUrl)
    }

    private suspend fun writeLocalChange(
        updatedSong: SongItem,
        cover: PreparedCustomCover,
        writeLocalMetadata: Boolean,
        writeLyrics: Boolean
    ): Boolean {
        if (writeLocalMetadata) {
            val localWriteOutcome = assetWriter.writeLocalEditableMetadata(
                song = updatedSong,
                coverReference = cover.coverWriteReference,
                writeCover = cover.shouldWriteCoverToAudio,
                writeLyrics = writeLyrics
            )
            if (localWriteOutcome != LocalMediaMetadataWriteOutcome.SUCCESS) {
                assetWriter.showLocalEditableMetadataWriteFeedback(
                    outcome = localWriteOutcome,
                    downloadSyncOutcome =
                        PlayerDownloadedMetadataSyncOutcome.NOT_DOWNLOADED
                )
                return false
            }
        } else {
            val sidecarSong = assetWriter.resolveLocalSidecarWriteSong(updatedSong)
            if (sidecarSong == null) {
                assetWriter.showLocalEditableMetadataWriteFeedback(
                    outcome = LocalMediaMetadataWriteOutcome.NOT_WRITABLE,
                    downloadSyncOutcome =
                        PlayerDownloadedMetadataSyncOutcome.NOT_DOWNLOADED
                )
                return false
            }
            val metadataSidecarWritten = LocalMediaSupport.writeLocalMetadataSidecar(
                context = engine.application,
                song = sidecarSong,
                writeLyrics = writeLyrics,
                coverReference = cover.coverWriteReference.takeIf { cover.shouldWriteCoverToAudio },
                clearCoverReference = cover.shouldWriteCoverToAudio &&
                    cover.coverWriteReference.isNullOrBlank()
            )
            if (!metadataSidecarWritten) {
                NPLogger.w(
                    "PlayerManager",
                    "本地侧载元数据写入未完成"
                )
                assetWriter.showLocalEditableMetadataWriteFeedback(
                    outcome = LocalMediaMetadataWriteOutcome.FAILED,
                    downloadSyncOutcome =
                        PlayerDownloadedMetadataSyncOutcome.NOT_DOWNLOADED
                )
                return false
            }
        }

        return true
    }

    private fun String?.normalizedManualMetadataValue(): String? {
        return this?.trim()?.takeIf { it.isNotBlank() }
    }
}

internal interface SongCustomMetadataPort {
    fun debugStackHint(): String
}
