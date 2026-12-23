package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModAsk
import moe.ouom.neriplayer.mod.dialog.ModDialogStyle
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText
import moe.ouom.neriplayer.ui.screen.mod.ask.ModAskBox
import moe.ouom.neriplayer.ui.screen.mod.ask.ModAskSheet
import moe.ouom.neriplayer.ui.screen.mod.ask.ModProgressBox
import moe.ouom.neriplayer.ui.screen.mod.ask.rememberModAskState

/** 模组用 `neri.ui.dialog` 和 `neri.ui.progress` 弹出来的内容，在哪个页面都能显示 */
@Composable
internal fun ModAskHost(mods: AppMods = AppContainer.mods) {
    val ask by mods.screen.ask.collectAsStateWithLifecycle()
    val working by mods.screen.working.collectAsStateWithLifecycle()
    val consent by mods.screen.consent.collectAsStateWithLifecycle()
    // 问话的时候进度先让开，答完再接着显示，不会两层叠在一起
    ask?.let { ModAskDialog(it) } ?: consent?.let { ModConsentDialog(it) }
        ?: working.lastOrNull()?.let { OriginalAppText { ModProgressBox(it) } }
    ModHintHost(mods)
}

/** 样子由应用来画，并且始终写明来自哪个模组，模组没法装成应用自己的提示 */
@Composable
internal fun ModAskDialog(ask: ModAsk) = OriginalAppText {
    val state = rememberModAskState(ask)
    if (ask.dialog.style == ModDialogStyle.Sheet) ModAskSheet(state) else ModAskBox(state)
}
