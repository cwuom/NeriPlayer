package moe.ouom.neriplayer.ui.component.playlist.prepare

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.prepare.PrepareAdmission
import moe.ouom.neriplayer.core.player.prepare.PrepareItem
import moe.ouom.neriplayer.core.player.prepare.PrepareProgress
import moe.ouom.neriplayer.core.player.prepare.SongPreparation
import moe.ouom.neriplayer.core.player.prepare.SongPreparationController
import moe.ouom.neriplayer.core.player.spatial.SpatialAudio
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentAction
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentStatusContent
import moe.ouom.neriplayer.ui.component.lyrics.installStatus
import moe.ouom.neriplayer.ui.component.lyrics.rememberLyricAlignController
import moe.ouom.neriplayer.ui.component.lyrics.rememberWordAlignmentActions
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSheetFrame
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSheetHeader
import moe.ouom.neriplayer.ui.screen.playlist.curation.CurationSwitchRow
import moe.ouom.neriplayer.ui.screen.playlist.curation.localCurationMaxHeight
import moe.ouom.neriplayer.ui.screen.tab.settings.component.rememberAutoSettingSpecRepository
import moe.ouom.neriplayer.ui.theme.NeriMotion
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.R as AppR

/** 选好要提前算哪几项，排进后台；已经有名单在做时，上面显示做到哪了 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SongPrepareSheet(songs: List<SongItem>, onStarted: () -> Unit, onDismissRequest: () -> Unit) {
    val controller = remember { SongPreparation.controllerOrNull() } ?: return
    val progress by controller.progress.collectAsStateWithLifecycle()
    val alignment by rememberLyricAlignController()
    val setup by produceState(LyricAlignSetup(), alignment) { alignment?.state?.collect { value = it } }
    CurationSheetFrame(rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)), onDismissRequest) {
        CurationSheetHeader(
            title = stringResource(CoreCommonR.string.song_prepare_title),
            subtitle = pluralStringResource(AppR.plurals.song_completion_song_count, songs.size, songs.size),
            onClose = onDismissRequest
        )
        SongPrepareContent(
            songs = songs.size,
            progress = progress,
            setup = setup,
            spatialEnabled = rememberSpatialEnabled(),
            actions = remember(controller, songs) { controller.actions(songs, onStarted) },
            onModelAction = rememberWordAlignmentActions(alignment, enableOnImport = false) {}
        )
    }
}

/** 空间音频开着没有；手机没有系统空间音频时为空，不显示这一项 */
@Composable
private fun rememberSpatialEnabled(): Boolean? {
    if (!remember { SpatialAudio.supported() }) return null
    val setting = AutoSettingsSchema.playback.spatialAudioEnabled
    val repository = rememberAutoSettingSpecRepository()
    val enabled by remember(repository) { repository.flow(setting) }.collectAsStateWithLifecycle(setting.defaultValue)
    return enabled
}

@Immutable
internal class SongPrepareActions(
    val onStart: suspend (Set<PrepareItem>) -> PrepareAdmission,
    /** 选中的歌全排上了 */
    val onStarted: () -> Unit,
    val onPause: () -> Unit,
    val onResume: () -> Unit,
    val onClear: () -> Unit
)

internal fun SongPreparationController.actions(songs: List<SongItem>, onStarted: () -> Unit) = SongPrepareActions(
    onStart = { start(songs, it) },
    onStarted = onStarted,
    onPause = ::pause,
    onResume = ::resume,
    onClear = ::clear
)

@Composable
internal fun SongPrepareContent(
    songs: Int,
    progress: PrepareProgress,
    setup: LyricAlignSetup,
    spatialEnabled: Boolean?,
    actions: SongPrepareActions,
    onModelAction: (WordAlignmentAction) -> Unit
) {
    val scope = rememberStorageSafeScope()
    // 没全排上时留在这里说明，选中的歌也都留着
    var admission by remember(songs) { mutableStateOf<PrepareAdmission?>(null) }
    var lyrics by rememberSaveable { mutableStateOf(true) }
    var mood by rememberSaveable { mutableStateOf(true) }
    // 没碰过时跟着设置走：没开的话，算了也听不到
    var surround by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val placed = spatialEnabled != null && (surround ?: spatialEnabled)
    val chosen = buildSet {
        if (lyrics && setup.installed) add(PrepareItem.LYRICS)
        if (mood) add(PrepareItem.MOOD)
        if (placed) add(PrepareItem.SPATIAL)
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(
            Modifier.heightIn(max = localCurationMaxHeight(0.62f)).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AnimatedVisibility(
                visible = progress.active,
                enter = fadeIn() + expandVertically(NeriMotion.smooth()),
                exit = fadeOut() + shrinkVertically(NeriMotion.smooth())
            ) { PrepareProgressCard(progress, actions) }
            Surface(shape = neriRoundedShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column {
                    if (setup.supported) LyricsRow(setup, lyrics, onModelAction) { lyrics = it }
                    CurationSwitchRow(
                        title = stringResource(CoreCommonR.string.song_prepare_mood),
                        description = stringResource(CoreCommonR.string.song_prepare_mood_desc),
                        checked = mood,
                        onCheckedChange = { mood = it }
                    )
                    spatialEnabled?.let { enabled -> SpatialRow(enabled, placed) { surround = it } }
                }
            }
            Note(stringResource(CoreCommonR.string.song_prepare_intro))
            roomNote(songs, progress, admission.takeIf { progress.active })?.let { Note(it) }
        }
        // 名单满了也能按：已经在排队的歌还可以补上新选的项目
        val start: () -> Unit = {
            scope.launch {
                val result = actions.onStart(chosen)
                if (result.refused > 0) admission = result else actions.onStarted()
            }
        }
        HapticButton(onClick = start, enabled = chosen.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(CoreCommonR.string.song_prepare_start))
        }
    }
}

/** 名单装不下选中的歌时说什么 */
@Composable
private fun roomNote(songs: Int, progress: PrepareProgress, admission: PrepareAdmission?): String? = when {
    admission != null && admission.accepted > 0 -> stringResource(CoreCommonR.string.song_prepare_partly_added, admission.accepted)
    admission != null || songs > 0 && progress.room == 0 -> stringResource(CoreCommonR.string.song_prepare_full)
    songs > progress.room -> stringResource(CoreCommonR.string.song_prepare_limit, progress.room)
    else -> null
}

private val LyricAlignSetup.installed: Boolean get() = install == KaraokeInstallState.Installed

/** 模型没装好时先在这里装；装好了但设置里没开，要说清楚为什么看不到效果 */
@Composable
private fun LyricsRow(setup: LyricAlignSetup, checked: Boolean, onModelAction: (WordAlignmentAction) -> Unit, onCheckedChange: (Boolean) -> Unit) {
    CurationSwitchRow(
        title = stringResource(CoreCommonR.string.settings_lyric_word_alignment),
        description = stringResource(CoreCommonR.string.song_prepare_lyrics_desc),
        checked = checked && setup.installed,
        onCheckedChange = onCheckedChange,
        enabled = setup.installed
    )
    AnimatedVisibility(
        visible = !setup.installed && setup.install != KaraokeInstallState.Unknown,
        enter = fadeIn() + expandVertically(NeriMotion.smooth()),
        exit = fadeOut() + shrinkVertically(NeriMotion.smooth())
    ) {
        Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            CompositionLocalProvider(
                LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant, LocalTextStyle provides MaterialTheme.typography.bodySmall
            ) { WordAlignmentStatusContent(installStatus(setup.install, CoreCommonR.string.lyric_offset_calibrate_model), onModelAction) }
        }
    }
    AnimatedVisibility(visible = checked && setup.installed && !setup.enabled) {
        Note(stringResource(CoreCommonR.string.song_prepare_alignment_off), Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp))
    }
}

@Composable
private fun SpatialRow(enabled: Boolean, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    CurationSwitchRow(
        title = stringResource(CoreCommonR.string.settings_spatial_audio),
        description = stringResource(CoreCommonR.string.song_prepare_spatial_desc),
        checked = checked,
        onCheckedChange = onCheckedChange
    )
    if (checked && !enabled) Note(stringResource(CoreCommonR.string.song_prepare_spatial_off), Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp))
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = 4.dp)
    )
}
