package moe.ouom.neriplayer.data.sync.merge.playlist

import moe.ouom.neriplayer.data.model.sync.SyncPlaylistBaseline
import moe.ouom.neriplayer.data.sync.merge.host.SyncMergeHost
import moe.ouom.neriplayer.data.model.sync.ConflictResolution
import moe.ouom.neriplayer.data.model.sync.ConflictType
import moe.ouom.neriplayer.data.model.sync.SyncConflict
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist

internal data class SyncPlaylistName(
    val name: String,
    val conflict: SyncConflict? = null,
    val isUpdated: Boolean = false
)

internal class SyncPlaylistNamePolicy(private val host: SyncMergeHost, private val baseline: SyncPlaylistBaseline) {
    fun resolve(local: SyncPlaylist, remote: SyncPlaylist, systemName: String?, lastSyncTime: Long): SyncPlaylistName {
        if (systemName != null) return SyncPlaylistName(systemName)
        if (local.name == remote.name) return SyncPlaylistName(local.name)
        // 旧版本没有名称检查点，首次升级时沿用旧的单端改名判定
        val (localChanged, remoteChanged) = baseline.nameChanges(local, remote)
            ?: changesSince(local, remote, lastSyncTime)
        val resolution = when {
            localChanged == remoteChanged -> ConflictResolution.MANUAL_REQUIRED
            remoteChanged || settledAsRemote(local, remote) -> ConflictResolution.REMOTE_WINS
            else -> ConflictResolution.LOCAL_WINS
        }
        return renamed(local, remote, resolution)
    }

    // 几个名称沿着两个同步目标来回换时，各设备都选同一个才停得下来
    private fun settledAsRemote(local: SyncPlaylist, remote: SyncPlaylist): Boolean =
        baseline.namesAlternate(local, remote) && comesLater(remote.name, local.name)

    // 按 UTF-8 字节比较，和桌面端选出同一个；字符串自己的比较遇到表情符号会得出别的结果
    private fun comesLater(name: String, other: String): Boolean =
        name.encodeToByteArray().toHexString() > other.encodeToByteArray().toHexString()

    private fun changesSince(local: SyncPlaylist, remote: SyncPlaylist, checkpoint: Long) =
        (local.modifiedAt > checkpoint) to (remote.modifiedAt > checkpoint)

    private fun renamed(local: SyncPlaylist, remote: SyncPlaylist, resolution: ConflictResolution): SyncPlaylistName {
        val remoteWins = resolution == ConflictResolution.REMOTE_WINS
        val playlist = if (remoteWins) remote else local
        return SyncPlaylistName(
            name = playlist.name,
            conflict = SyncConflict(
                type = ConflictType.PLAYLIST_RENAMED_BOTH_SIDES,
                playlistId = playlist.id,
                playlistName = playlist.name,
                description = when (resolution) {
                    ConflictResolution.REMOTE_WINS -> host.remoteRenameMessage(remote.name)
                    ConflictResolution.LOCAL_WINS -> host.localRenameMessage(local.name)
                    else -> "${local.name} / ${remote.name}"
                },
                resolution = resolution,
                remotePlaylistName = remote.name
            ),
            isUpdated = remoteWins
        )
    }
}
