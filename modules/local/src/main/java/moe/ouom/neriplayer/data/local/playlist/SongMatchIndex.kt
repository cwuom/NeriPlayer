package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem

/** 按来源列表顺序匹配歌曲，避免每个候选都重新扫描整张列表 */
internal class SongMatchIndex(
    private val songs: List<SongItem>,
    private val includeLocalMetadataFallback: Boolean
) {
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
        return songs.getOrNull(matchIndex)
    }
}
