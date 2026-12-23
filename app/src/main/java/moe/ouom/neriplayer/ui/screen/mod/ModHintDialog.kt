package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.ui.component.overlay.ScrollableDialogColumn
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.account.ModLoginDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsTextButton

/** 模组不让放时的提示，以及从那里打开的登录窗口。应用在哪一页都能弹出来 */
@Composable
internal fun ModHintHost(mods: AppMods) {
    val hint by mods.screen.hint.collectAsStateWithLifecycle()
    val signingIn by mods.screen.signingIn.collectAsStateWithLifecycle()
    hint?.let {
        val close = { mods.screen.hint.value = null }
        ModHintDialog(mods.nameOf(it.action.modId), it.message, mods.screen.titleOf(it.action), close) { mods.follow(it.action) }
    }
    signingIn?.let(mods.manager::find)?.let { ModLoginDialog(it) { mods.screen.signingIn.value = null } }
}

/** [title] 是模组的名字，用户才知道这句话是谁说的 */
@Composable
internal fun ModHintDialog(title: String, message: String, button: String, onClose: () -> Unit, onAction: () -> Unit) = OriginalAppText {
    MiuixSettingsDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = { ScrollableDialogColumn { Text(message) } },
        confirmButton = {
            MiuixSettingsTextButton(onClick = {
                onClose()
                onAction()
            }) { Text(button) }
        },
        dismissButton = { MiuixSettingsTextButton(onClick = onClose) { Text(stringResource(CoreCommonR.string.action_close)) } }
    )
}
