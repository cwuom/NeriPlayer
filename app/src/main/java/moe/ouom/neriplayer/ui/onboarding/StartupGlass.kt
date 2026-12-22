package moe.ouom.neriplayer.ui.onboarding

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.appearance.DEFAULT_ENHANCED_ADVANCED_BLUR_RADIUS_DP
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassController
import moe.ouom.neriplayer.ui.effect.glass.isAdvancedGlassBackendSupported
import moe.ouom.neriplayer.ui.effect.glass.rememberAdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.effect.glass.rememberVisualEffectsDeviceProfile

/** 引导页自己的玻璃效果；按已经写入的设置来，和进入应用以后看到的一致 */
@Stable
internal class StartupGlass(
    val controller: AdvancedGlassController,
    val background: AdvancedGlassBackdrop,
    val content: AdvancedGlassBackdrop,
    val enhancedEffects: Boolean
)

@Composable
internal fun rememberStartupGlass(repo: SettingsRepository, motion: StartupMotionConfig, uiStyle: UiStyle): StartupGlass {
    val profile = rememberVisualEffectsDeviceProfile()
    val radius by repo.enhancedAdvancedBlurRadiusDpFlow.collectAsStateWithLifecycle(DEFAULT_ENHANCED_ADVANCED_BLUR_RADIUS_DP)
    val clean = uiStyle == UiStyle.Clean
    val liquidGlass = clean && motion.liquidGlass && profile.liquidGlassAllowed(motion.advancedBlurQuality)
    val enhancedEffects = clean && motion.enhancedVisualEffects && profile.enhancedVisualEffectsAllowed
    val controller = remember(
        motion.advancedBlur, motion.enhancedAdvancedBlur, motion.advancedBlurQuality, radius, liquidGlass
    ) {
        AdvancedGlassController(
            sdkInt = Build.VERSION.SDK_INT,
            advancedBlurEnabled = motion.advancedBlur,
            enhancedAdvancedBlurEnabled = motion.enhancedAdvancedBlur,
            backendReady = isAdvancedGlassBackendSupported(Build.VERSION.SDK_INT),
            enhancedAdvancedBlurRadiusDp = radius,
            advancedBlurQuality = motion.advancedBlurQuality,
            liquidGlassRequested = liquidGlass
        )
    }
    val background = rememberAdvancedGlassBackdrop()
    val content = rememberAdvancedGlassBackdrop()
    return remember(controller, background, content, enhancedEffects) {
        StartupGlass(controller, background, content, enhancedEffects)
    }
}
