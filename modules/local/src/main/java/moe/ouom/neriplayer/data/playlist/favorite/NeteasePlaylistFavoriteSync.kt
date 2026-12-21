package moe.ouom.neriplayer.data.playlist.favorite

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient

class NeteasePlaylistFavoriteSync(
    private val scope: CoroutineScope,
    private val local: FavoritePlaylistRepository,
    private val enabled: Flow<Boolean>,
    private val openSession: () -> NeteaseClient.FavoriteSession?
) {
    enum class Result(val errorMessage: Int? = null) {
        Saved,
        LocalFailed(CoreCommonR.string.netease_playlist_local_save_failed),
        RemoteFailed(CoreCommonR.string.netease_playlist_sync_failed)
    }

    private val mutex = Mutex()
    private val changes = MutableSharedFlow<Unit>()
    val subscriptionChanges = changes.asSharedFlow()

    // 只处理用户直接点按的红心，恢复备份和批量整理本地收藏不应改动平台账号
    suspend fun setFavorite(playlist: FavoritePlaylist, favorite: Boolean, offlineMode: Boolean): Result {
        val eligible = playlist.source == "netease" && playlist.id > 0
        // 在排队前绑定点击时的会话，页面退出后仍由应用作用域完成这次操作
        val session = if (eligible && !offlineMode) {
            runCatchingNonCancellation { openSession() }.getOrNull()
        } else null
        return scope.async {
            val syncRequested = eligible && runCatchingNonCancellation { enabled.first() }.getOrDefault(false)
            mutex.withLock {
                when (saveLocal(playlist, favorite)) {
                    FavoritePlaylistEdit.Failed -> Result.LocalFailed
                    FavoritePlaylistEdit.Unchanged -> Result.Saved
                    FavoritePlaylistEdit.Changed -> if (syncRequested) {
                        sync(session, playlist.id, favorite)
                    } else Result.Saved
                }
            }
        }.await()
    }

    private suspend fun saveLocal(playlist: FavoritePlaylist, favorite: Boolean): FavoritePlaylistEdit {
        return runCatchingNonCancellation {
            if (favorite) {
                local.addFavorite(
                    id = playlist.id,
                    name = playlist.name,
                    coverUrl = playlist.coverUrl,
                    trackCount = playlist.trackCount,
                    source = playlist.source,
                    songs = playlist.songs
                )
            } else local.removeFavorite(playlist.id, playlist.source)
        }.getOrElse { error ->
            NPLogger.w("NeteasePlaylistFavoriteSync", "Could not save playlist favorite", error)
            FavoritePlaylistEdit.Failed
        }
    }

    private suspend fun sync(
        session: NeteaseClient.FavoriteSession?,
        id: Long,
        favorite: Boolean
    ): Result = runCatchingNonCancellation {
        when {
            !enabled.first() -> Result.Saved
            session == null || !session.isCurrent -> Result.RemoteFailed
            else -> {
                session.setPlaylistSubscribed(id, favorite)
                changes.emit(Unit)
                Result.Saved
            }
        }
    }.getOrElse { error ->
        NPLogger.w("NeteasePlaylistFavoriteSync", "Could not sync playlist favorite", error)
        Result.RemoteFailed
    }
}
