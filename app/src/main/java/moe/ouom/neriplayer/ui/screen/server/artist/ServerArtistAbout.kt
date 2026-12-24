package moe.ouom.neriplayer.ui.screen.server.artist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.ui.component.control.AssistChip
import moe.ouom.neriplayer.ui.screen.artist.CreatorExpandableText
import moe.ouom.neriplayer.ui.screen.server.ServerArtistRow

/** 歌手页里专辑以外的内容；都来自服务器连接的外部服务，没有时对应的位置不出现 */
internal data class ServerArtistAbout(
    val biography: String = "",
    val similar: List<ServerArtist> = emptyList(),
    val onPlaySimilar: (() -> Unit)? = null,
    val onTopSongs: (() -> Unit)? = null,
    val onArtistClick: (ServerArtist) -> Unit = {}
) {
    private val hasActions get() = onPlaySimilar != null || onTopSongs != null

    val leadingKeys: List<String> = listOfNotNull("actions".takeIf { hasActions }, "biography".takeIf { biography.isNotBlank() })
    val trailingKeys: List<String> =
        if (similar.isEmpty()) emptyList() else listOf("similar-title") + similar.map { "artist:${it.id}" }
}

internal fun LazyListScope.serverArtistLeadingItems(about: ServerArtistAbout) {
    about.leadingKeys.forEach { key ->
        item(key = key) {
            if (key == "actions") ServerArtistActions(about) else CreatorExpandableText(about.biography, collapsedMaxLines = 4)
        }
    }
}

internal fun LazyListScope.serverArtistTrailingItems(about: ServerArtistAbout, offlineMode: Boolean) {
    if (about.similar.isEmpty()) return
    item(key = "similar-title") {
        Text(stringResource(CoreCommonR.string.server_artist_similar), Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.titleMedium)
    }
    items(about.similar, key = { "artist:${it.id}" }) { artist ->
        ServerArtistRow(artist, offlineMode = offlineMode) { about.onArtistClick(artist) }
    }
}

@Composable
private fun ServerArtistActions(about: ServerArtistAbout) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        about.onTopSongs?.let { AssistChip(onClick = it, label = { Text(stringResource(CoreCommonR.string.server_artist_top_songs)) }) }
        about.onPlaySimilar?.let { AssistChip(onClick = it, label = { Text(stringResource(CoreCommonR.string.server_similar_play)) }) }
    }
}
