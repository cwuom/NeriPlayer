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

private class CompletedSearch<K>(val term: String, val keys: Set<K>)

@Composable
internal fun <K> rememberPlaylistMatches(
    playlists: List<*>,
    query: String,
    findKeys: (String, Job) -> Set<K>
): PlaylistMatches<K> {
    val term = query.trim()
    if (term.isEmpty()) return PlaylistMatches()

    // 连续输入时保留上一批可见行，避免列表闪空，切换语言或曲库时重新计算
    val locales = LocalConfiguration.current.locales
    val result = remember(playlists, locales) { mutableStateOf<CompletedSearch<K>?>(null) }
    LaunchedEffect(result, term) {
        // 只在后台读曲库快照，拖动中的列表顺序由界面在主线程应用
        result.value = withContext(Dispatchers.Default) {
            CompletedSearch(term, findKeys(term, coroutineContext.job))
        }
    }
    val completed = result.value
    return PlaylistMatches(completed?.keys, pending = completed?.term != term)
}

internal fun favoriteKey(favorite: FavoritePlaylist): String = "${favorite.source}:${favorite.id}"
