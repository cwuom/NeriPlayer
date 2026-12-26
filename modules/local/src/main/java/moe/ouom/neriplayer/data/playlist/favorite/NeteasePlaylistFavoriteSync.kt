package moe.ouom.neriplayer.data.playlist.favorite

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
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
    private var lastRequest: Job? = null
    private val changes = MutableSharedFlow<Unit>()
    val subscriptionChanges = changes.asSharedFlow()

    /**
     * 只处理用户直接点按的红心，恢复备份和批量整理本地收藏不应改动平台账号
     *
     * [onSavedHere] 在本机存好时调用，不等网易云
     */
    suspend fun setFavorite(
        playlist: FavoritePlaylist,
        favorite: Boolean,
        offlineMode: Boolean,
        onSavedHere: () -> Unit = {}
    ): Result {
        val eligible = playlist.source == "netease" && playlist.id > 0
        // 在排队前绑定点击时的会话，页面退出后仍由应用作用域完成这次操作
        val session = if (eligible && !offlineMode) {
            runCatchingNonCancellation { openSession() }.getOrNull()
        } else null
        val savedHere = CompletableDeferred<Boolean>()
        val request = scope.async {
            val syncRequested = eligible && runCatchingNonCancellation { enabled.first() }.getOrDefault(false)
            val previous = mutex.withLock {
                val edit = saveLocal(playlist, favorite)
                savedHere.complete(edit != FavoritePlaylistEdit.Failed)
                when (edit) {
                    FavoritePlaylistEdit.Failed -> return@async Result.LocalFailed
                    FavoritePlaylistEdit.Unchanged -> return@async Result.Saved
                    FavoritePlaylistEdit.Changed -> if (!syncRequested) return@async Result.Saved
                }
                if (session == null) return@withLock null
                // 只在锁内按本地保存顺序排队，网络延迟不应阻塞后续本地操作
                lastRequest.also { lastRequest = coroutineContext.job }
            }
            previous?.join()
            sync(session, playlist.id, favorite)
        }
        request.invokeOnCompletion { savedHere.complete(false) }
        if (savedHere.await()) onSavedHere()
        return request.await()
    }

    private suspend fun saveLocal(playlist: FavoritePlaylist, favorite: Boolean): FavoritePlaylistEdit {
        return runCatchingNonCancellation {
            if (favorite) {
                local.addFavoriteWithResult(
                    id = playlist.id,
                    name = playlist.name,
                    coverUrl = playlist.coverUrl,
                    trackCount = playlist.trackCount,
                    source = playlist.source,
                    songs = playlist.songs
                )
            } else local.removeFavoriteWithResult(playlist.id, playlist.source)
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
        // 排队和等令牌的时候可能关掉了同步，或者又点了一次。同步关着时点的不会再发，所以只看开关还不够
        val stillWanted: suspend () -> Boolean = {
            enabled.first() && local.isFavorite(id, "netease") == favorite
        }
        when {
            !stillWanted() -> Result.Saved
            session == null || !session.isCurrent -> Result.RemoteFailed
            else -> {
                if (session.setPlaylistSubscribed(id, favorite, stillWanted)) changes.emit(Unit)
                Result.Saved
            }
        }
    }.getOrElse { error ->
        NPLogger.w("NeteasePlaylistFavoriteSync", "Could not sync playlist favorite", error)
        Result.RemoteFailed
    }
}
