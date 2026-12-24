package moe.ouom.neriplayer.activity

import android.content.Context
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModHint
import moe.ouom.neriplayer.data.model.extension.ModAction
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.ui.feedback.AppFeedback

internal sealed interface PlayerEventPresentation {
    /** 需要用户确认的提示，例如登录或播放失败 */
    data class Dialog(val message: String) : PlayerEventPresentation

    /** 模组放不了，旁边有它给的按钮 */
    data class ModDialog(val message: String, val action: ModAction) : PlayerEventPresentation

    /** 播放被 USB 独占拦下，除了提示还要给出关闭独占并继续播放的选项 */
    data class UsbExclusiveBlocked(val message: String) : PlayerEventPresentation

    /** 自动消失的提示，不打断当前操作 */
    data class Notice(val message: String, val action: ModAction? = null) : PlayerEventPresentation

    /** 目录授权失效，交给独立弹窗提供重新授权入口 */
    data class StoragePermission(val event: PlayerEvent.StoragePermissionLost) : PlayerEventPresentation
}

internal fun playerEventPresentation(event: PlayerEvent): PlayerEventPresentation = when (event) {
    is PlayerEvent.ShowLoginPrompt -> PlayerEventPresentation.Dialog(event.message)
    is PlayerEvent.ShowError ->
        event.action?.let { PlayerEventPresentation.ModDialog(event.message, it) } ?: PlayerEventPresentation.Dialog(event.message)
    is PlayerEvent.UsbExclusivePlaybackBlocked -> PlayerEventPresentation.UsbExclusiveBlocked(event.message)
    is PlayerEvent.ShowNotice -> PlayerEventPresentation.Notice(event.message, event.action)
    is PlayerEvent.StoragePermissionLost -> PlayerEventPresentation.StoragePermission(event)
}

internal fun PlayerEventPresentation.ModDialog.show(mods: AppMods) {
    mods.screen.hint.value = ModHint(message, action)
}

internal fun PlayerEventPresentation.Notice.show(context: Context, mods: AppMods) {
    val action = action ?: return AppFeedback.show(context, message)
    AppFeedback.showWithAction(context, message, mods.screen.titleOf(action)) { mods.follow(action) }
}
