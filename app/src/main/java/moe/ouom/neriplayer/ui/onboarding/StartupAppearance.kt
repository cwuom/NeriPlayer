package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.appearance.ThemeDefaults

private val RevealDarkCover = Color(0xFF121212)

private class StartupStoredTheme(
    val style: State<UiStyle>,
    val followSystemDark: State<Boolean>,
    val forceDark: State<Boolean>,
    val dynamicColor: State<Boolean>,
    val seedColor: State<String>,
    val paletteStyle: State<String>,
    val colorSpec: State<String>
)

/**
 * 界面风格和深浅色
 *
 * 引导页本身用真实主题渲染：选择先记成待写入的值立刻生效，设置写进去后再换成存下来的值
 */
@Stable
internal class StartupAppearance private constructor(
    private val repo: SettingsRepository,
    private val reveal: StartupRevealController,
    private val stored: StartupStoredTheme,
    private val systemDark: State<Boolean>
) {
    private var pendingStyle by mutableStateOf<UiStyle?>(null)
    private var pendingFollowSystemDark by mutableStateOf<Boolean?>(null)
    private var pendingForceDark by mutableStateOf<Boolean?>(null)

    val uiStyle: UiStyle get() = pendingStyle ?: stored.style.value

    val isDark: Boolean by derivedStateOf {
        resolveStartupOnboardingThemeMode(
            storedFollowSystemDark = stored.followSystemDark.value,
            storedForceDark = stored.forceDark.value,
            pendingFollowSystemDark = pendingFollowSystemDark,
            pendingForceDark = pendingForceDark
        ).resolveUseDark(systemDark.value)
    }

    val inputs: StartupThemeInputs by derivedStateOf {
        StartupThemeInputs(
            isDark = isDark,
            dynamicColor = stored.dynamicColor.value,
            seedColorHex = stored.seedColor.value,
            paletteStyle = PaletteStyle.valueOf(ThemeDefaults.normalizePaletteStyle(stored.paletteStyle.value)),
            colorSpec = ColorSpec.SpecVersion.valueOf(ThemeDefaults.normalizeColorSpec(stored.colorSpec.value))
        )
    }

    fun requestStyle(style: UiStyle, origin: Offset, startRadius: Float) {
        if (style == uiStyle) return
        val previous = stored.style.value
        reveal.request(
            origin = origin,
            startRadius = startRadius,
            coverColor = coverColor(),
            beforeApply = { pendingStyle = style },
            apply = { repo.setUiStyle(style) },
            onFailure = { pendingStyle = previous }
        )
    }

    fun requestThemeToggle(origin: Offset, startRadius: Float) {
        val nextDark = !isDark
        reveal.request(
            origin = origin,
            startRadius = startRadius,
            coverColor = coverColor(),
            beforeApply = {
                pendingFollowSystemDark = false
                pendingForceDark = nextDark
            },
            apply = { repo.setThemeMode(followSystemDark = false, forceDark = nextDark) },
            onFailure = {
                pendingFollowSystemDark = null
                pendingForceDark = null
            }
        )
    }

    private fun coverColor(): Color = if (isDark) RevealDarkCover else Color.White

    private fun dropWrittenChoices() {
        if (pendingStyle == stored.style.value) pendingStyle = null
        if (pendingFollowSystemDark == stored.followSystemDark.value) pendingFollowSystemDark = null
        if (pendingForceDark == stored.forceDark.value) pendingForceDark = null
    }

    companion object {
        @Composable
        fun remember(initialUiStyle: UiStyle, reveal: StartupRevealController): StartupAppearance {
            val repo = AppContainer.settingsRepo
            val stored = StartupStoredTheme(
                style = repo.uiStyleFlow.collectAsStateWithLifecycle(initialValue = initialUiStyle),
                followSystemDark = repo.followSystemDarkFlow.collectAsStateWithLifecycle(initialValue = true),
                forceDark = repo.forceDarkFlow.collectAsStateWithLifecycle(initialValue = false),
                dynamicColor = repo.dynamicColorFlow.collectAsStateWithLifecycle(initialValue = true),
                seedColor = repo.themeSeedColorFlow.collectAsStateWithLifecycle(ThemeDefaults.DEFAULT_SEED_COLOR_HEX),
                paletteStyle = repo.themePaletteStyleFlow.collectAsStateWithLifecycle(ThemeDefaults.DEFAULT_PALETTE_STYLE),
                colorSpec = repo.themeColorSpecFlow.collectAsStateWithLifecycle(ThemeDefaults.DEFAULT_COLOR_SPEC)
            )
            val systemDark = rememberUpdatedState(isSystemInDarkTheme())
            val appearance = remember(repo, reveal) { StartupAppearance(repo, reveal, stored, systemDark) }
            LaunchedEffect(appearance) {
                snapshotFlow { listOf(stored.style.value, stored.followSystemDark.value, stored.forceDark.value) }
                    .collect { appearance.dropWrittenChoices() }
            }
            return appearance
        }
    }
}
