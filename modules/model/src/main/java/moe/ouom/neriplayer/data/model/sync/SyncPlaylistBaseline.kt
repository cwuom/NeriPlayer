package moe.ouom.neriplayer.data.model.sync

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 歌曲和排序也会改动歌单时间，只有名称本身的变化才能解决待定改名 */
class SyncPlaylistBaseline(val remoteVersionKnown: Boolean = false, checkpoint: String? = null) {
    @Serializable
    private data class Snapshot(val local: String, val remote: String? = null, val members: String? = null)

    private val snapshots = checkpoint?.let {
        try {
            Json.decodeFromString<Map<Long, Snapshot>>(it)
        } catch (_: IllegalArgumentException) {
            // 损坏的检查点不能作为覆盖任一端名称的依据
            emptyMap()
        }
    }

    fun nameChanges(local: SyncPlaylist, remote: SyncPlaylist): Pair<Boolean, Boolean>? {
        if (snapshots == null) return null
        val previous = snapshots[local.id] ?: return false to false
        val digest = MessageDigest.getInstance("SHA-256")
        return (digest.fingerprint(local.name) != previous.local) to
            (digest.fingerprint(remote.name) != (previous.remote ?: previous.local))
    }

    // 上传期间本地可能再次改名，只确认两边已经一致的名称，成员仍要等本地应用成功
    fun afterPublication(local: List<SyncPlaylist>, published: List<SyncPlaylist>): String? {
        val originals = local.associateBy { it.id }
        val next = snapshots.orEmpty().toMutableMap()
        val digest = MessageDigest.getInstance("SHA-256")
        for (playlist in published) {
            val original = originals[playlist.id] ?: continue
            if (playlist.isDeleted || original.isDeleted || playlist.name != original.name) continue
            val name = digest.fingerprint(playlist.name)
            next[playlist.id] = Snapshot(name, members = next[playlist.id]?.members)
        }
        return if (next == snapshots.orEmpty()) null else Json.encodeToString(next)
    }

    fun membershipChanges(local: SyncPlaylist, remote: SyncPlaylist): Pair<Boolean, Boolean>? {
        val previous = snapshots?.get(local.id)?.members ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        return (digest.members(local) != previous) to (digest.members(remote) != previous)
    }

    /** 这个同步目标上次成功同步后的歌单先后，没有检查点时为 null */
    val playlistOrder: List<Long>? get() = snapshots?.keys?.toList()

    companion object {
        fun capture(playlists: List<SyncPlaylist>, result: SyncResult): String {
            val pending = result.pendingRenames.associate { it.playlistId to it.remotePlaylistName }
            val digest = MessageDigest.getInstance("SHA-256")
            val snapshots = playlists.asSequence().filterNot { it.isDeleted }.associate {
                it.id to Snapshot(
                    digest.fingerprint(it.name),
                    pending[it.id]?.let { name -> digest.fingerprint(name) },
                    digest.members(it)
                )
            }
            return Json.encodeToString(snapshots)
        }

        // 只需证明一端的成员列表没有动过，无需在偏好里保存整份曲库
        private fun MessageDigest.members(playlist: SyncPlaylist): String {
            for (song in playlist.songs) {
                update("${song.id}:${song.addedAt}:".toByteArray())
                field(song.album)
                field(song.channelId)
                field(song.audioId)
                field(song.mediaUri)
            }
            return digest().toHexString()
        }

        private fun MessageDigest.field(value: String?) {
            val text = value.orEmpty()
            update("${text.length}:".toByteArray())
            update(text.toByteArray())
        }

        private fun MessageDigest.fingerprint(name: String) = digest(name.toByteArray()).toHexString()
    }
}
