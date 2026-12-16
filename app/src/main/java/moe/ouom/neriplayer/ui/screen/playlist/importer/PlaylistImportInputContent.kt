package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportOrder
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.NeriDesign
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
    Box(modifier = modifier.fillMaxSize().imePadding()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = NeriDesign.tokens.pageHorizontalPadding)
                .padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            ImportHeadline()
            ImportEditorPanel(text = state.text, onTextChange = onTextChange, onPaste = onPaste)
            AnimatedVisibility(
                visible = state.text.isNotBlank(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                PlaylistImportDetectedCard(
                    state = state,
                    onOrderChange = onOrderChange,
                    onFirstLineIsSongChange = onFirstLineIsSongChange
                )
            }
            Spacer(Modifier.height(132.dp + LocalMiniPlayerHeight.current))
        }
        InputDock(state = state, onStart = onStart, modifier = Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun ImportHeadline() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(AppR.string.playlist_import_title),
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stringResource(AppR.string.playlist_import_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 像备忘录一样直接写字的面板，没有输入框的边框 */
@Composable
private fun ImportEditorPanel(
    text: String,
    onTextChange: (String) -> Unit,
    onPaste: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val lineCount = remember(text) { if (text.isBlank()) 0 else text.lineSequence().count { it.isNotBlank() } }
    val editorStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp)
    ImportPanel(
        border = BorderStroke(
            1.2.dp,
            Brush.linearGradient(
                listOf(
                    colors.primary.copy(alpha = 0.55f),
                    colors.tertiary.copy(alpha = 0.40f),
                    colors.outlineVariant.copy(alpha = 0.35f)
                )
            )
        ),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(AppR.string.playlist_import_editor_label),
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (lineCount > 0) {
                Text(
                    text = pluralStringResource(AppR.plurals.playlist_import_line_count, lineCount, lineCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant
                )
            }
        }
        BasicTextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier.fillMaxWidth().heightIn(min = 148.dp, max = 228.dp),
            textStyle = editorStyle.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            decorationBox = { innerTextField ->
                Box {
                    if (text.isEmpty()) {
                        Text(
                            text = stringResource(AppR.string.playlist_import_input_placeholder),
                            style = editorStyle,
                            color = colors.onSurfaceVariant.copy(alpha = 0.55f)
                        )
                    }
                    innerTextField()
                }
            }
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            ImportSoftButton(
                text = stringResource(AppR.string.playlist_import_paste),
                onClick = onPaste,
                icon = Icons.Rounded.ContentPaste
            )
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(
                visible = text.isNotEmpty(),
                enter = fadeIn() + scaleIn(initialScale = 0.8f),
                exit = fadeOut() + scaleOut(targetScale = 0.8f)
            ) {
                HapticIconButton(onClick = { onTextChange("") }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(AppR.string.playlist_import_clear),
                        tint = colors.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun InputDock(
    state: PlaylistImportUiState,
    onStart: () -> Unit,
    modifier: Modifier = Modifier
) {
    val draft = state.draft
    val songCount = draft.entries.size
    val linkCount = draft.links.size
    val linkText = if (linkCount > 0) {
        pluralStringResource(AppR.plurals.playlist_import_link_count, linkCount, linkCount)
    } else {
        null
    }
    val title = when {
        songCount > 0 -> pluralStringResource(AppR.plurals.playlist_import_song_count, songCount, songCount)
        linkText != null -> linkText
        else -> stringResource(AppR.string.playlist_import_dock_waiting)
    }
    val subtitle = when {
        state.parsing -> stringResource(AppR.string.playlist_import_parsing)
        songCount > 0 && linkText != null -> "+ $linkText"
        linkText != null -> stringResource(AppR.string.playlist_import_link_hint)
        else -> null
    }
    ImportDock(title = title, modifier = modifier, subtitle = subtitle, emphasized = !draft.isEmpty) {
        ImportPrimaryButton(
            text = stringResource(AppR.string.playlist_import_start),
            onClick = onStart,
            enabled = state.canStart
        )
    }
}
