package moe.ouom.neriplayer.ui.component.lyrics

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import moe.ouom.neriplayer.ui.feedback.launchOrShowUnavailable
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.format.formatFileSize
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignController
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignProgress
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignUpdate
import moe.ouom.neriplayer.core.player.lyrics.align.LyricWordAlignment
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.ui.component.common.RestingBaselines
import moe.ouom.neriplayer.ui.component.common.RollingText
import moe.ouom.neriplayer.ui.component.common.swapText
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.screen.tab.settings.update.GitHubProxyOffer
import moe.ouom.neriplayer.ui.theme.NeriMotion.spring
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import kotlin.math.roundToInt
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR

/** 状态文字下面可以点的那个操作 */
internal enum class WordAlignmentAction(@param:StringRes val label: Int) {
    DOWNLOAD(CoreCommonR.string.karaoke_download),
    RETRY(CoreCommonR.string.karaoke_download_retry),
    /** 连不上 GitHub 时改用代理；用户同意开启以后才会执行 */
    USE_PROXY(AppR.string.app_update_action_use_proxy),
    IMPORT(CoreCommonR.string.karaoke_import),
    DELETE(CoreCommonR.string.karaoke_model_delete),
    RECALIBRATE(CoreCommonR.string.lyric_word_alignment_recalibrate),
    RESTORE(CoreCommonR.string.lyric_word_alignment_restore)
}

/** 开关下面的一行说明；[progress] 为空时没有进度条，小于 0 表示还不知道进度 */
internal data class WordAlignmentStatus(
    @param:StringRes val text: Int,
    val arguments: List<Any> = emptyList(),
    val progress: Float? = null,
    val actions: List<WordAlignmentAction> = emptyList()
)

internal const val UNKNOWN_PROGRESS = -1f

/** 这首歌的原始歌词和对齐进度 */
internal class SongWordAlignment(val lyrics: List<LyricEntry>, val update: LyricAlignUpdate) {
    /** 歌词自带逐词时间，用户选了或者开着始终校准才改 */
    val hasWords: Boolean = lyrics.any { !it.words.isNullOrEmpty() }
}

/** [song] 为空时只说明功能本身，用在设置页 */
internal fun wordAlignmentStatus(setup: LyricAlignSetup, song: SongWordAlignment? = null): WordAlignmentStatus = when {
    !setup.supported -> WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_device)
    !setup.enabled && setup.install == KaraokeInstallState.Installed && song == null -> WordAlignmentStatus(
        CoreCommonR.string.lyric_word_alignment_installed, actions = listOf(WordAlignmentAction.DELETE)
    )
    // 打开开关会直接下载；连不上 GitHub 的设备在这里选文件
    !setup.enabled -> if (song == null) introduction(WordAlignmentAction.IMPORT) else introduction()
    setup.install != KaraokeInstallState.Installed -> installStatus(setup.install, CoreCommonR.string.settings_lyric_word_alignment_desc)
    song == null -> readyStatus(setup.alwaysCalibrate)
    else -> songStatus(song)
}

private fun readyStatus(alwaysCalibrate: Boolean) = WordAlignmentStatus(
    if (alwaysCalibrate) CoreCommonR.string.lyric_word_alignment_ready_always else CoreCommonR.string.lyric_word_alignment_ready
)

private fun introduction(vararg actions: WordAlignmentAction) =
    WordAlignmentStatus(CoreCommonR.string.settings_lyric_word_alignment_desc, actions = actions.asList())

/** [introduction] 是还没有开始下载时的说明 */
internal fun installStatus(install: KaraokeInstallState, @StringRes introduction: Int): WordAlignmentStatus = when (install) {
    is KaraokeInstallState.Downloading -> downloadStatus(install)
    is KaraokeInstallState.Failed -> WordAlignmentStatus(failureText(install.reason), actions = failureActions(install.reason))
    KaraokeInstallState.Importing -> WordAlignmentStatus(CoreCommonR.string.karaoke_importing, progress = UNKNOWN_PROGRESS)
    // 设置是从别的设备恢复来的，流量由用户决定什么时候用
    KaraokeInstallState.NotInstalled ->
        WordAlignmentStatus(introduction, actions = listOf(WordAlignmentAction.DOWNLOAD, WordAlignmentAction.IMPORT))
    else -> WordAlignmentStatus(introduction)
}

private fun downloadStatus(download: KaraokeInstallState.Downloading): WordAlignmentStatus {
    if (download.totalBytes <= 0L) {
        return WordAlignmentStatus(CoreCommonR.string.karaoke_downloading_connecting, progress = UNKNOWN_PROGRESS)
    }
    return WordAlignmentStatus(
        text = CoreCommonR.string.karaoke_downloading_model,
        arguments = listOf(formatFileSize(download.downloadedBytes), formatFileSize(download.totalBytes)),
        progress = download.fraction
    )
}

// 通用的失败原因沿用卡拉 OK 的文案；那边把导入放在“模型”里，没有发布时要换一种说法
@StringRes
private fun failureText(failure: KaraokeInstallFailure): Int = when (failure) {
    KaraokeInstallFailure.NETWORK -> CoreCommonR.string.karaoke_install_failed_network
    KaraokeInstallFailure.NOT_PUBLISHED -> CoreCommonR.string.lyric_word_alignment_not_published
    KaraokeInstallFailure.APP_TOO_OLD -> CoreCommonR.string.karaoke_install_failed_app_too_old
    KaraokeInstallFailure.STORAGE -> CoreCommonR.string.karaoke_install_failed_storage
    KaraokeInstallFailure.CORRUPTED -> CoreCommonR.string.karaoke_install_failed_corrupted
    KaraokeInstallFailure.UNRECOGNIZED_FILE -> CoreCommonR.string.karaoke_install_failed_unrecognized
    KaraokeInstallFailure.INCOMPLETE_FILES -> CoreCommonR.string.karaoke_install_failed_incomplete
}

/** 选错文件时先让用户重选；这时写“重试”会让人以为是重新导入 */
private fun failureActions(failure: KaraokeInstallFailure): List<WordAlignmentAction> = when (failure) {
    KaraokeInstallFailure.UNRECOGNIZED_FILE,
    KaraokeInstallFailure.INCOMPLETE_FILES -> listOf(WordAlignmentAction.IMPORT, WordAlignmentAction.DOWNLOAD)
    KaraokeInstallFailure.NETWORK ->
        listOf(WordAlignmentAction.RETRY, WordAlignmentAction.USE_PROXY, WordAlignmentAction.IMPORT)
    else -> listOf(WordAlignmentAction.RETRY, WordAlignmentAction.IMPORT)
}

/** 自带逐词时间的歌词，换到哪一步都能换回去 */
private fun songStatus(song: SongWordAlignment): WordAlignmentStatus = when (val update = song.update) {
    LyricAlignUpdate.Idle -> idleStatus(song)
    is LyricAlignUpdate.Aligned -> if (update.shiftOnly) ShiftedStatus else WordAlignmentStatus(
        if (song.hasWords) CoreCommonR.string.lyric_word_alignment_recalibrated else CoreCommonR.string.lyric_word_alignment_done,
        listOf(update.alignedLines, update.totalLines)
    ).restorable(song)
    is LyricAlignProgress -> progressStatus(update).restorable(song)
}

/** 只挪了偏移时，还可以选择全部换成听出来的 */
private val ShiftedStatus = WordAlignmentStatus(
    CoreCommonR.string.lyric_word_alignment_shifted,
    actions = listOf(WordAlignmentAction.RECALIBRATE, WordAlignmentAction.RESTORE)
)

private fun WordAlignmentStatus.restorable(song: SongWordAlignment): WordAlignmentStatus =
    if (song.hasWords) copy(actions = listOf(WordAlignmentAction.RESTORE)) else this

private fun idleStatus(song: SongWordAlignment): WordAlignmentStatus = when {
    song.lyrics.isEmpty() -> WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_no_lyrics)
    song.hasWords -> WordAlignmentStatus(
        CoreCommonR.string.lyric_word_alignment_native, actions = listOf(WordAlignmentAction.RECALIBRATE)
    )
    else -> WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_ready)
}

/** 生成逐词时间和校准偏移都会经过的状态 */
internal fun progressStatus(update: LyricAlignProgress): WordAlignmentStatus = when (update) {
    LyricAlignUpdate.Idle -> WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_ready)
    LyricAlignUpdate.WaitingForAudio -> WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_waiting)
    is LyricAlignUpdate.Listening -> listeningStatus(update.progress)
    LyricAlignUpdate.NoMatch -> WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_no_match)
    LyricAlignUpdate.UnsupportedLyrics -> WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_language)
    LyricAlignUpdate.Failed -> WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_failed)
}

private fun listeningStatus(progress: Float): WordAlignmentStatus =
    if (progress <= 0f) {
        WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_reading, progress = UNKNOWN_PROGRESS)
    } else {
        WordAlignmentStatus(
            CoreCommonR.string.lyric_word_alignment_listening, listOf((progress * 100).roundToInt()), progress
        )
    }

/** 建立总控要读几个系统文件，放到后台；准备好之前和不可用时都是 null */
@Composable
internal fun rememberLyricAlignController(): State<LyricAlignController?> =
    produceState<LyricAlignController?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { LyricWordAlignment.controllerOrNull() }
    }

private val AnyFile = arrayOf("*/*")

/**
 * 状态文字下面的按钮要做的事；导入先打开系统的文件选择器
 *
 * [enableOnImport] 为假时导入完不打开自动生成；[onRecalibrate] 收到的是换成听出来的，还是换回原来的
 */
@Composable
internal fun rememberWordAlignmentActions(
    controller: LyricAlignController?,
    enableOnImport: Boolean,
    onRecalibrate: (Boolean) -> Unit
): (WordAlignmentAction) -> Unit {
    val context = LocalContext.current
    val resolver = context.applicationContext.contentResolver
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        controller?.importFrom(resolver, uris, enableOnImport)
    }
    return { action -> controller?.perform(action, onRecalibrate) { importer.launchOrShowUnavailable(context, AnyFile) } }
}

internal fun LyricAlignController.perform(
    action: WordAlignmentAction,
    onRecalibrate: (Boolean) -> Unit,
    chooseFiles: () -> Unit
) = when (action) {
    WordAlignmentAction.DOWNLOAD, WordAlignmentAction.RETRY, WordAlignmentAction.USE_PROXY -> download()
    WordAlignmentAction.IMPORT -> chooseFiles()
    WordAlignmentAction.DELETE -> delete()
    WordAlignmentAction.RECALIBRATE -> onRecalibrate(true)
    WordAlignmentAction.RESTORE -> onRecalibrate(false)
}

/** 也是两个按钮之间的距离 */
private val ActionEndPadding = 20.dp

/** 放在列表项的说明位置：一行字，需要时多一条细进度条和几个文字按钮 */
@Composable
internal fun WordAlignmentStatusContent(status: WordAlignmentStatus, onAction: (WordAlignmentAction) -> Unit) {
    Column {
        WordAlignmentStatusText(status, LocalTextStyle.current, LocalContentColor.current)
        WordAlignmentProgress(status.progress, Modifier.padding(top = 8.dp, bottom = 2.dp), keepsPlace = false)
        WordAlignmentActions(status.actions, onAction)
    }
}

/** 换一种状态时切换文字；同一种状态里只有数字在滚 */
@Composable
internal fun WordAlignmentStatusText(status: WordAlignmentStatus, style: TextStyle, color: Color) {
    val baselines = remember { RestingBaselines() }
    AnimatedContent(
        targetState = status,
        modifier = with(baselines) { Modifier.report() },
        contentKey = { it.text },
        transitionSpec = { swapText() },
        label = "wordAlignmentStatus"
    ) { shown ->
        val text = stringResource(shown.text, *shown.arguments.toTypedArray())
        val modifier = with(baselines) { Modifier.record(staying = transition.targetState == EnterExitState.Visible) }
        if (shown.progress == null) Text(text, modifier, color, style = style) else RollingText(text, style, modifier, color)
    }
}

@Composable
internal fun WordAlignmentActions(actions: List<WordAlignmentAction>, onAction: (WordAlignmentAction) -> Unit) {
    GitHubProxyOffer(onEnabled = { onAction(WordAlignmentAction.USE_PROXY) }) { askProxy ->
        if (actions.isEmpty()) return@GitHubProxyOffer
        FlowRow {
            actions.forEach { action ->
                val onClick = if (action == WordAlignmentAction.USE_PROXY) askProxy else ({ onAction(action) })
                if (onClick != null) WordAlignmentActionButton(action, onClick)
            }
        }
    }
}

@Composable
private fun WordAlignmentActionButton(action: WordAlignmentAction, onClick: () -> Unit) {
    HapticTextButton(
        onClick = onClick,
        // 按钮自带最小宽度，字少时文字会被居中；自己给一个，文字才能和上面的说明左对齐，间距也一致
        modifier = Modifier.defaultMinSize(minWidth = 1.dp),
        contentPadding = PaddingValues(end = ActionEndPadding)
    ) {
        Text(stringResource(action.label))
    }
}

/**
 * [progress] 为空时收起来，小于 0 表示还不知道进度
 *
 * [keepsPlace] 为真时只淡入淡出，用在本来就留了位置的地方
 */
@Composable
internal fun WordAlignmentProgress(progress: Float?, modifier: Modifier = Modifier, keepsPlace: Boolean = true) {
    val shown = lastProgress(progress)
    AnimatedVisibility(
        visible = progress != null,
        modifier = modifier,
        enter = if (keepsPlace) fadeIn(tween(160)) else fadeIn(tween(160)) + expandVertically(),
        // 先让它走满再消失
        exit = if (keepsPlace) fadeOut(tween(220, delayMillis = 180)) else fadeOut(tween(160)) + shrinkVertically()
    ) {
        ProgressLine(shown)
    }
}

/** 没有进度以后仍按最后的样子画，算完的那一下走满 */
@Composable
private fun lastProgress(progress: Float?): Float {
    val last = remember { floatArrayOf(UNKNOWN_PROGRESS) }
    if (progress != null) last[0] = progress
    return if (progress == null && last[0] >= 0f) 1f else last[0]
}

@Composable
private fun ProgressLine(progress: Float) {
    val modifier = Modifier
        .fillMaxWidth()
        .height(2.dp)
        .clip(neriRoundedShape(1.dp))
        .testTag("wordAlignmentProgress")
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    if (progress < 0f) {
        LinearProgressIndicator(modifier = modifier, trackColor = track)
        return
    }
    // 一次算 16 秒的音频，进度是一格一格到的，中间用动画补上
    val shown by animateFloatAsState(progress, spring(), label = "wordAlignmentProgress")
    LinearProgressIndicator(
        progress = { shown }, modifier = modifier, trackColor = track, gapSize = 0.dp, drawStopIndicator = {}
    )
}
