package moe.ouom.neriplayer.ui.tv.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import moe.ouom.neriplayer.data.model.playback.forSource
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.lyrics.offset.LYRIC_DEFAULT_OFFSET_STEP_MS
import moe.ouom.neriplayer.ui.bigscreen.collection.BigAddToPlaylistRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.component.BigStepRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.mod.BigModMenuRows
import moe.ouom.neriplayer.ui.bigscreen.mod.BigModPlayerRows
import moe.ouom.neriplayer.ui.bigscreen.settings.BigLyricSizeRow
import moe.ouom.neriplayer.ui.bigscreen.settings.BigPresetRow
import moe.ouom.neriplayer.ui.bigscreen.settings.BigSpecSwitch
import moe.ouom.neriplayer.ui.bigscreen.settings.BigSpeedRow
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.formatLyricOffset
import moe.ouom.neriplayer.ui.screen.nowplaying.lyrics.resolveLyricOffsetSliderRange
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.util.format.formatDuration

/** 播放页的更多选项 */
@Composable
internal fun ColumnScope.TvPlayerMenu(panels: BigPanelState) {
    val screen = LocalBigScreen.current
    val repo = AppContainer.settingsRepo
    val scope = rememberStorageSafeScope()
    val song by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val info by PlayerManager.currentPlaybackAudioInfoFlow.collectAsStateWithLifecycle()
    val timer by PlayerManager.sleepTimerManager.timerState.collectAsStateWithLifecycle()
    val translation by repo.showLyricTranslationFlow.collectAsStateWithLifecycle(initialValue = true)
    val phonetic by repo.lyricTranslationUsePhoneticFlow.collectAsStateWithLifecycle(initialValue = false)
    val qualityTitle = stringResource(CoreCommonR.string.nowplaying_quality_switch_title)
    val timerTitle = stringResource(CoreCommonR.string.sleep_timer_title)
    val off = stringResource(AppR.string.tv_off)
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        info?.takeIf { it.qualityOptions.size > 1 }?.let { audio ->
            BigOptionRow(
                title = qualityTitle, value = audio.qualityLabel, icon = Icons.Rounded.HighQuality,
                onClick = { panels.show(qualityTitle) { TvPlaybackQuality(panels) } }
            )
        }
        BigOptionRow(
            title = timerTitle, value = if (timer.isActive) formatRemaining(timer) else off, icon = Icons.Rounded.Bedtime,
            onClick = { panels.show(timerTitle) { TvSleepTimer(timer.isActive, panels) } }
        )
        TvKaraokeRow(panels)
        BigPresetRow(panels, Icons.Rounded.GraphicEq)
        BigSpeedRow(panels, Icons.Rounded.Speed)
        BigLyricSizeRow(panels, Icons.Rounded.FormatSize)
        song?.let { TvLyricOffsetRow(it) }
        BigOptionRow(
            title = stringResource(CoreCommonR.string.lyrics_translation), switched = translation, icon = Icons.Rounded.Translate,
            onClick = { scope.launch { repo.setShowLyricTranslation(!translation) } }
        )
        BigOptionRow(
            title = stringResource(CoreCommonR.string.lyrics_translation_use_phonetic), switched = phonetic,
            icon = Icons.Rounded.RecordVoiceOver,
            onClick = { scope.launch { repo.setLyricTranslationUsePhonetic(!phonetic) } }
        )
        song?.let { BigAddToPlaylistRow(it, screen, panels) }
        song?.takeIf { !LocalSongSupport.isLocalSong(it, screen.context) }?.let { playing ->
            BigOptionRow(stringResource(CoreCommonR.string.download_to_local), icon = Icons.Rounded.Download, onClick = {
                GlobalDownloadManager.startDownload(screen.context, playing)
                panels.close()
                screen.tell(screen.context.getString(CoreCommonR.string.download_starting, playing.displayName()))
            })
        }
        song?.let { BigModMenuRows(it, onPicked = panels::close) }
        BigModPlayerRows(onPicked = panels::close)
        TvNoSoundRow(panels)
    }
}

/** 连着按几下只写最后一次；面板关掉以后也要写完，所以挂在应用上 */
private class LyricOffsetEdit(private val song: SongItem) {
    var millis by mutableLongStateOf(song.userLyricOffsetMs)
        private set

    /** 手机上可以校准到常用范围以外，这里接着原来的数调 */
    private val range = resolveLyricOffsetSliderRange(song.userLyricOffsetMs)
    private var saving: Job? = null

    fun move(by: Long) {
        millis = (millis + by).coerceIn(range.min, range.max)
        val target = millis
        saving?.cancel()
        saving = AppContainer.launchBackgroundIo {
            delay(OffsetSettleMillis)
            withContext(NonCancellable) { PlayerManager.updateUserLyricOffset(song, target) }
        }
    }
}

private const val OffsetSettleMillis = 250L

/** 手机上一格 50 毫秒，电视上一下一下按，一格大一点 */
private const val OffsetStepMillis = LYRIC_DEFAULT_OFFSET_STEP_MS * 2

@Composable
private fun TvLyricOffsetRow(song: SongItem) {
    val edit = remember(song.stableKey()) { LyricOffsetEdit(song) }
    BigStepRow(
        title = stringResource(CoreCommonR.string.lyrics_adjust_offset),
        value = formatLyricOffset(edit.millis),
        icon = Icons.Rounded.Timer,
        onLess = { edit.move(-OffsetStepMillis) },
        onMore = { edit.move(OffsetStepMillis) }
    )
}

@Composable
private fun TvNoSoundRow(panels: BigPanelState) {
    val title = stringResource(CoreCommonR.string.no_sound_title)
    BigOptionRow(title, icon = Icons.AutoMirrored.Rounded.VolumeOff, onClick = {
        panels.show(title) {
            Text(
                stringResource(CoreCommonR.string.no_sound_offer), style = BigText.body,
                color = LocalContentColor.current.copy(alpha = 0.8f), modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
            BigSpecSwitch(AutoSettingsSchema.playback.compatiblePlaybackEnabled, summaryRes = 0)
        }
    })
}

private fun formatRemaining(state: SleepTimerState): String =
    if (state.remainingMillis > 0L) formatDuration(state.remainingMillis) else "•"

@Composable
private fun TvPlaybackQuality(panels: BigPanelState) {
    val latest by PlayerManager.currentPlaybackAudioInfoFlow.collectAsStateWithLifecycle()
    val preferred by PlayerManager.preferredQualityKeys.collectAsStateWithLifecycle()
    val info = latest?.takeIf { it.qualityOptions.size > 1 }
    // 面板开着时换到了不能选音质的歌，上一首的选项不能留在这里
    LaunchedEffect(info == null) { if (info == null) panels.close() }
    if (info == null) return
    val selected = preferred.forSource(info.source) ?: info.qualityKey
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        info.qualityOptions.forEach { option ->
            BigOptionRow(option.label, summary = option.detail, checked = option.key == selected, onClick = {
                PlayerManager.changeCurrentPlaybackQuality(option.key)
                panels.close()
            })
        }
    }
}

private val SleepMinutes = listOf(15, 30, 45, 60, 90, 120)

@Composable
private fun TvSleepTimer(active: Boolean, panels: BigPanelState) {
    val timer = PlayerManager.sleepTimerManager
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (active) BigOptionRow(stringResource(CoreCommonR.string.sleep_timer_cancel), icon = Icons.Rounded.Close, onClick = {
            timer.cancel()
            panels.close()
        })
        SleepMinutes.forEach { minutes ->
            BigOptionRow(pluralStringResource(AppR.plurals.tv_minutes, minutes, minutes), onClick = {
                timer.startCountdown(minutes)
                panels.close()
            })
        }
        BigOptionRow(stringResource(CoreCommonR.string.sleep_timer_finish_current), onClick = {
            timer.startFinishCurrent()
            panels.close()
        })
        BigOptionRow(stringResource(CoreCommonR.string.sleep_timer_finish_playlist), onClick = {
            timer.startFinishPlaylist()
            panels.close()
        })
    }
}
