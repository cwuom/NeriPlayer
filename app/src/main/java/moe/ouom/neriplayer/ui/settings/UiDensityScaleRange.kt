package moe.ouom.neriplayer.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import moe.ouom.neriplayer.common.device.isLandscapeDevice
import moe.ouom.neriplayer.data.settings.appearance.UiDensityScalePreference
import moe.ouom.neriplayer.data.settings.appearance.UiDensityScaleRange

/** 这块屏幕允许的界面缩放范围，设置、欢迎页和实际绘制要用同一份 */
@Composable
internal fun rememberUiDensityScaleRange(): UiDensityScaleRange {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) {
        UiDensityScalePreference.forDevice(
            configuration.smallestScreenWidthDp, configuration.uiMode, context.isLandscapeDevice()
        )
    }
}
