package moe.ouom.neriplayer.core.player.persistence.metadata

import moe.ouom.neriplayer.core.player.persistence.LocalMetadataBaseline
import moe.ouom.neriplayer.core.player.persistence.PlaybackLyricOverrideProjection
import moe.ouom.neriplayer.core.player.persistence.PlaybackStatePersistRequest
import moe.ouom.neriplayer.core.player.persistence.PlayerStatePersistence
import moe.ouom.neriplayer.core.player.persistence.applyFilteredPlaybackLyricOverrides
import moe.ouom.neriplayer.core.player.persistence.playbackLyricIdentityKeys
import moe.ouom.neriplayer.core.player.persistence.recordUserLyricEditThenPublish
import moe.ouom.neriplayer.core.player.persistence.withOriginalLyricsFrom
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.metadata.withUpdatedLyricsPreservingOriginal
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.sync.toLegacyLyricRecoveryCandidateOrNull
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage

internal class SongLyricPersistence(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val persistence: PlayerStatePersistence,
    private val assetWriter: LocalSongAssetWriter,
    private val mutations: SongMetadataMutations,
    private val localMetadataBaseline: LocalMetadataBaseline,
    private val localRepo: () -> LocalPlaylistRepository,
    private val downloads: () -> PlayerDownloadAccess,
    private val repositories: () -> PlayerRepositoryDependencies,
    private val port: SongLyricPersistencePort
) {
    internal suspend fun updateSongLyricsImpl(
        songToUpdate: SongItem,
        newLyrics: String?
    ) = mutations.runSongMetadataMutation {
        NPLogger.d(
            "NERI-PlayerManager",
            "updateSongLyrics: song=${songToUpdate.name}, id=${songToUpdate.id}, lyricLength=${newLyrics?.length ?: 0}"
        )
        val latestQueueSong = queueStore.snapshot().playlist.firstOrNull { it.sameIdentityAs(songToUpdate) }
            ?: nowPlaying.currentSong.value?.takeIf { it.sameIdentityAs(songToUpdate) }
            ?: songToUpdate
        val currentSong = localMetadataBaseline.preserveLocalSongMetadataOriginals(latestQueueSong)
        val captureMatchedOriginals = !LocalSongSupport.isLocalSong(currentSong, engine.application)
        recordUserLyricEditThenPublish(
            prepare = {
                currentSong.withUpdatedLyricsPreservingOriginal(
                    newLyrics = newLyrics,
                    revision = localRepo().nextUserLyricSyncRevision(currentSong),
                    captureMatchedOriginals = captureMatchedOriginals
                )
            },
            record = localRepo()::recordLyricSyncState
        ) { updatedSong ->
            val revision = updatedSong.lyricSyncRevision
            queueStore.updateSongMatching(songToUpdate) { current ->
                current.withOriginalLyricsFrom(updatedSong).withUpdatedLyricsPreservingOriginal(
                    newLyrics = newLyrics,
                    revision = revision,
                    captureMatchedOriginals = captureMatchedOriginals
                )
            }

            if (port.isCurrentSong(songToUpdate)) {
                port.setCurrentSongForPlayback(
                    nowPlaying.currentSong.value?.withOriginalLyricsFrom(updatedSong)?.withUpdatedLyricsPreservingOriginal(
                        newLyrics = newLyrics,
                        revision = revision,
                        captureMatchedOriginals = captureMatchedOriginals
                    )
                )
            }

            val latestSong = queueStore.snapshot().playlist.firstOrNull { it.sameIdentityAs(songToUpdate) }
            if (latestSong != null) {
                runLocalPlaylistMutationSafely("updateSongLyrics") {
                    withContext(Dispatchers.IO) {
                        localRepo().updateSongMetadata(
                            originalSong = songToUpdate,
                            newSongInfo = latestSong,
                            triggerSync = true
                        )
                    }
                }
                downloads().syncDownloadedSongMetadataNow(latestSong)
                repositories().playHistoryRepo.updateSongMetadata(songToUpdate, latestSong)
                repositories().playlistUsageRepo.syncLocalEntries(
                    playlists = localRepo().playlists.value,
                    localFilesCoverCandidates = downloads().downloadedSongs(),
                    resolveLocalMetadataFallback = false
                )
            }

            persistence.persistStateImpl()
        }
    }

    internal suspend fun updateSongTranslatedLyricsImpl(
        songToUpdate: SongItem,
        newTranslatedLyrics: String?
    ) = mutations.runSongMetadataMutation {
        NPLogger.d(
            "NERI-PlayerManager",
            "updateSongTranslatedLyrics: song=${songToUpdate.name}, id=${songToUpdate.id}, translatedLength=${newTranslatedLyrics?.length ?: 0}"
        )
        val latestQueueSong = queueStore.snapshot().playlist.firstOrNull { it.sameIdentityAs(songToUpdate) }
            ?: nowPlaying.currentSong.value?.takeIf { it.sameIdentityAs(songToUpdate) }
            ?: songToUpdate
        val currentSong = localMetadataBaseline.preserveLocalSongMetadataOriginals(latestQueueSong)
        val captureMatchedOriginals = !LocalSongSupport.isLocalSong(currentSong, engine.application)
        recordUserLyricEditThenPublish(
            prepare = {
                currentSong.withUpdatedLyricsPreservingOriginal(
                    newTranslatedLyric = newTranslatedLyrics,
                    revision = localRepo().nextUserLyricSyncRevision(currentSong),
                    captureMatchedOriginals = captureMatchedOriginals
                )
            },
            record = localRepo()::recordLyricSyncState
        ) { updatedSong ->
            val revision = updatedSong.lyricSyncRevision
            queueStore.updateSongMatching(songToUpdate) { current ->
                current.withOriginalLyricsFrom(updatedSong).withUpdatedLyricsPreservingOriginal(
                    newTranslatedLyric = newTranslatedLyrics,
                    revision = revision,
                    captureMatchedOriginals = captureMatchedOriginals
                )
            }

            if (port.isCurrentSong(songToUpdate)) {
                port.setCurrentSongForPlayback(
                    nowPlaying.currentSong.value?.withOriginalLyricsFrom(updatedSong)?.withUpdatedLyricsPreservingOriginal(
                        newTranslatedLyric = newTranslatedLyrics,
                        revision = revision,
                        captureMatchedOriginals = captureMatchedOriginals
                    )
                )
            }

            val latestSong = queueStore.snapshot().playlist.firstOrNull { it.sameIdentityAs(songToUpdate) }
            if (latestSong != null) {
                runLocalPlaylistMutationSafely("updateSongTranslatedLyrics") {
                    withContext(Dispatchers.IO) {
                        localRepo().updateSongMetadata(
                            originalSong = songToUpdate,
                            newSongInfo = latestSong,
                            triggerSync = true
                        )
                    }
                }
                downloads().syncDownloadedSongMetadataNow(latestSong)
                repositories().playHistoryRepo.updateSongMetadata(songToUpdate, latestSong)
                repositories().playlistUsageRepo.syncLocalEntries(
                    playlists = localRepo().playlists.value,
                    localFilesCoverCandidates = downloads().downloadedSongs()
                )
            }

            persistence.persistStateImpl()
        }
    }

    internal suspend fun updateSongLyricsAndTranslationImpl(
        songToUpdate: SongItem,
        newLyrics: String?,
        newTranslatedLyrics: String?,
        newRomanizedLyrics: String? = null,
        writeLocalMetadata: Boolean = false,
        persistLocalSidecars: Boolean = true,
        syncDownloadedMetadata: Boolean = true,
        userEdited: Boolean = true
    ): Boolean = mutations.runSongMetadataMutation {
        val latestQueueSong = queueStore.snapshot().playlist
            .firstOrNull { it.sameIdentityAs(songToUpdate) }
            ?: nowPlaying.currentSong.value?.takeIf { it.sameIdentityAs(songToUpdate) }
            ?: songToUpdate
        val currentQueueSong = if (userEdited) {
            localMetadataBaseline.preserveLocalSongMetadataOriginals(latestQueueSong)
        } else {
            latestQueueSong
        }
        val captureMatchedOriginals = !userEdited || !LocalSongSupport.isLocalSong(currentQueueSong, engine.application)
        val effectiveLyrics = newLyrics ?: currentQueueSong.matchedLyric
        val effectiveTranslatedLyrics = newTranslatedLyrics
            ?: currentQueueSong.matchedTranslatedLyric
        val effectiveRomanizedLyrics = newRomanizedLyrics
            ?: currentQueueSong.matchedRomanizedLyric
        val revision = if (userEdited) localRepo().nextUserLyricSyncRevision(currentQueueSong)
            else currentQueueSong.lyricSyncRevision

        val lyricsChanged = effectiveLyrics != currentQueueSong.matchedLyric ||
            effectiveTranslatedLyrics != currentQueueSong.matchedTranslatedLyric ||
            effectiveRomanizedLyrics != currentQueueSong.matchedRomanizedLyric
        if (!lyricsChanged && !writeLocalMetadata && currentQueueSong.lyricSyncEdited == userEdited) {
            val localSidecarRepairRequired =
                LocalSongSupport.isLocalSong(currentQueueSong, engine.application) &&
                persistLocalSidecars &&
                LocalMediaSupport.needsLyricSidecarRepair(
                    context = engine.application,
                    song = currentQueueSong
                )
            if (!localSidecarRepairRequired) {
                NPLogger.d("PlayerManager", "skip unchanged lyric sidecar mutation")
                return@runSongMetadataMutation true
            }
            NPLogger.d("PlayerManager", "rebuild missing lyric sidecars")
        }

        val updatedSong = currentQueueSong.withUpdatedLyricsPreservingOriginal(
            newLyrics = effectiveLyrics,
            newTranslatedLyric = effectiveTranslatedLyrics,
            newRomanizedLyric = effectiveRomanizedLyrics,
            userEdited = userEdited,
            revision = revision,
            captureMatchedOriginals = captureMatchedOriginals
        )
        val isLocalSong = LocalSongSupport.isLocalSong(updatedSong, engine.application)
        val sidecarsWritten = writeLyricSidecars(updatedSong, isLocalSong, writeLocalMetadata, persistLocalSidecars)
        if (!sidecarsWritten) {
            NPLogger.w(
                "PlayerManager",
                "本地歌词写入未完成: song=${updatedSong.name}, " +
                    "sidecars=$sidecarsWritten"
            )
            return@runSongMetadataMutation false
        }

        // 编辑或恢复记录先落盘，用户立即删歌也不能使其它设备的旧歌词回流
        localRepo().recordLyricSyncState(updatedSong)

        val updatedQueueSong = queueStore.updateSongMatching(songToUpdate) { current ->
            current.withOriginalLyricsFrom(updatedSong).withUpdatedLyricsPreservingOriginal(
                newLyrics = effectiveLyrics,
                newTranslatedLyric = effectiveTranslatedLyrics,
                newRomanizedLyric = effectiveRomanizedLyrics,
                userEdited = userEdited,
                revision = revision,
                captureMatchedOriginals = captureMatchedOriginals
            )
        }
        if (updatedQueueSong != null) {
            NPLogger.d("PlayerManager", "Queue song lyrics updated")
        }
        val activeSong = nowPlaying.currentSong.value?.takeIf { it.sameIdentityAs(songToUpdate) }
        if (activeSong != null) {
            port.setCurrentSongForPlayback(
                activeSong.withOriginalLyricsFrom(updatedSong).withUpdatedLyricsPreservingOriginal(
                    newLyrics = effectiveLyrics,
                    newTranslatedLyric = effectiveTranslatedLyrics,
                    newRomanizedLyric = effectiveRomanizedLyrics,
                    userEdited = userEdited,
                    revision = revision,
                    captureMatchedOriginals = captureMatchedOriginals
                )
            )
        }

        val latestSong = updatedQueueSong
            ?: updatedSong.takeIf { it.sameIdentityAs(songToUpdate) }
        if (latestSong == null) {
            NPLogger.w("PlayerManager", "歌词更新后未找到最新歌曲副本")
            return@runSongMetadataMutation false
        }

        // queue/current-song state is published immediately; catalog fanout stays off the editor's critical path
        syncLyricsToCatalogAsync(songToUpdate, latestSong, writeLocalMetadata, isLocalSong, syncDownloadedMetadata)
        NPLogger.d("PlayerManager", "updateSongLyricsAndTranslation completed")
        true
    }

    private suspend fun writeLyricSidecars(
        updatedSong: SongItem,
        isLocalSong: Boolean,
        writeLocalMetadata: Boolean,
        persistLocalSidecars: Boolean
    ): Boolean {
        return if (isLocalSong && writeLocalMetadata) {
            val sidecarSong = assetWriter.resolveLocalSidecarWriteSong(updatedSong)
            if (sidecarSong == null) {
                false
            } else {
                runCatching {
                    assetWriter.writeLocalEditableMetadata(
                        song = sidecarSong,
                        coverReference = sidecarSong.customCoverUrl,
                        writeCover = false,
                        writeLyrics = true
                    ) == LocalMediaMetadataWriteOutcome.SUCCESS
                }.getOrElse { error ->
                    NPLogger.w(
                        "PlayerManager",
                        "本地歌词与嵌入元数据同步写入失败: id=${sidecarSong.id}, song=${sidecarSong.name}",
                        error
                    )
                    false
                }
            }
        } else if (
            isLocalSong && shouldPersistLyricsSidecarsSynchronously(
                writeLocalMetadata = writeLocalMetadata,
                persistLocalSidecars = persistLocalSidecars
            )
        ) {
            val sidecarSong = assetWriter.resolveLocalSidecarWriteSong(updatedSong)
            if (sidecarSong == null) {
                false
            } else {
                try {
                    LocalMediaSupport.writeLocalLyricsSidecars(
                        context = engine.application,
                        song = sidecarSong,
                        persistMetadata = true
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    NPLogger.w(
                        "PlayerManager",
                        "本地歌词侧载写入失败: id=${sidecarSong.id}, song=${sidecarSong.name}",
                        error
                    )
                    false
                }
            }
        } else {
            true
        }
    }

    private fun syncLyricsToCatalogAsync(
        songToUpdate: SongItem,
        latestSong: SongItem,
        writeLocalMetadata: Boolean,
        isLocalSong: Boolean,
        syncDownloadedMetadata: Boolean
    ) {
        runtimeSession.ioScope.launch {
            mutations.runSongMetadataMutation {
                runCatching {
                    runLocalPlaylistMutationSafely("updateSongLyricsAndTranslation") {
                        withContext(Dispatchers.IO) {
                            localRepo().updateSongMetadata(
                                originalSong = songToUpdate,
                                newSongInfo = latestSong,
                                triggerSync = true
                            )
                        }
                    }
                    if (
                        shouldSyncDownloadedMetadataAfterLyricsUpdate(
                            writeLocalMetadata = writeLocalMetadata,
                            isLocalSong = isLocalSong,
                            syncDownloadedMetadata = syncDownloadedMetadata
                        )
                    ) {
                        downloads().syncDownloadedSongMetadata(latestSong)
                    }
                    repositories().playHistoryRepo.updateSongMetadata(songToUpdate, latestSong)
                    repositories().playlistUsageRepo.syncLocalEntries(
                        playlists = localRepo().playlists.value,
                        localFilesCoverCandidates = downloads().downloadedSongs(),
                        resolveLocalMetadataFallback = false
                    )
                    persistence.persistStateImpl()
                    NPLogger.d(
                        "PlayerManager",
                        "歌词更新已同步到本地仓库: id=${latestSong.id}, " +
                            "lyricLength=${latestSong.matchedLyric?.length}, " +
                            "translatedLength=${latestSong.matchedTranslatedLyric?.length}"
                    )
                }.onFailure { error ->
                    NPLogger.e(
                        "PlayerManager",
                        "歌词更新后台同步失败: id=${latestSong.id}, song=${latestSong.name}, isLocal=$isLocalSong",
                        error
                    )
                }
            }
        }
    }

    private data class PlaybackLyricTargets(
        val current: SongItem?, val active: List<SongItem>, val shuffle: List<SongItem>?
    ) {
        fun hasSameReferences(other: PlaybackLyricTargets): Boolean =
            current === other.current && active === other.active && shuffle === other.shuffle
    }

    private fun captureLyricTargets(): PlaybackLyricTargets {
        val session = queueStore.sessionSnapshot()
        return PlaybackLyricTargets(nowPlaying.currentSong.value, session.queue.playlist, session.shuffleRestore?.playlist)
    }

    private fun projectCommittedLyrics(projection: PlaybackLyricOverrideProjection): PlaybackStatePersistRequest? {
        val current = nowPlaying.currentSong.value
        val updatedCurrent = current?.let(projection::song)
        val queueChanged = queueStore.projectSongs(projection::playlist)
        val currentChanged = updatedCurrent !== current
        if (currentChanged) port.setCurrentSongForPlayback(updatedCurrent)
        return if (queueChanged || currentChanged) persistence.prepareStatePersist() else null
    }

    internal suspend fun applyCommittedLyricOverrides(storage: SecureTokenStorage) = mutations.runSongMetadataMutation {
        val readContext = coroutineContext
        applyFilteredPlaybackLyricOverrides(
            readTargets = { withContext(Dispatchers.Main.immediate) { captureLyricTargets() } },
            identityKeys = { playbackLyricIdentityKeys(it.current, it.active, it.shuffle) },
            readOverrides = { keys -> storage.getLyricOverridesForIdentityKeys(keys) { readContext.ensureActive() } },
            applyIfCurrent = { expected, projection ->
                // 先耐久保存旧全文，再确认同一组引用并应用已提交的远端版本
                withContext(Dispatchers.IO) {
                    val legacy = mutableListOf<moe.ouom.neriplayer.data.model.sync.SyncSong>()
                    playbackLyricIdentityKeys(expected.current, expected.active, expected.shuffle) {
                        it.toLegacyLyricRecoveryCandidateOrNull()?.let(legacy::add)
                    }
                    storage.retainLegacyLyricCandidates(legacy)
                }
                var request: PlaybackStatePersistRequest? = null
                val applied = withContext(Dispatchers.Main.immediate) commit@{
                    if (!expected.hasSameReferences(captureLyricTargets())) return@commit false
                    request = projectCommittedLyrics(projection)
                    true
                }
                // 这里只保存播放状态，不调用仓库的用户修改入口，也不增加同步 mutation
                val persistRequest = request
                if (applied && persistRequest != null) {
                    persistence.persistStateNow(persistRequest, reason = "committed_lyric_override")
                }
                applied
            }
        )
    }
}

internal interface SongLyricPersistencePort {
    fun isCurrentSong(song: SongItem): Boolean
    fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean = true)
}
