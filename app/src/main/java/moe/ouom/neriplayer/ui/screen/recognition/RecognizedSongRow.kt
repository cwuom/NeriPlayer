package moe.ouom.neriplayer.ui.screen.recognition

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.data.local.media.displayAlbum
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.ui.component.song.songTitleText
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchConfidence
import moe.ouom.neriplayer.platform.recognition.RecognizedSong
import moe.ouom.neriplayer.ui.component.song.playOrExplain
import moe.ouom.neriplayer.ui.screen.mod.page.LocalPageSongPlayer
import moe.ouom.neriplayer.ui.screen.playlist.curation.ConfidenceChip
import moe.ouom.neriplayer.ui.screen.playlist.importer.ImportCover
import moe.ouom.neriplayer.ui.screen.playlist.importer.ImportPagePadding
import moe.ouom.neriplayer.ui.screen.playlist.importer.label
import moe.ouom.neriplayer.ui.screen.playlist.importer.tint
import moe.ouom.neriplayer.ui.screen.playlist.rememberFavoriteSongLookup
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSongRowActions
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSongRowState
import moe.ouom.neriplayer.ui.screen.tab.explore.SongRowMoreButton
import moe.ouom.neriplayer.ui.screen.tab.explore.rememberExploreSongActionHandlers
import moe.ouom.neriplayer.ui.util.rememberSongDisplayCoverUrl

/** 结果里的歌能做的事，和搜索结果里的一样 */
internal class RecognizedSongActions(
    val favoritesReady: Boolean,
    val isFavorite: (SongItem) -> Boolean,
    val forSong: (SongItem) -> ExploreSongRowActions
) {
    fun rowState(song: SongItem) = ExploreSongRowState(
        index = 0,
        song = song,
        isFavorite = isFavorite(song),
        favoriteActionEnabled = favoritesReady,
        offlineMode = false
    )
}

@Composable
internal fun rememberRecognizedSongActions(snackbar: SnackbarHostState): RecognizedSongActions {
    val player = LocalPageSongPlayer.current
    val context = LocalContext.current
    val repository = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repository.playlists.collectAsStateWithLifecycle()
    val ready by repository.initializationReadyFlow.collectAsStateWithLifecycle(initialValue = false)
    val favorites = rememberFavoriteSongLookup(playlists, context)
    val handlers = rememberExploreSongActionHandlers(repository, snackbar, ready)
    return remember(player, favorites, handlers, ready) {
        RecognizedSongActions(ready, favorites::contains) { song ->
            handlers.rowActions(
                song = song,
                // 几个结果多半是同一首歌的不同版本，点哪个就只放哪个，也不丢掉正在放的队列
                onClick = { playOrExplain(listOf(song), 0) { songs, _ -> player?.playNow?.invoke(songs.first()) } },
                onPlayNow = { player?.playNow?.invoke(it) },
                onPlayNext = { player?.playNext?.invoke(it) },
                onAddToQueueEnd = { player?.playLast?.invoke(it) }
            )
        }
    }
}

@Composable
internal fun RecognizedSongRow(result: RecognizedSong, songActions: RecognizedSongActions, modifier: Modifier = Modifier) {
    val song = result.song
    val actions = remember(song, songActions) { songActions.forSong(song) }
    val context = LocalContext.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = actions.onClick)
            .padding(start = ImportPagePadding, end = 8.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ImportCover(url = rememberSongDisplayCoverUrl(song), size = 56.dp)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = songTitleText(song, MaterialTheme.colorScheme.onSurface),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = listOf(song.displayArtist(), song.displayAlbum(context)).filter(String::isNotBlank).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            MatchMarks(result, Modifier.padding(top = 2.dp))
        }
        SongRowMoreButton(songActions.rowState(song), actions)
    }
}

/** 有多大把握，歌在哪个平台 */
@Composable
internal fun MatchMarks(result: RecognizedSong, modifier: Modifier = Modifier) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        ConfidenceChip(result.level.forChip())
        Text(
            text = result.platform.label(),
            style = MaterialTheme.typography.labelMedium,
            color = result.platform.tint(),
            maxLines = 1
        )
    }
}

private fun ImportMatchConfidence.forChip(): EditableLyricMatchConfidence = when (this) {
    ImportMatchConfidence.HIGH -> EditableLyricMatchConfidence.HIGH
    ImportMatchConfidence.MEDIUM -> EditableLyricMatchConfidence.MEDIUM
    ImportMatchConfidence.LOW -> EditableLyricMatchConfidence.LOW
}
