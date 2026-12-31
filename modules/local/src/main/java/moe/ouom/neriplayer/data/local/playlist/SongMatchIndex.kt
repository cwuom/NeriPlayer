package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.remoteDownloadIdentityOrNull
import moe.ouom.neriplayer.data.local.audioimport.withMatchedLyricsFrom
import moe.ouom.neriplayer.data.local.audioimport.withMatchedLyricsOf
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.isMediaStoreAudioReference
import moe.ouom.neriplayer.data.local.media.source.scannedMediaStoreFilesByPath
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem

/** 按来源列表顺序匹配歌曲，避免每个候选都重新扫描整张列表 */
internal class SongMatchIndex(
    private val songs: List<SongItem>,
    private val includeLocalMetadataFallback: Boolean
) {
    val mediaStoreByPath = scannedMediaStoreFilesByPath(songs)
    private val identityToIndex = HashMap<SongIdentity, Int>()
    private val localKeyToIndex = HashMap<String, Int>()

    init {
        songs.forEachIndexed { index, song ->
            identityToIndex.putIfAbsent(song.identity(), index)
            LocalSongSupport.localDuplicateKeys(
                song = song,
                includeMetadataFallback = includeLocalMetadataFallback
            ).forEach { key ->
                localKeyToIndex.putIfAbsent(key, index)
            }
        }
    }

    fun firstMatch(candidate: SongItem): SongItem? {
        val path = candidate.localFilePath
        val indexedFile = path?.startsWith('/') == true && isMediaStoreAudioReference(candidate.mediaUri)
        if (indexedFile) {
            // 地址变化由整批换号逻辑处理，单条合并不能绕过它的冲突检查
            mediaStoreByPath[path]?.let { return sameMediaStoreItem(candidate, it) }
        }
        var matchIndex = identityToIndex[candidate.identity()] ?: Int.MAX_VALUE
        LocalSongSupport.localDuplicateKeys(
            song = candidate,
            includeMetadataFallback = includeLocalMetadataFallback
        ).forEach { key ->
            val index = localKeyToIndex[key] ?: return@forEach
            if (index < matchIndex) {
                matchIndex = index
            }
        }
        val match = songs.getOrNull(matchIndex) ?: return null
        if (!isMediaStoreAudioReference(match.mediaUri)) return match
        // 旧行号可能已经属于别的文件，读不到路径时也不能仅凭行号覆盖原记录
        if (indexedFile) return null
        if (path.isNullOrBlank() && isMediaStoreAudioReference(candidate.mediaUri)) {
            return sameMediaStoreItem(candidate, match)
        }
        return match
    }

    private fun sameMediaStoreItem(current: SongItem, scanned: SongItem): SongItem? {
        if (scanned.mediaUri != current.mediaUri) return null
        val source = current.remoteDownloadIdentityOrNull()
        val discovered = scanned.remoteDownloadIdentityOrNull()
        if (source != null && discovered != null && source != discovered) return null
        // 首次发现真实路径时扫描器会重算本地编号，保留成员身份，同时记住新路径和标签
        val identified = when {
            source != null -> scanned.withKnownSource(current)
            discovered != null -> scanned
            else -> scanned.copy(id = current.id, audioId = current.audioId, subAudioId = current.subAudioId)
        }
        val merged = identified.copy(
            customName = current.customName ?: scanned.customName,
            customArtist = current.customArtist ?: scanned.customArtist,
            customCoverUrl = current.customCoverUrl ?: scanned.customCoverUrl,
            originalLyric = scanned.originalLyric ?: current.originalLyric,
            originalTranslatedLyric = scanned.originalTranslatedLyric ?: current.originalTranslatedLyric,
            originalRomanizedLyric = scanned.originalRomanizedLyric ?: current.originalRomanizedLyric,
            userLyricOffsetMs = current.userLyricOffsetMs
        )
        // 快速扫描可能根本没有读取歌词，不能据此清空已有内容
        return if (merged.matchedLyric == null && merged.matchedTranslatedLyric == null && merged.matchedRomanizedLyric == null) {
            merged.withMatchedLyricsFrom(current)
        } else {
            merged.withMatchedLyricsOf(current)
        }
    }

    // 目录的侧载文件可能暂时读不到，仍可刷新音频标签，但不能把已识别的来源降级成本地编号
    private fun SongItem.withKnownSource(current: SongItem): SongItem = copy(
        id = current.id,
        channelId = current.channelId,
        audioId = current.audioId,
        subAudioId = current.subAudioId,
        sourceStableKey = current.sourceStableKey ?: sourceStableKey,
        playlistContextId = current.playlistContextId ?: playlistContextId,
        streamUrl = current.streamUrl ?: streamUrl,
        neteaseArtists = neteaseArtists.takeUnless { it.isNullOrEmpty() } ?: current.neteaseArtists,
        youtubeContentLabel = youtubeContentLabel ?: current.youtubeContentLabel,
        modInfo = modInfo ?: current.modInfo
    )
}
