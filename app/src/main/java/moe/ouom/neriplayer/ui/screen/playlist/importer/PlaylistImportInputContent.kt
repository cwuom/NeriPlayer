package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportOrder
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState

@Composable
internal fun PlaylistImportInputContent(
    state: PlaylistImportUiState,
    onTextChange: (String) -> Unit,
    onPaste: () -> Unit,
    onOrderChange: (PlaylistImportOrder) -> Unit,
    onFirstLineIsSongChange: (Boolean) -> Unit,
    onStart: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasText = state.text.isNotBlank()
    Column(modifier = modifier.fillMaxSize().imePadding()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ImportPagePadding)
                .padding(top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            ImportTextEditor(text = state.text, onTextChange = onTextChange)
            if (hasText) {
                PlaylistImportDetected(
                    state = state,
                    onOrderChange = onOrderChange,
                    onFirstLineIsSongChange = onFirstLineIsSongChange
                )
            }
        }
        ImportBottomBar {
            // 同一个位置只放当前这一步要点的按钮
            if (hasText) {
                ImportPrimaryButton(
                    text = stringResource(AppR.string.playlist_import_start),
                    onClick = onStart,
                    enabled = state.canStart
                )
            } else {
                ImportPrimaryButton(text = stringResource(AppR.string.playlist_import_paste), onClick = onPaste)
            }
        }
    }
}

@Composable
private fun ImportTextEditor(text: String, onTextChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val lineCount = remember(text) { text.lineSequence().count { it.isNotBlank() } }
    val textStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp)
    Column {
        ImportCard {
            BasicTextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier.fillMaxWidth().heightIn(min = if (text.isEmpty()) 176.dp else 104.dp, max = 216.dp),
                textStyle = textStyle.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                decorationBox = { innerTextField ->
                    Box {
                        if (text.isEmpty()) {
                            Text(
                                text = stringResource(AppR.string.playlist_import_input_placeholder),
                                style = textStyle,
                                color = colors.onSurfaceVariant.copy(alpha = 0.6f)
                            )
                        }
                        innerTextField()
                    }
                }
            )
        }
        if (lineCount > 0) {
            Row(modifier = Modifier.fillMaxWidth().padding(start = ImportTextInset, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = pluralStringResource(AppR.plurals.playlist_import_line_count, lineCount, lineCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                HapticTextButton(onClick = { onTextChange("") }) {
                    Text(stringResource(AppR.string.playlist_import_clear))
                }
            }
        }
    }
}
