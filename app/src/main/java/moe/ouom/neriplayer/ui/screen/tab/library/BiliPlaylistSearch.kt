package moe.ouom.neriplayer.ui.screen.tab.library

import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylistKind

internal fun filterBiliPlaylists(
    playlists: List<BiliPlaylist>,
    query: String,
    createdLabel: String,
    collectedLabel: String,
    collectionLabel: String,
    seriesLabel: String
): List<BiliPlaylist> {
    val normalizedQuery = query.trim()
    if (normalizedQuery.isBlank()) {
        return playlists
    }

    return playlists.filter { playlist ->
        playlist.matchesBiliPlaylistQuery(
            query = normalizedQuery,
            createdLabel = createdLabel,
            collectedLabel = collectedLabel,
            collectionLabel = collectionLabel,
            seriesLabel = seriesLabel
        )
    }
}

internal fun BiliPlaylist.matchesBiliPlaylistQuery(
    query: String,
    createdLabel: String,
    collectedLabel: String,
    collectionLabel: String,
    seriesLabel: String
): Boolean {
    val kindLabel = when (kind) {
        BiliPlaylistKind.CREATED_FAVORITE -> createdLabel
        BiliPlaylistKind.COLLECTED_FAVORITE -> collectedLabel
        BiliPlaylistKind.COLLECTION -> collectionLabel
        BiliPlaylistKind.SERIES -> seriesLabel
        // 稍后再看的类型名就是它的标题
        BiliPlaylistKind.WATCH_LATER -> title
    }

    return title.contains(query, ignoreCase = true) ||
        subtitle.contains(query, ignoreCase = true) ||
        kindLabel.contains(query, ignoreCase = true) ||
        coverUrl.contains(query, ignoreCase = true) ||
        mediaId.toString().contains(query) ||
        fid.toString().contains(query) ||
        mid.toString().contains(query)
}
