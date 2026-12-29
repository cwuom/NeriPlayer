package moe.ouom.neriplayer.ui.effect.glass

import moe.ouom.neriplayer.data.settings.appearance.EnhancedAdvancedBlurPreference

internal data class AdvancedGlassTokens(
    val blurRadiusDp: Float,
    val tintAlpha: Float,
    val edgeAlpha: Float,
    val samplesBackdrop: Boolean = true
)

internal fun advancedGlassTokens(
    role: AdvancedGlassRole,
    isDarkTheme: Boolean,
    enhancedBlurRadiusDp: Float? = null,
    liquid: Boolean = false
): AdvancedGlassTokens {
    val adjustableRadiusDp = enhancedBlurRadiusDp?.let(EnhancedAdvancedBlurPreference::normalize)
    return when (role) {
        AdvancedGlassRole.MiniPlayer -> AdvancedGlassTokens(
            blurRadiusDp = adjustableRadiusDp ?: 24f,
            tintAlpha = when {
                liquid -> if (isDarkTheme) 0.22f else 0.30f
                isDarkTheme -> 0.30f
                else -> 0.36f
            },
            edgeAlpha = if (liquid) 0.06f else 0.10f
        )
        AdvancedGlassRole.BottomNavigation -> AdvancedGlassTokens(
            blurRadiusDp = adjustableRadiusDp ?: 28f,
            tintAlpha = if (liquid) {
                if (isDarkTheme) 0.48f else 0.56f
            } else {
                0.75f
            },
            edgeAlpha = if (liquid) 0.07f else 0.12f
        )
        AdvancedGlassRole.SelectionTray -> AdvancedGlassTokens(
            blurRadiusDp = adjustableRadiusDp ?: 24f,
            // 图标直接画在玻璃上，后面又常有深色封面，要比迷你播放器厚一些才看得清
            tintAlpha = when {
                liquid -> if (isDarkTheme) 0.42f else 0.48f
                isDarkTheme -> 0.50f
                else -> 0.56f
            },
            edgeAlpha = if (liquid) 0.06f else 0.10f
        )
        AdvancedGlassRole.NavigationRail,
        AdvancedGlassRole.ScreenTopTab -> AdvancedGlassTokens(
            blurRadiusDp = adjustableRadiusDp ?: 22f,
            tintAlpha = if (isDarkTheme) 0.16f else 0.18f,
            edgeAlpha = 0.10f
        )
        AdvancedGlassRole.SettingsGroup -> AdvancedGlassTokens(
            blurRadiusDp = adjustableRadiusDp ?: 26f,
            tintAlpha = if (isDarkTheme) 0.30f else 0.34f,
            edgeAlpha = 0.12f
        )
        AdvancedGlassRole.SettingsHeader -> AdvancedGlassTokens(
            blurRadiusDp = adjustableRadiusDp ?: 24f,
            tintAlpha = if (isDarkTheme) 0.28f else 0.32f,
            edgeAlpha = 0.12f
        )
        AdvancedGlassRole.SettingsSection -> AdvancedGlassTokens(
            blurRadiusDp = adjustableRadiusDp ?: 24f,
            tintAlpha = if (isDarkTheme) 0.28f else 0.32f,
            edgeAlpha = 0.10f
        )
        AdvancedGlassRole.PlaylistSheet -> AdvancedGlassTokens(
            blurRadiusDp = adjustableRadiusDp ?: 24f,
            tintAlpha = if (isDarkTheme) 0.24f else 0.18f,
            edgeAlpha = 0.08f
        )
        AdvancedGlassRole.SemanticCard -> AdvancedGlassTokens(
            blurRadiusDp = adjustableRadiusDp ?: 22f,
            tintAlpha = if (isDarkTheme) 0.42f else 0.46f,
            edgeAlpha = 0.10f
        )
        AdvancedGlassRole.ExploreTag -> AdvancedGlassTokens(
            blurRadiusDp = adjustableRadiusDp ?: 18f,
            tintAlpha = if (isDarkTheme) 0.34f else 0.38f,
            edgeAlpha = 0.08f
        )
        AdvancedGlassRole.ThemeModeToggle -> AdvancedGlassTokens(
            blurRadiusDp = adjustableRadiusDp ?: 18f,
            tintAlpha = if (isDarkTheme) 0.36f else 0.40f,
            edgeAlpha = 0.08f
        )
        AdvancedGlassRole.InlineControl -> AdvancedGlassTokens(
            blurRadiusDp = 0f,
            tintAlpha = 1f,
            edgeAlpha = 0f,
            samplesBackdrop = false
        )
    }
}
