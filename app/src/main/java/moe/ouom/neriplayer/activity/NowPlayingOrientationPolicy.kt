package moe.ouom.neriplayer.activity

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import moe.ouom.neriplayer.util.platform.InterfaceChoice
import moe.ouom.neriplayer.util.platform.supportsTabletNavigationBarHiding
import moe.ouom.neriplayer.util.platform.usesPhonePortraitLock

internal data class NowPlayingOrientationState(
    val playerOpen: Boolean = false,
    val portraitRequested: Boolean = false
) {
    fun onPlayerOpenChanged(open: Boolean): NowPlayingOrientationState = copy(
        playerOpen = open,
        portraitRequested = portraitRequested && playerOpen && open
    )

    fun returnToPortrait(): NowPlayingOrientationState = copy(portraitRequested = playerOpen)

    /** 手机上选了电视界面就横过来，那套界面是按横屏画的；车机界面横竖都有，跟着手机转，不管系统锁没锁方向 */
    fun requestedOrientation(
        smallestScreenWidthDp: Int,
        uiMode: Int = Configuration.UI_MODE_TYPE_NORMAL,
        landscapeDevice: Boolean = false,
        choice: InterfaceChoice = InterfaceChoice.Auto
    ): Int = when {
        !usesPhonePortraitLock(smallestScreenWidthDp, uiMode, landscapeDevice) -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        choice == InterfaceChoice.Tv -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        choice == InterfaceChoice.Car -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        playerOpen && !portraitRequested -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }
}

/** 全屏编辑等页面临时指定屏幕方向；传 null 撤销，交回原有的方向策略 */
internal interface TemporaryOrientationHost {
    fun setTemporaryOrientation(orientation: Int?)
}

internal fun resolveActivityOrientation(policyOrientation: Int, temporaryOrientation: Int?): Int =
    temporaryOrientation ?: policyOrientation

internal fun phoneLandscapeBack(
    usesPortraitLock: Boolean,
    multiWindow: Boolean,
    returnToPortrait: () -> Unit
): (() -> Unit)? = if (usesPortraitLock && !multiWindow) returnToPortrait else null

internal fun shouldHideTabletNavigationBar(
    smallestScreenWidthDp: Int,
    isLandscape: Boolean,
    safeModeActive: Boolean,
    hideRequested: Boolean,
    uiMode: Int,
    isAutomotive: Boolean
): Boolean = hideRequested && isLandscape && !safeModeActive &&
    supportsTabletNavigationBarHiding(smallestScreenWidthDp, uiMode, isAutomotive)
