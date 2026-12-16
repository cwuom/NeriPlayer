package moe.ouom.neriplayer.data.sync.host

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDatasetRemoteSnapshot

/** 只留各部分条数，对比本地、远端和合并结果就能看出数据在哪一步变少 */
internal fun syncDataSummary(data: SyncData): String =
    "playlists=${data.playlists.size}, songs=${data.playlists.sumOf { it.songs.size }}, " +
        "favorites=${data.favoritePlaylists.size}, recentPlays=${data.recentPlays.size}, " +
        "songDeletions=${data.playlistSongDeletions.size}, playDeletions=${data.recentPlayDeletions.size}, " +
        "usage=${data.playlistUsageStats.size}, skipRules=${data.biliVideoSkipRules.size}, " +
        "dislikes=${data.dislikeEntries.size}, lyricOverrides=${data.lyricOverrides.size}"

internal fun logRemoteSnapshot(tag: String, snapshot: SyncDatasetRemoteSnapshot<*>) {
    val dataset = snapshot.dataset
    if (dataset == null) {
        NPLogger.i(tag, "Remote has no sync data yet, local data will be uploaded as the first copy")
        return
    }
    NPLogger.i(tag, "Remote data: migrationUpload=${snapshot.requiresMigrationUpload}, ${syncDataSummary(dataset.data)}")
}

/** 被取消时没有结果日志，只有耗时那一行能说明同步停在了哪个时间点 */
internal suspend fun <T> loggedSync(
    tag: String,
    logResult: (T) -> Unit,
    sync: suspend () -> T
): T {
    val started = System.nanoTime()
    NPLogger.i(tag, "Sync started")
    try {
        return sync().also(logResult)
    } finally {
        NPLogger.i(tag, "Sync total: ${(System.nanoTime() - started) / 1_000_000L} ms")
    }
}

internal fun logSyncResult(tag: String, result: Result<SyncResult>) {
    result.logFailure(tag) { "Sync failed" }.onSuccess {
        NPLogger.i(tag, "Sync result: kind=${it.messageKind}, success=${it.success}, " +
            "playlists=+${it.playlistsAdded}/~${it.playlistsUpdated}/-${it.playlistsDeleted}, " +
            "songs=+${it.songsAdded}/-${it.songsRemoved}, conflicts=${it.conflicts.size}")
    }
}
