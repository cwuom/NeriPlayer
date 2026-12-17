package moe.ouom.neriplayer.data.model.sync

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 歌曲和排序也会改动歌单时间，只有名称本身的变化才能解决待定改名 */
class SyncPlaylistBaseline(val remoteVersionKnown: Boolean = false, checkpoint: String? = null) {
    @Serializable
    private data class Names(val local: String, val remote: String? = null)

    private val names = checkpoint?.let {
        try {
            Json.decodeFromString<Map<Long, Names>>(it)
        } catch (_: IllegalArgumentException) {
            // 损坏的检查点不能作为覆盖任一端名称的依据
            emptyMap()
        }
    }

    fun nameChanges(local: SyncPlaylist, remote: SyncPlaylist): Pair<Boolean, Boolean>? {
        if (names == null) return null
        val previous = names[local.id] ?: return false to false
        val digest = MessageDigest.getInstance("SHA-256")
        return (digest.fingerprint(local.name) != previous.local) to
            (digest.fingerprint(remote.name) != (previous.remote ?: previous.local))
    }

    companion object {
        fun capture(playlists: List<SyncPlaylist>, result: SyncResult): String {
            val pending = result.pendingRenames.associate { it.playlistId to it.remotePlaylistName }
            val digest = MessageDigest.getInstance("SHA-256")
            val names = playlists.asSequence().filterNot { it.isDeleted }.associate {
                it.id to Names(digest.fingerprint(it.name), pending[it.id]?.let { name -> digest.fingerprint(name) })
            }
            return Json.encodeToString(names)
        }

        private fun MessageDigest.fingerprint(name: String) = digest(name.toByteArray()).toHexString()
    }
}
