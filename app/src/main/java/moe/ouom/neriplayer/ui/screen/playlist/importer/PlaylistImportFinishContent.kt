package moe.ouom.neriplayer.ui.screen.playlist.importer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportResult
import moe.ouom.neriplayer.ui.viewmodel.playlist.importer.PlaylistImportUiState

private const val DECK_COVER_LIMIT = 24

/** 写入和完成是同一页：封面叠留在原处，下面的进度换成结果 */
@Composable
internal fun PlaylistImportFinishContent(
    state: PlaylistImportUiState,
    onCancel: () -> Unit,
    onOpenPlaylist: (playlistId: Long) -> Unit,
    onImportAnother: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    // 进页面时定下来，导入途中陆续补上的封面不会让叠里的图跳换
    val covers = remember { state.deckCovers() }
    // 点「继续导入」后状态先清空、页面再淡出，这期间仍显示刚才的结果
    var result by remember { mutableStateOf(state.result) }
    if (state.result != null) result = state.result
    val finished = result
    Column(
        modifier = modifier
            .fillMaxSize()
            // 横屏手机高度不够时能滚动，内容不会被挤没
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ImportPagePadding)
            .padding(top = 8.dp, bottom = LocalMiniPlayerHeight.current + 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ImportCoverDeck(coverUrls = covers, fanned = finished != null)
        Spacer(Modifier.height(20.dp))
        AnimatedContent(
            targetState = finished,
            contentKey = { it != null },
            transitionSpec = {
                (fadeIn(tween(260, delayMillis = 120)) + slideInVertically(NeriMotion.smooth()) { it / 8 })
                    .togetherWith(fadeOut(tween(140)))
                    .using(SizeTransform(clip = false) { _, _ -> NeriMotion.smooth() })
            },
            contentAlignment = Alignment.TopCenter,
            label = "playlist-import-finish"
        ) { shown ->
            if (shown == null) {
                WritingProgress(state, onCancel.takeUnless { state.committing })
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    ImportedResult(shown)
                    Spacer(Modifier.height(28.dp))
                    ResultActions({ onOpenPlaylist(shown.playlistId) }, onImportAnother, onFinish)
                }
            }
        }
    }
}

private fun PlaylistImportUiState.deckCovers(): List<String?> = rows
    .filter { it.willImport }
    .mapNotNull { it.coverUrl }
    .distinct()
    .take(DECK_COVER_LIMIT)
    .ifEmpty { listOf(null) }

@Composable
private fun WritingProgress(state: PlaylistImportUiState, onCancel: (() -> Unit)?) {
    val progress = state.progress
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(
                if (state.fetchLyrics) AppR.string.playlist_import_importing else AppR.string.playlist_import_importing_plain
            ),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        ImportProgressBar(fraction = progress.fraction, modifier = Modifier.widthIn(max = 260.dp).fillMaxWidth())
        RollingText(
            text = stringResource(AppR.string.playlist_import_count_progress, progress.done, progress.total),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // 开始写入歌单后不能取消，按钮收起来，位置留着不让上面的内容跳动
        Box(modifier = Modifier.heightIn(min = 52.dp), contentAlignment = Alignment.Center) {
            if (onCancel != null) {
                ImportButton(
                    text = stringResource(AppR.string.playlist_import_cancel),
                    onClick = onCancel,
                    tone = ImportButtonTone.NEUTRAL
                )
            }
        }
    }
}

@Composable
private fun ImportedResult(result: PlaylistImportResult) {
    val context = LocalContext.current
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    LaunchedEffect(Unit) { context.performHapticFeedback(HapticFeedbackEffect.Confirm) }
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(AppR.string.playlist_import_done_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(
                if (result.appended) AppR.string.playlist_import_done_appended else AppR.string.playlist_import_done_created,
                result.playlistName
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = secondary,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))
        ResultStats(result)
        if (result.skippedCount > 0) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = pluralStringResource(
                    AppR.plurals.playlist_import_done_skipped,
                    result.skippedCount,
                    result.skippedCount
                ),
                style = MaterialTheme.typography.bodySmall,
                color = secondary,
                textAlign = TextAlign.Center
            )
        }
    }
}

/** 数字等封面摊开后再从零翻上来 */
@Composable
private fun ResultStats(result: PlaylistImportResult) {
    var revealed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(320)
        revealed = true
    }
    fun shown(value: Int) = if (revealed) value else 0
    val colors = MaterialTheme.colorScheme
    ImportCard {
        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            ImportResultStat(
                value = shown(result.addedCount),
                label = stringResource(AppR.string.playlist_import_done_stat_added),
                tint = colors.primary,
                modifier = Modifier.weight(1f)
            )
            ImportResultStat(
                value = shown(result.neteaseCount),
                label = stringResource(AppR.string.playlist_import_source_netease),
                tint = ImportNeteaseColor,
                modifier = Modifier.weight(1f)
            )
            ImportResultStat(
                value = shown(result.bilibiliCount),
                label = stringResource(AppR.string.playlist_import_source_bilibili),
                tint = ImportBilibiliColor,
                modifier = Modifier.weight(1f)
            )
            ImportResultStat(
                value = shown(result.lyricCount),
                label = stringResource(AppR.string.playlist_import_done_stat_lyrics),
                tint = colors.tertiary,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ResultActions(onOpenPlaylist: () -> Unit, onImportAnother: () -> Unit, onFinish: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ImportButton(
            text = stringResource(AppR.string.playlist_import_done_open),
            onClick = onOpenPlaylist,
            modifier = Modifier.fillMaxWidth(),
            forward = true
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ImportButton(
                text = stringResource(AppR.string.playlist_import_done_again),
                onClick = onImportAnother,
                modifier = Modifier.weight(1f),
                tone = ImportButtonTone.TINTED
            )
            ImportButton(
                text = stringResource(AppR.string.playlist_import_done_finish),
                onClick = onFinish,
                modifier = Modifier.weight(1f),
                tone = ImportButtonTone.NEUTRAL
            )
        }
    }
}
