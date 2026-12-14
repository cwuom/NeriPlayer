package moe.ouom.neriplayer.ui.screen.tab.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

internal class PlaylistMatches<K>(
    private val keys: Set<K>? = null,
    val pending: Boolean = false
) {
    operator fun contains(key: K): Boolean = keys == null || key in keys

    fun <T> inDisplayOrder(items: List<T>, keyOf: (T) -> K): List<T> = when {
        keys == null -> items
        keys.isEmpty() -> emptyList()
        else -> items.filter { keyOf(it) in keys }
    }
}

@Composable
internal fun rememberLocalPlaylistMatches(
    playlists: List<LocalPlaylist>,
    query: String
): PlaylistMatches<Long> {
    val context = LocalContext.current
    return rememberPlaylistMatches(playlists, query) { term, job ->
        buildSet {
            for (playlist in playlists) {
                if (playlist.matchesLocalPlaylistSearch(term, context, job)) add(playlist.id)
            }
        }
    }
}

@Composable
internal fun <K> rememberPlaylistMatches(
    playlists: List<*>,
    query: String,
    findKeys: (String, Job) -> Set<K>
): PlaylistMatches<K> {
    val term = query.trim()
    if (term.isEmpty()) return PlaylistMatches()

    // 每次查询独立持有结果，切换关键词、语言或曲库时不展示旧结果
    val locales = LocalConfiguration.current.locales
    val result = remember(playlists, term, locales) {
        mutableStateOf(PlaylistMatches<K>(emptySet(), pending = true))
    }
    LaunchedEffect(result) {
        // 只在后台读曲库快照，拖动中的列表顺序由界面在主线程应用
        result.value = withContext(Dispatchers.Default) {
            PlaylistMatches(findKeys(term, coroutineContext.job))
        }
    }
    return result.value
}

internal fun favoriteKey(favorite: FavoritePlaylist): String = "${favorite.source}:${favorite.id}"
