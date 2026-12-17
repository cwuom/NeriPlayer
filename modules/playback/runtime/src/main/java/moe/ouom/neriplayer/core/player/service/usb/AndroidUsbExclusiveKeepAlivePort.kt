package moe.ouom.neriplayer.core.player.service.usb

import android.content.Context
import android.os.SystemClock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.output.BackgroundAudioAnchor
import moe.ouom.neriplayer.core.player.service.PlaybackServicePlayerHost
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveSessionController
import moe.ouom.neriplayer.core.player.usb.session.UsbExclusiveWakeLock
import moe.ouom.neriplayer.core.player.policy.usb.isUsbExclusiveStreamInterfaceClaimed
import moe.ouom.neriplayer.core.player.policy.usb.keepalive.shouldShowUsbExclusiveFloatingKeepAlive
import moe.ouom.neriplayer.core.player.usb.system.UsbExclusiveFloatingKeepAlive
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveNativeState

internal interface UsbExclusiveKeepAliveServiceHost {
    fun foregroundStarted(): Boolean
    fun reassertForeground(reason: String): Boolean
    fun ensureForeground(): Boolean
    fun onForegroundFailure(reason: String)
    fun updatePlaybackPresentation()
}

internal fun tryForegroundPromotion(promote: () -> Boolean): Boolean = try {
    promote()
} catch (error: IllegalStateException) {
    NPLogger.w("NERI-APS", "foreground service unavailable", error)
    false
} catch (error: SecurityException) {
    NPLogger.w("NERI-APS", "foreground service denied", error)
    false
}

internal class AndroidUsbExclusiveKeepAlivePort(
    private val context: Context,
    private val host: UsbExclusiveKeepAliveServiceHost,
    private val playerHost: PlaybackServicePlayerHost,
) : UsbExclusiveKeepAlivePort {
    private val anchor = BackgroundAudioAnchor("NeriUsbAudioAnchor")

    override fun appInForeground(): Boolean = playerHost.usbExclusiveAppInForeground

    override fun playbackActive(): Boolean =
        playerHost.isUsbExclusivePlaybackActiveForForegroundService()

    override fun foregroundStarted(): Boolean = host.foregroundStarted()

    override fun reassertForeground(reason: String): Boolean =
        tryForegroundPromotion { host.reassertForeground(reason) }

    // 服务已在前台时由定时心跳刷新通知，健康检查无需再刷新一次
    override fun ensureForeground(): Boolean =
        host.foregroundStarted() || tryForegroundPromotion { host.ensureForeground() }

    override fun onForegroundFailure(reason: String) = host.onForegroundFailure(reason)

    override fun startAnchor(reason: String) {
        anchor.start(context, reason) {
            val native = UsbExclusiveSessionController.state.value
            isUsbExclusiveStreamInterfaceClaimed(native.opened, native.streaming, native.transitioning)
        }
        val showFloating = shouldShowUsbExclusiveFloatingKeepAlive(
            preferenceEnabled = playerHost.usbExclusiveFloatingKeepAliveEnabled
        ) { UsbExclusiveFloatingKeepAlive.canDrawOverlays(context) }
        UsbExclusiveFloatingKeepAlive.update(context, showFloating, reason)
    }

    override fun stopAnchor(reason: String) {
        anchor.stop(reason)
        UsbExclusiveFloatingKeepAlive.hide(reason)
    }

    override fun refreshNative() = UsbExclusiveSessionController.refresh(context)

    override fun maintainWakeLock() = UsbExclusiveSessionController.maintainWakeLock(context, "service_keepalive")

    override fun updatePlaybackPresentation() = host.updatePlaybackPresentation()

    override fun nativeState(): UsbExclusiveNativeState = UsbExclusiveSessionController.state.value

    override fun pathState(): UsbExclusiveAudioPathState = UsbExclusiveAudioPathTracker.state.value

    override fun wakeLockHeld(): Boolean = UsbExclusiveWakeLock.isHeld()

    override fun anchorDiagnostic(): String =
        "${anchor.diagnosticSummary()} floating=${UsbExclusiveFloatingKeepAlive.isShowing()}"

    override fun usbPlaybackEnabled(): Boolean = playerHost.usbExclusivePlaybackEnabled

    override fun transportActive(): Boolean = playerHost.isTransportActiveWithoutInitialization()

    override fun recover(reason: String) {
        playerHost.recoverUsbExclusivePlaybackIfUnhealthy(reason = reason, forceRecovery = true)
    }

    override fun elapsedRealtime(): Long = SystemClock.elapsedRealtime()
}
