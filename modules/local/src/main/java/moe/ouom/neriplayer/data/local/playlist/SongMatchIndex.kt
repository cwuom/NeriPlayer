package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.identity.identity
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
        // 旧行号可能已经属于别的文件
        if (indexedFile && match.localFilePath?.startsWith('/') == true && isMediaStoreAudioReference(match.mediaUri)) {
            return null
        }
        return match
    }

    private fun sameMediaStoreItem(current: SongItem, scanned: SongItem): SongItem? {
        if (scanned.mediaUri != current.mediaUri) return null
        if (current.channelId != "local" || scanned.channelId != "local") return scanned
        // 换号后再次导入不能拿扫描器新分配的身份覆盖已有成员及其编辑
        if (current.id != scanned.id) {
            return current.copy(explicitLocalSourceReference = scanned.explicitLocalSourceReference)
        }
        return scanned.copy(
            customName = current.customName ?: scanned.customName,
            customArtist = current.customArtist ?: scanned.customArtist,
            customCoverUrl = current.customCoverUrl ?: scanned.customCoverUrl,
            userLyricOffsetMs = current.userLyricOffsetMs
        ).withMatchedLyricsOf(current)
    }
}
