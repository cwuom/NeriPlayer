package moe.ouom.neriplayer.core.player.lifecycle.runtime

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager

internal object PlayerManagerRuntimeSessionPort : PlayerRuntimeSessionPort {
    override fun onUsbToggleTimeout(reason: String) {
        PlayerManager.markUsbExclusivePlaybackPreparing(false, reason)
    }

    override fun pauseForSleepTimer() {
        PlayerManager.pauseForSleepTimer()
    }

    override fun onSleepTimerStateChanged() {
        if (PlayerManager.isPlayerInitialized()) PlayerManager.syncExoRepeatMode()
        DlnaCastManager.invalidateQueuedNext()
    }
}
