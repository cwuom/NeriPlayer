package moe.ouom.neriplayer.ui.screen.tab.settings.component.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentStatusContent
import moe.ouom.neriplayer.ui.component.lyrics.rememberLyricAlignController
import moe.ouom.neriplayer.ui.component.lyrics.rememberWordAlignmentActions
import moe.ouom.neriplayer.ui.component.lyrics.wordAlignmentStatus
import moe.ouom.neriplayer.ui.screen.tab.settings.component.AutoSettingSpecListItem
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsSwitch

/** 自动生成逐词歌词的开关，下载、导入的进度和失败原因直接写在说明里；下面是跟着它走的始终校准 */
@Composable
internal fun SettingsLyricWordAlignmentItem(
    highlightTargetId: String? = null,
    highlightPulse: Int = 0,
    onHighlightFinished: (() -> Unit)? = null
) {
    val controller by rememberLyricAlignController()
    val setup by produceState(LyricAlignSetup(), controller) {
        controller?.state?.collect { value = it }
    }
    AutoSettingSpecListItem(
        setting = AutoSettingsSchema.lyricSource.wordAlignmentEnabled,
        enabled = setup.supported,
        supportingContent = {
            WordAlignmentStatusContent(wordAlignmentStatus(setup), rememberWordAlignmentActions(controller, enableOnImport = true) {})
        },
        trailingContent = {
            MiuixSettingsSwitch(
                checked = setup.enabled,
                onCheckedChange = { controller?.setEnabled(it) },
                enabled = setup.supported
            )
        },
        highlightTargetId = highlightTargetId,
        highlightPulse = highlightPulse,
        onHighlightFinished = onHighlightFinished,
        onClick = { controller?.setEnabled(!setup.enabled) }
    )
    val setAlways: (Boolean) -> Unit = { controller?.setAlwaysCalibrate(it) }
    AutoSettingSpecListItem(
        setting = AutoSettingsSchema.lyricSource.wordAlignmentAlwaysCalibrate,
        enabled = setup.enabled,
        trailingContent = { MiuixSettingsSwitch(checked = setup.alwaysCalibrate, onCheckedChange = setAlways, enabled = setup.enabled) },
        highlightTargetId = highlightTargetId,
        highlightPulse = highlightPulse,
        onHighlightFinished = onHighlightFinished,
        onClick = { setAlways(!setup.alwaysCalibrate) }
    )
}
