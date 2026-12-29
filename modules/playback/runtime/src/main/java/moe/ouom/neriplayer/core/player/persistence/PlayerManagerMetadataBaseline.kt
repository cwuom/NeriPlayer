package moe.ouom.neriplayer.core.player.persistence

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.samePlaybackSourceAs
import moe.ouom.neriplayer.data.local.media.CustomSongCoverStorage
import moe.ouom.neriplayer.data.local.media.curation.LocalCoverBaselineInspector
import moe.ouom.neriplayer.data.local.media.LocalLyricsScanMetadata
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.LocalMetadataSidecar
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.isMediaStoreCoverReference
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles

internal fun SongItem.withLocalMetadataOriginals(
    metadata: LocalMetadataSidecar?,
    lyrics: LocalLyricsScanMetadata?
): SongItem {
    val canCaptureLocalLyrics = lyricSyncEdited != true
    val resolvedLyrics = lyrics?.takeIf { canCaptureLocalLyrics && it.sourceResolved }
    return copy(
        originalName = metadata?.originalName ?: originalName,
        originalArtist = metadata?.originalArtist ?: originalArtist,
        originalCoverUrl = metadata?.originalCoverUrl ?: originalCoverUrl,
        originalLyric = metadata?.originalLyric ?: originalLyric
            ?: resolvedLyrics?.originalLyricBaseline
            ?: matchedLyric.takeIf { canCaptureLocalLyrics && metadata?.hasLyricOverride != true && it == "" },
        originalTranslatedLyric = metadata?.originalTranslatedLyric ?: originalTranslatedLyric
            ?: resolvedLyrics?.translatedLyricBaseline
            ?: matchedTranslatedLyric.takeIf { canCaptureLocalLyrics && metadata?.hasTranslatedLyricOverride != true && it == "" },
        originalRomanizedLyric = metadata?.originalRomanizedLyric ?: originalRomanizedLyric
            ?: resolvedLyrics?.romanizedLyricBaseline
            ?: matchedRomanizedLyric.takeIf { canCaptureLocalLyrics && metadata?.hasRomanizedLyricOverride != true && it == "" }
    )
}

/** 同一首歌的另一份有自己的原始歌词，不能拿 [baseline] 的盖掉 */
internal fun SongItem.withOriginalLyricsFrom(baseline: SongItem): SongItem = if (!samePlaybackSourceAs(baseline)) this else copy(
    originalLyric = baseline.originalLyric ?: originalLyric,
    originalTranslatedLyric = baseline.originalTranslatedLyric ?: originalTranslatedLyric,
    originalRomanizedLyric = baseline.originalRomanizedLyric ?: originalRomanizedLyric
)

internal class LocalMetadataBaseline(
    private val engine: PlayerEngineHandles,
    private val port: LocalMetadataBaselinePort
) {
    suspend fun confirmLocalCoverBaseline(song: SongItem, reference: String?): String? =
        reference ?: withContext(Dispatchers.IO) {
            "".takeIf { LocalCoverBaselineInspector.hasConfirmedNoOriginalCover(engine.application, song) }
        }

    suspend fun preserveLocalSongMetadataOriginals(
        song: SongItem,
        preserveCover: Boolean = false,
        preserveLyrics: Boolean = true
    ): SongItem = withContext(Dispatchers.IO) {
        if (!LocalSongSupport.isLocalSong(song, engine.application)) return@withContext song
        val localSong = port.resolveLocalSidecarWriteSong(song) ?: song
        val metadata = LocalMediaSupport.readLocalMetadataSidecarFast(engine.application, localSong)
        val lyrics = if (
            preserveLyrics &&
            song.lyricSyncEdited != true &&
            (song.originalLyric == null || song.originalTranslatedLyric == null ||
                song.originalRomanizedLyric == null)
        ) {
            try {
                LocalMediaSupport.inspectLyricsFast(
                    context = engine.application,
                    song = localSong,
                    includeStoredFallback = false,
                    forceRefresh = true
                )
            } catch (error: SecurityException) {
                NPLogger.w("PlayerManager", "本地原始歌词读取权限不可用: id=${song.id}, song=${song.name}", error)
                null
            }
        } else {
            null
        }
        val prepared = song.withLocalMetadataOriginals(metadata, lyrics)
        if (!preserveCover || prepared.originalCoverUrl == "") return@withContext prepared
        val originalCover = prepared.originalCoverUrl
            ?.takeUnless(::isMediaStoreCoverReference)
            ?: LocalMediaSupport.resolveNearbyCoverUri(engine.application, localSong)
            ?: LocalMediaSupport.peekCachedEmbeddedCoverUri(engine.application, localSong)
            ?: LocalMediaSupport.resolveCoverUri(engine.application, localSong)
            ?: prepared.coverUrl?.takeUnless(::isMediaStoreCoverReference)
        val preservedCover = CustomSongCoverStorage.persistOriginalCover(
            context = engine.application,
            song = song,
            reference = originalCover
        )
        prepared.copy(originalCoverUrl = confirmLocalCoverBaseline(localSong, preservedCover ?: prepared.originalCoverUrl))
    }
}

internal interface LocalMetadataBaselinePort {
    suspend fun resolveLocalSidecarWriteSong(song: SongItem): SongItem?
}
