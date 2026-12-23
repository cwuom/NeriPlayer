package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.ui.playback.visual.mod.OriginalAppText

/**
 * 连进来的 AI 工具交上来新模组，或者要新的权限时，在哪个页面都弹出来问
 *
 * 只有这里能同意，用户不点就什么也不会发生
 */
@Composable
internal fun ModProposalHost(mods: AppMods = AppContainer.mods) {
    val waiting by mods.workshop.proposals.collectAsStateWithLifecycle()
    val proposal = waiting.firstOrNull() ?: return
    OriginalAppText {
        ModInstallSheet(proposal.preview, { mods.workshop.decline(proposal) }, fromAssistant = true) { mods.approve(proposal, it) }
    }
}
