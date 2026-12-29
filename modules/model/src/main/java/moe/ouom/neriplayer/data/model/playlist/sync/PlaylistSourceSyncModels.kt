package moe.ouom.neriplayer.data.model.playlist.sync

import java.io.IOException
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

/** 某个来源里的一首歌和本地歌单的关系 */
enum class PlaylistSyncTrackState {
    /** 正要写进歌单, 还没确认写成 */
    ADDING,

    /** 由同步加进歌单, 所有来源都没有它时才跟着删 */
    SYNCED,

    /** 来源里有, 但由用户自己决定去留: 同步前就在歌单里, 或同步后被用户移出了歌单 */
    DETACHED,

    /** 来源里有, 但一直拿不到详情, 还没加进过歌单 */
    UNAVAILABLE;

    val addedBySync: Boolean
        get() = this == ADDING || this == SYNCED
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
    val errorMessage: String? = null
)

/** @param playlistUnavailable 本地歌单读不出来或已经不在了, 什么都没做 */
data class PlaylistSourceSyncResult(
    val playlistId: Long,
    val addedCount: Int = 0,
    val removedCount: Int = 0,
    val unchanged: Boolean = false,
    val skippedBecauseOffline: Boolean = false,
    val skippedBecauseBusy: Boolean = false,
    val skippedBecauseCooldown: Boolean = false,
    val playlistUnavailable: Boolean = false,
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
    /**
     * @param unavailableSongs 还在来源里, 但平台不给详情或已失效的歌, 只用来认身份: 不会新增, 已同步的也不删
     * @param complete 来源里有哪些歌是否都弄清楚了, 为 false 时只新增不删除
     * @param shortfall 有一部分没读到时的原因
     */
    data class Updated(
        val songs: List<SongItem>,
        val snapshotSignature: String,
        val displayName: String? = null,
        val coverUrl: String? = null,
        val unavailableSongs: List<SongItem> = emptyList(),
        val complete: Boolean = true,
        val shortfall: Failed? = null
    ) : PlaylistSourceFetchResult

    data class Unchanged(
        val snapshotSignature: String,
        val displayName: String? = null,
        val coverUrl: String? = null,
        val complete: Boolean = true
    ) : PlaylistSourceFetchResult

    /** @param refused 平台不想再答, 这一轮里它的别的来源也不用问了 */
    data class Failed(
        val status: PlaylistSyncSourceStatus,
        val message: String? = null,
        val refused: Boolean = false
    ) : PlaylistSourceFetchResult
}

/** 平台登录已失效，读不到账号里的歌单或收藏夹 */
class PlaylistSourceAuthRequiredException(cause: Throwable? = null) :
    IOException("platform login required", cause)
