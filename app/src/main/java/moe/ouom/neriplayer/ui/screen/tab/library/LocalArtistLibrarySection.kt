package moe.ouom.neriplayer.ui.screen.tab.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.artist.buildLocalArtistSummaries
import moe.ouom.neriplayer.data.model.playlist.LocalArtistSummary
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/** 歌手分类要展示的列表；不在这个分类时不去聚合，null 表示还在计算 */
@Composable
internal fun rememberDisplayedLocalArtists(
    playlists: List<LocalPlaylist>,
    active: Boolean,
    query: String,
    sortMode: LocalArtistSortMode
): List<LocalArtistSummary>? {
    if (!active) return emptyList()
    val context = LocalContext.current
    val artists by produceState<List<LocalArtistSummary>?>(initialValue = null, key1 = playlists, key2 = context) {
        value = withContext(Dispatchers.Default) { buildLocalArtistSummaries(playlists, context) }
    }
    val artistSnapshot = artists
    val displayed by produceState<List<LocalArtistSummary>?>(
        initialValue = null,
        key1 = artistSnapshot,
        key2 = query,
        key3 = sortMode
    ) {
        value = withContext(Dispatchers.Default) {
            artistSnapshot?.let { sortLocalArtists(filterLocalArtists(it, query), sortMode) }
        }
    }
    return displayed
}

internal fun LazyListScope.localArtistItems(
    artists: List<LocalArtistSummary>?,
    columnCount: Int,
    searching: Boolean,
    offlineMode: Boolean,
    onArtistClick: (LocalArtistSummary) -> Unit
) {
    if (artists?.isEmpty() == true) {
        item(key = "local_artist_empty") {
            LibrarySearchEmptyCard(
                titleResId = if (searching) {
                    CoreCommonR.string.library_local_search_empty
                } else {
                    CoreCommonR.string.library_local_artist_empty
                },
                hintResId = if (searching) {
                    CoreCommonR.string.library_local_search_empty_hint
                } else {
                    CoreCommonR.string.library_local_artist_hint
                },
                iconIsArtist = true
            )
        }
    }
    items(
        items = artists.orEmpty().chunked(columnCount),
        key = { row -> row.joinToString(separator = "|") { artist -> artist.stableKey } }
    ) { rowArtists ->
        Row(
            horizontalArrangement = Arrangement.spacedBy(LocalArtistRowSpacing),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp)
        ) {
            rowArtists.forEach { artist ->
                Box(modifier = Modifier.weight(1f)) {
                    LocalArtistGridCard(
                        artist = artist,
                        onClick = { onArtistClick(artist) },
                        offlineMode = offlineMode
                    )
                }
            }
            repeat(columnCount - rowArtists.size) {
                Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

private val LocalArtistRowSpacing = 10.dp
