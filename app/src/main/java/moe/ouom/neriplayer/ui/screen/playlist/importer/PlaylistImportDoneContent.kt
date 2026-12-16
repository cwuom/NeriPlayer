package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportResult

@Composable
internal fun PlaylistImportDoneContent(
    result: PlaylistImportResult,
    coverUrl: String?,
    onOpenPlaylist: () -> Unit,
    onImportAnother: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ImportCover(url = coverUrl, size = 144.dp, shape = NeriDesign.tokens.coverLargeShape)
            Spacer(Modifier.height(24.dp))
            Text(
                text = result.playlistName,
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(8.dp))
            doneLines(result).forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
        ImportBottomBar {
            ImportPrimaryButton(text = stringResource(AppR.string.playlist_import_done_open), onClick = onOpenPlaylist)
            HapticTextButton(onClick = onImportAnother, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(AppR.string.playlist_import_done_again))
            }
        }
    }
}

@Composable
private fun doneLines(result: PlaylistImportResult): List<String> = listOfNotNull(
    pluralStringResource(
        if (result.appended) AppR.plurals.playlist_import_done_appended else AppR.plurals.playlist_import_done_created,
        result.addedCount,
        result.addedCount
    ),
    result.skippedCount.takeIf { it > 0 }?.let {
        pluralStringResource(AppR.plurals.playlist_import_done_skipped, it, it)
    },
    result.lyricCount.takeIf { it > 0 }?.let {
        pluralStringResource(AppR.plurals.playlist_import_done_lyrics, it, it)
    }
)
