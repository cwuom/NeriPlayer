package moe.ouom.neriplayer.data.model.playlist.sync

import moe.ouom.neriplayer.data.model.SongItem

enum class PlaylistSyncSourceType {
    NETEASE_PLAYLIST,
    BILIBILI_FAVORITE_FOLDER
}

enum class PlaylistSyncSourceStatus {
    IDLE,
    SUCCESS,
    AUTH_REQUIRED,
    INCOMPLETE,
    NOT_FOUND,
    NETWORK_ERROR,
    FAILED
}

fun playlistSyncSourceKey(type: PlaylistSyncSourceType, remoteId: Long): String = when (type) {
    PlaylistSyncSourceType.NETEASE_PLAYLIST -> "netease:playlist:$remoteId"
    PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER -> "bili:fav:$remoteId"
}

data class PlaylistSyncSource(
    val playlistId: Long,
    val sourceKey: String,
    val sourceType: PlaylistSyncSourceType,
    val remoteId: Long,
    val remoteSubId: Long = 0L,
    val displayName: String,
    val coverUrl: String? = null,
    val enabled: Boolean = true,
    val sortOrder: Int = 0,
    val lastSyncedAt: Long = 0L,
    val lastSnapshotSignature: String? = null,
    val lastTrackCount: Int = 0,
    val lastStatus: PlaylistSyncSourceStatus = PlaylistSyncSourceStatus.IDLE,
    val lastErrorMessage: String? = null
)

data class PlaylistSyncConfig(
    val playlistId: Long,
    val autoSyncEnabled: Boolean = true,
    val lastSyncedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val sources: List<PlaylistSyncSource> = emptyList()
) {
    val enabledSources: List<PlaylistSyncSource>
        get() = sources.filter { it.enabled }

    val hasAnyFailure: Boolean
        get() = sources.any {
            it.enabled && it.lastStatus != PlaylistSyncSourceStatus.IDLE &&
                it.lastStatus != PlaylistSyncSourceStatus.SUCCESS
        }
}

data class PlaylistSyncSourceCandidate(
    val sourceType: PlaylistSyncSourceType,
    val remoteId: Long,
    val remoteSubId: Long = 0L,
    val displayName: String,
    val coverUrl: String? = null,
    val trackCount: Int = 0,
    val subtitle: String = ""
) {
    val sourceKey: String
        get() = playlistSyncSourceKey(sourceType, remoteId)
}

data class PlaylistSyncSourceOutcome(
    val sourceKey: String,
    val displayName: String,
    val sourceType: PlaylistSyncSourceType,
    val status: PlaylistSyncSourceStatus,
    val trackCount: Int = 0,
    val errorMessage: String? = null,
    val reusedCache: Boolean = false
)

data class PlaylistSourceSyncResult(
    val playlistId: Long,
    val addedCount: Int = 0,
    val removedCount: Int = 0,
    val unchanged: Boolean = false,
    val skippedBecauseOffline: Boolean = false,
    val skippedBecauseBusy: Boolean = false,
    val skippedBecauseCooldown: Boolean = false,
    val sourceOutcomes: List<PlaylistSyncSourceOutcome> = emptyList(),
    val completedAt: Long = System.currentTimeMillis()
) {
    val failedOutcomes: List<PlaylistSyncSourceOutcome>
        get() = sourceOutcomes.filter { it.status != PlaylistSyncSourceStatus.SUCCESS }

    val hasFailures: Boolean
        get() = failedOutcomes.isNotEmpty()
}

data class PlaylistSourceSyncRuntimeState(
    val playlistId: Long,
    val syncing: Boolean = false,
    val lastResult: PlaylistSourceSyncResult? = null
)

sealed interface PlaylistSourceFetchResult {
    data class Updated(
        val songs: List<SongItem>,
        val snapshotSignature: String,
        val displayName: String? = null,
        val coverUrl: String? = null,
        val reusedCache: Boolean = false
    ) : PlaylistSourceFetchResult

    data class Unchanged(
        val snapshotSignature: String,
        val trackCount: Int,
        val displayName: String? = null,
        val coverUrl: String? = null
    ) : PlaylistSourceFetchResult

    data class Failed(
        val status: PlaylistSyncSourceStatus,
        val message: String? = null
    ) : PlaylistSourceFetchResult
}
