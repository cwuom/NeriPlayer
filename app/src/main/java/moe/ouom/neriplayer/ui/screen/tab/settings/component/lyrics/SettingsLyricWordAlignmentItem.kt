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

/** 自动对齐逐字歌词的开关，下载、导入的进度和失败原因直接写在说明里；下面是跟着它走的始终校准 */
@Composable
internal fun SettingsLyricWordAlignmentItem() {
    val controller by rememberLyricAlignController()
    val setup by produceState(LyricAlignSetup(), controller) {
        controller?.state?.collect { value = it }
    }
    // 总控在后台建立，准备好之前点了也没有用
    val switchable = controller != null && setup.supported
    val status = wordAlignmentStatus(setup).let { if (controller != null) it else it.copy(actions = emptyList()) }
    AutoSettingSpecListItem(
        setting = AutoSettingsSchema.lyricSource.wordAlignmentEnabled,
        enabled = switchable,
        supportingContent = {
            WordAlignmentStatusContent(status, rememberWordAlignmentActions(controller, enableOnImport = true) {})
        },
        trailingContent = {
            MiuixSettingsSwitch(
                checked = setup.enabled,
                onCheckedChange = { controller?.setEnabled(it) },
                enabled = switchable
            )
        },
        onClick = { controller?.setEnabled(!setup.enabled) }
    )
    val setAlways: (Boolean) -> Unit = { controller?.setAlwaysCalibrate(it) }
    AutoSettingSpecListItem(
        setting = AutoSettingsSchema.lyricSource.wordAlignmentAlwaysCalibrate,
        enabled = setup.enabled,
        trailingContent = { MiuixSettingsSwitch(checked = setup.alwaysCalibrate, onCheckedChange = setAlways, enabled = setup.enabled) },
        onClick = { setAlways(!setup.alwaysCalibrate) }
    )
}
