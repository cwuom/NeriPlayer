package moe.ouom.neriplayer.data.model.sync

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 歌曲和排序也会改动歌单时间，只有名称本身的变化才能解决待定改名 */
class SyncPlaylistBaseline(val remoteVersionKnown: Boolean = false, checkpoint: String? = null) {
    @Serializable
    private data class Snapshot(
        val local: String,
        val remote: String? = null,
        val members: String? = null,
        // 这个目标换成现在这样之前的几个名称和成员指纹，最近的在最后；旧版检查点里没有
        val earlierNames: List<String> = emptyList(),
        val earlierMembers: List<String> = emptyList()
    ) {
        val target: String get() = remote ?: local

        fun after(previous: Snapshot?): Snapshot = if (previous == null) this else copy(
            earlierNames = remember(previous.earlierNames, previous.target, target),
            earlierMembers = remember(previous.earlierMembers, previous.members, members)
        )

        private fun remember(earlier: List<String>, replaced: String?, current: String?): List<String> =
            if (replaced == null || replaced == current) earlier else (earlier + replaced).takeLast(EARLIER_LIMIT)
    }

    private val snapshots = checkpoint?.let(::decode)

    fun nameChanges(local: SyncPlaylist, remote: SyncPlaylist): Pair<Boolean, Boolean>? {
        if (snapshots == null) return null
        val previous = snapshots[local.id] ?: return false to false
        val digest = MessageDigest.getInstance("SHA-256")
        return (digest.fingerprint(local.name) != previous.local) to
            (digest.fingerprint(remote.name) != previous.target)
    }

    /**
     * 同时开着两个同步目标时，本机的改动可能只是刚从另一个目标收到的。几台设备带着不同的改动，
     * 会沿着两个目标互相覆盖，每轮都上传。这个目标现在的样子和本机的样子都已经轮到过一次，
     * 两边时间又相同，说明没有新的改动，这时要按固定的规则选
     */
    fun namesAlternate(local: SyncPlaylist, remote: SyncPlaylist): Boolean {
        val previous = snapshots?.get(local.id) ?: return false
        if (local.modifiedAt != remote.modifiedAt || previous.target !in previous.earlierNames) return false
        return MessageDigest.getInstance("SHA-256").fingerprint(local.name) in previous.earlierNames
    }

    /** 和 [namesAlternate] 相同，看的是歌单里的歌和先后。返回的两份在每台设备上都是同样的先后，合并出来才会一样 */
    fun alternatingMembers(local: SyncPlaylist, remote: SyncPlaylist): Pair<SyncPlaylist, SyncPlaylist>? {
        val previous = snapshots?.get(local.id) ?: return null
        val target = previous.members ?: return null
        if (local.modifiedAt != remote.modifiedAt || target !in previous.earlierMembers) return null
        val here = MessageDigest.getInstance("SHA-256").members(local)
        if (here !in previous.earlierMembers) return null
        return if (here < target) local to remote else remote to local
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
            val previous = next[playlist.id]
            next[playlist.id] = Snapshot(name, members = previous?.members).after(previous)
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
        // 循环里有几个不同的版本，就要记住几个才认得出来；几台设备同时改同一个歌单很少超过这个数
        private const val EARLIER_LIMIT = 4

        private fun decode(checkpoint: String): Map<Long, Snapshot> = try {
            Json.decodeFromString(checkpoint)
        } catch (_: IllegalArgumentException) {
            // 损坏的检查点不能作为覆盖任一端名称的依据
            emptyMap()
        }

        /** [previous] 是这个目标上一次的检查点，用来接着记下轮到过的版本 */
        fun capture(playlists: List<SyncPlaylist>, result: SyncResult, previous: String? = null): String {
            val earlier = previous?.let(::decode).orEmpty()
            val pending = result.pendingRenames.associate { it.playlistId to it.remotePlaylistName }
            val digest = MessageDigest.getInstance("SHA-256")
            val snapshots = playlists.asSequence().filterNot { it.isDeleted }.associate {
                it.id to Snapshot(
                    digest.fingerprint(it.name),
                    pending[it.id]?.let { name -> digest.fingerprint(name) },
                    digest.members(it)
                ).after(earlier[it.id])
            }
            return Json.encodeToString(snapshots)
        }

        // 只需证明一端的成员列表没有动过，无需在偏好里保存整份曲库
        private fun MessageDigest.members(playlist: SyncPlaylist): String {
            // 先后由加入时间决定，合并出来的列表写回本机时才按它排好，不能因此当成本机又改过
            for (song in playlist.songs.sortedByDescending { it.addedAt }) {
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
