package moe.ouom.neriplayer.ui.screen.playlist.completion

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.lyrics.align.LyricWordAlignment
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.ui.component.common.SwappingText
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentStatusContent
import moe.ouom.neriplayer.ui.component.lyrics.installStatus
import moe.ouom.neriplayer.ui.component.lyrics.rememberLyricAlignController
import moe.ouom.neriplayer.ui.component.lyrics.rememberWordAlignmentActions
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSwitchRow
import moe.ouom.neriplayer.ui.screen.playlist.curation.ParallelismSlider
import moe.ouom.neriplayer.ui.screen.playlist.curation.localCurationMaxHeight
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSegmentedTabs
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.R as AppR

@Composable
internal fun SongCompletionConfigureContent(
    songs: List<SongItem>,
    options: SongCompletionOptions,
    onOptionsChange: (SongCompletionOptions) -> Unit
) {
    val videoCount = remember(songs) { songs.count(SongItem::isVideoSong) }
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .heightIn(max = localCurationMaxHeight(0.62f))
            .scrollEdgeFade(scroll)
            .verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        if (videoCount in 1 until songs.size) {
            ScopeSection(videoCount, songs.size, options.scope) { onOptionsChange(options.copy(scope = it)) }
        }
        PartsSection(videoCount > 0, options.parts) { onOptionsChange(options.copy(parts = it)) }
        SwitchCard {
            WordTimingSwitch(options.timeWords) { onOptionsChange(options.copy(timeWords = it)) }
            CurationSwitchRow(
                title = stringResource(AppR.string.song_completion_redo),
                description = stringResource(AppR.string.song_completion_redo_desc),
                checked = options.redo,
                onCheckedChange = { onOptionsChange(options.copy(redo = it)) }
            )
        }
        Section(AppR.string.local_curation_section_performance) {
            SwitchCard {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    SongCompletionParallelism(options.parallelism) { onOptionsChange(options.copy(parallelism = it)) }
                }
            }
            Note(AppR.string.song_completion_parallelism_hint)
        }
        Note(AppR.string.song_completion_background_hint)
    }
}

/** 同时处理几首，选项页和进度页都能调 */
@Composable
internal fun SongCompletionParallelism(songs: Int, onChange: (Int) -> Unit) =
    ParallelismSlider(stringResource(AppR.string.song_completion_parallelism, songs), songs, onChange)

@Composable
private fun ScopeSection(videoCount: Int, total: Int, scope: SongCompletionScope, onChange: (SongCompletionScope) -> Unit) {
    val videosOnly = scope == SongCompletionScope.BILIBILI
    Section(AppR.string.song_completion_scope) {
        MiuixSettingsSegmentedTabs(
            labels = listOf(
                stringResource(AppR.string.song_completion_scope_bili, videoCount),
                stringResource(AppR.string.song_completion_scope_all, total)
            ),
            selectedIndex = scope.ordinal,
            onSelectedIndexChange = { onChange(SongCompletionScope.entries[it]) }
        )
        Note(if (videosOnly) AppR.string.song_completion_scope_bili_desc else AppR.string.song_completion_scope_all_desc)
    }
}

@Composable
private fun PartsSection(hasVideos: Boolean, parts: Set<SongCompletionPart>, onChange: (Set<SongCompletionPart>) -> Unit) {
    // 只有视频标题需要换，没有视频时不必问
    val shown = SongCompletionPart.entries.filter { hasVideos || it != SongCompletionPart.NAMES }
    var explained by remember { mutableStateOf(shown.first()) }
    Section(AppR.string.song_completion_parts) {
        SongCompletionPartTiles(shown, parts, onSelect = { part, selected ->
            explained = part
            onChange(if (selected) parts + part else parts - part)
        })
        Note(explained.description)
    }
}

@Composable
private fun WordTimingSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    val controller by rememberLyricAlignController()
    val setup by produceState(LyricAlignSetup(), controller) { controller?.state?.collect { value = it } }
    if (!setup.supported) return
    val installed = setup.install == KaraokeInstallState.Installed
    Column {
        CurationSwitchRow(
            title = stringResource(AppR.string.song_completion_time_words),
            description = stringResource(AppR.string.song_completion_time_words_desc),
            checked = checked && installed,
            onCheckedChange = onChange,
            enabled = installed
        )
        AnimatedVisibility(
            visible = !installed && setup.install != KaraokeInstallState.Unknown,
            enter = fadeIn() + expandVertically(NeriMotion.smooth()),
            exit = fadeOut() + shrinkVertically(NeriMotion.smooth())
        ) {
            Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                WordAlignmentStatusContent(
                    installStatus(setup.install, AppR.string.song_completion_time_words_install),
                    rememberWordAlignmentActions(controller, enableOnImport = false) {}
                )
            }
        }
        AnimatedVisibility(
            visible = checked && installed,
            enter = fadeIn() + expandVertically(NeriMotion.smooth()),
            exit = fadeOut() + shrinkVertically(NeriMotion.smooth())
        ) {
            ListeningCost(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
        }
    }
}

@Composable
private fun ListeningCost(modifier: Modifier) {
    val canDownload by produceState(true) {
        value = withContext(Dispatchers.IO) { LyricWordAlignment.libraryOrNull()?.canDownloadAudio() != false }
    }
    Text(
        text = stringResource(if (canDownload) AppR.string.song_completion_time_words_cost else AppR.string.song_completion_time_words_metered),
        style = MaterialTheme.typography.bodySmall,
        color = if (canDownload) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        modifier = modifier
    )
}

@Composable
private fun Section(@StringRes title: Int, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
private fun Note(@StringRes text: Int) {
    SwappingText(
        text = stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun SwitchCard(content: @Composable () -> Unit) {
    Surface(shape = neriRoundedShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column { content() }
    }
}

/** 列表里地方小，只写最短的 */
internal val SongCompletionPart.shortLabel: Int
    @StringRes get() = if (this == SongCompletionPart.NAMES) AppR.string.song_completion_part_names_short else label

internal val SongCompletionPart.label: Int
    @StringRes get() = when (this) {
        SongCompletionPart.NAMES -> AppR.string.song_completion_part_names
        SongCompletionPart.COVER -> AppR.string.song_completion_part_cover
        SongCompletionPart.LYRICS -> AppR.string.song_completion_part_lyrics
    }

private val SongCompletionPart.description: Int
    @StringRes get() = when (this) {
        SongCompletionPart.NAMES -> AppR.string.song_completion_part_names_desc
        SongCompletionPart.COVER -> AppR.string.song_completion_part_cover_desc
        SongCompletionPart.LYRICS -> AppR.string.song_completion_part_lyrics_desc
    }
