package moe.ouom.neriplayer.ui.screen.playlist

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import android.content.Context
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.ui.component.song.playingRowAccentColor
import moe.ouom.neriplayer.ui.component.song.playingRowTitleColor
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassOverscrollBackdrop
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassOverscrollBackdrop
import moe.ouom.neriplayer.ui.effect.glass.drawAdvancedGlassOverscrollBackdrop
import moe.ouom.neriplayer.data.model.artwork.CoverArtColorSample
import moe.ouom.neriplayer.ui.theme.LocalNeriTargetColorScheme
import moe.ouom.neriplayer.util.media.CoverArtColorCache
import moe.ouom.neriplayer.util.media.normalizeCoverArtColorCacheKey

private const val PlaylistHeroLightFallbackSeedArgb = 0xFF5F6875.toInt()
private const val PlaylistHeroDarkFallbackSeedArgb = 0xFF303846.toInt()

internal fun resolvePlaylistHeroFallbackSeedArgb(isDarkTheme: Boolean): Int {
    return if (isDarkTheme) {
        PlaylistHeroDarkFallbackSeedArgb
    } else {
        PlaylistHeroLightFallbackSeedArgb
    }
}

private const val PlaylistSheetLightAlpha = 0.18f
private const val PlaylistSheetDarkAlpha = 0.24f

internal fun resolvePlaylistHeroBackgroundArgb(
    coverColorArgb: Int?,
    fallbackArgb: Int,
    isDarkTheme: Boolean
): Int {
    val source = coverColorArgb ?: fallbackArgb
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(source, hsl)
    val targetSaturation = (hsl[1] * 0.52f).coerceIn(0.12f, 0.42f)
    val targetLightness = if (isDarkTheme) 0.20f else 0.36f
    val tonal = ColorUtils.HSLToColor(floatArrayOf(hsl[0], targetSaturation, targetLightness))
    return ColorUtils.blendARGB(
        tonal,
        0xFF000000.toInt(),
        if (isDarkTheme) 0.18f else 0.08f
    )
}

internal fun resolvePlaylistHeroAccentArgb(
    coverColorArgb: Int?,
    fallbackArgb: Int,
    isDarkTheme: Boolean
): Int {
    val source = coverColorArgb ?: fallbackArgb
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(source, hsl)
    val targetSaturation = hsl[1].coerceIn(0.34f, 0.78f)
    val targetLightness = if (isDarkTheme) 0.62f else 0.48f
    return ColorUtils.HSLToColor(floatArrayOf(hsl[0], targetSaturation, targetLightness))
}

internal fun resolvePlaylistDetailCoverUrl(
    headerCoverUrl: String?,
    fallbackCoverUrl: String?
): String? {
    return normalizePlaylistDetailCoverUrl(headerCoverUrl)
        ?: normalizePlaylistDetailCoverUrl(fallbackCoverUrl)
}

private fun normalizePlaylistDetailCoverUrl(coverUrl: String?): String? {
    return coverUrl?.trim()?.takeIf { it.isNotEmpty() }
        ?.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
}

internal fun interpolatePlaylistColor(
    start: Color,
    end: Color,
    fraction: Float
): Color {
    return Color(
        ColorUtils.blendARGB(
            start.toArgb(),
            end.toArgb(),
            fraction.coerceIn(0f, 1f)
        )
    )
}

internal data class PlaylistHeroVisualColors(
    val background: Color,
    val accent: Color,
    val readableAccent: Color,
    val controlContent: Color,
    /** [readableAccent] 渐变的终点 */
    val readableAccentTarget: Color = readableAccent,
    val hasCoverColor: Boolean = false
)

internal fun PlaylistHeroVisualColors?.accentOr(fallback: Color): Color = this?.accent ?: fallback

internal fun PlaylistHeroVisualColors?.readableAccentOr(fallback: Color): Color =
    this?.readableAccent ?: fallback

internal fun PlaylistHeroVisualColors?.backgroundOr(fallback: Color): Color = this?.background ?: fallback

/** 列表行和操作区里的强调色, 侧栏头部上改用白色保证对比度 */
@Composable
internal fun playlistReadableAccentColor(): Color =
    if (LocalPlaylistHeroInPane.current) Color.White
    else LocalPlaylistHeroVisualColors.current.readableAccentOr(MaterialTheme.colorScheme.primary)

/** 侧栏卡片里叠在头部色上的白底控件, 用头部色做选中文字 */
@Composable
internal fun playlistHeroBackgroundColor(): Color =
    LocalPlaylistHeroVisualColors.current.backgroundOr(MaterialTheme.colorScheme.inverseSurface)

internal val LocalPlaylistHeroVisualColors = compositionLocalOf<PlaylistHeroVisualColors?> {
    null
}

@Composable
private fun rememberResolvedPlaylistHeroVisualColors(
    coverUrl: String?,
    offlineMode: Boolean
): PlaylistHeroVisualColors {
    val context = LocalContext.current
    val isDarkTheme = playlistModernUsesDarkSurface()
    val normalizedCoverModel = normalizeLocalPlaylistHeaderCoverModel(coverUrl)
    val colorCacheKey = remember(normalizedCoverModel) {
        normalizeCoverArtColorCacheKey(normalizedCoverModel) ?: normalizedCoverModel
    }
    val fallbackArgb = resolvePlaylistHeroFallbackSeedArgb(isDarkTheme)
    val cachedColorSample = remember(colorCacheKey) {
        CoverArtColorCache.peek(normalizedCoverModel)
    }
    val colorSampleState = remember(colorCacheKey) {
        mutableStateOf(cachedColorSample)
    }
    val hasCoverModel = !coverUrl.isNullOrBlank()
    LaunchedEffect(
        context,
        colorCacheKey,
        offlineMode,
        block = loadPlaylistHeroColorSample(
            context = context,
            coverModel = normalizedCoverModel,
            hasCoverModel = hasCoverModel,
            offlineMode = offlineMode,
            colorSampleState = colorSampleState
        )
    )
    val coverColorArgb = resolvePlaylistHeroCoverColorArgb(
        hasCoverModel = hasCoverModel,
        cachedSample = cachedColorSample,
        loadedSample = colorSampleState
    )
    val backgroundTarget = remember(coverColorArgb, fallbackArgb, isDarkTheme) {
        Color(resolvePlaylistHeroBackgroundArgb(coverColorArgb, fallbackArgb, isDarkTheme))
    }
    val accentTarget = remember(coverColorArgb, fallbackArgb, isDarkTheme) {
        Color(resolvePlaylistHeroAccentArgb(coverColorArgb, fallbackArgb, isDarkTheme))
    }
    val backgroundColor by animateColorAsState(
        targetValue = backgroundTarget,
        animationSpec = tween(360, easing = FastOutSlowInEasing),
        label = "playlist-hero-background"
    )
    val accentColor by animateColorAsState(
        targetValue = accentTarget,
        animationSpec = tween(360, easing = FastOutSlowInEasing),
        label = "playlist-hero-accent"
    )
    val readableAccentTarget = remember(accentTarget, isDarkTheme) {
        resolveReadablePlaylistAccentColor(accentTarget, isDarkTheme)
    }
    val readableAccentColor by animateColorAsState(
        targetValue = readableAccentTarget,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "playlist-readable-accent"
    )
    return PlaylistHeroVisualColors(
        background = backgroundColor,
        accent = accentColor,
        readableAccent = readableAccentColor,
        controlContent = playlistHeroControlContentColor(isDarkTheme),
        readableAccentTarget = readableAccentTarget,
        hasCoverColor = coverColorArgb != null
    )
}

private fun loadPlaylistHeroColorSample(
    context: Context,
    coverModel: String,
    hasCoverModel: Boolean,
    offlineMode: Boolean,
    colorSampleState: MutableState<CoverArtColorSample?>
): suspend CoroutineScope.() -> Unit = {
    colorSampleState.value = if (hasCoverModel) {
        CoverArtColorCache.getOrLoad(
            context = context,
            coverUrl = coverModel,
            offlineMode = offlineMode
        )
    } else {
        null
    }
}

internal fun resolvePlaylistHeroCoverColorArgb(
    hasCoverModel: Boolean,
    cachedSample: CoverArtColorSample?,
    loadedSample: State<CoverArtColorSample?>
): Int? = if (hasCoverModel) (cachedSample ?: loadedSample.value)?.baseColorArgb else null

internal fun playlistHeroControlContentColor(isDarkTheme: Boolean): Color = if (isDarkTheme) {
    Color.White.copy(alpha = 0.94f)
} else {
    Color(0xFF191712)
}

@Composable
internal fun rememberPlaylistHeroVisualColors(
    coverUrl: String?,
    offlineMode: Boolean
): PlaylistHeroVisualColors {
    return LocalPlaylistHeroVisualColors.current
        ?: rememberResolvedPlaylistHeroVisualColors(
            coverUrl = coverUrl,
            offlineMode = offlineMode
        )
}

@Composable
internal fun PlaylistModernVisualColorsProvider(
    coverUrl: String?,
    offlineMode: Boolean,
    content: @Composable () -> Unit
) {
    val visualColors = LocalPlaylistHeroVisualColors.current
        ?: rememberResolvedPlaylistHeroVisualColors(
            coverUrl = coverUrl,
            offlineMode = offlineMode
        )
    val overscrollOffset = remember { mutableFloatStateOf(0f) }
    val overscrollBackdrop = remember(overscrollOffset, visualColors.background) {
        AdvancedGlassOverscrollBackdrop(
            color = visualColors.background,
            offsetY = overscrollOffset
        )
    }
    Box(
        modifier = Modifier
            .drawAdvancedGlassOverscrollBackdrop(overscrollBackdrop)
    ) {
        CompositionLocalProvider(
            LocalPlaylistHeroVisualColors provides visualColors,
            LocalAdvancedGlassOverscrollBackdrop provides overscrollBackdrop
        ) {
            content()
        }
    }
}

@Composable
internal fun rememberPlaylistModernHeroBackgroundColor(
    coverUrl: String?,
    offlineMode: Boolean
): Color {
    return rememberPlaylistHeroVisualColors(
        coverUrl = coverUrl,
        offlineMode = offlineMode
    ).background
}

private fun resolveReadablePlaylistAccentColor(
    accentColor: Color,
    isDarkTheme: Boolean
): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(accentColor.toArgb(), hsl)
    hsl[1] = hsl[1].coerceIn(0.36f, 0.82f)
    hsl[2] = if (isDarkTheme) {
        hsl[2].coerceAtLeast(0.66f)
    } else {
        hsl[2].coerceAtMost(0.38f)
    }
    return Color(ColorUtils.HSLToColor(hsl))
}

@Composable
internal fun playlistModernSheetFallbackColor(hasCustomBackground: Boolean): Color {
    return if (playlistModernUsesDarkSurface()) {
        if (hasCustomBackground) {
            Color.Black.copy(alpha = PlaylistSheetDarkAlpha)
        } else {
            playlistModernListContainerColor()
        }
    } else {
        Color.White.copy(alpha = PlaylistSheetLightAlpha)
    }
}

@Composable
internal fun playlistModernSheetTintColor(hasCustomBackground: Boolean): Color {
    return if (playlistModernUsesDarkSurface()) {
        if (hasCustomBackground) {
            Color.Black
        } else {
            playlistModernListContainerColor()
        }
    } else {
        Color.White
    }
}

@Composable
internal fun playlistModernSheetContentColor(): Color {
    return if (playlistModernUsesDarkSurface()) {
        Color.White.copy(alpha = 0.92f)
    } else {
        Color(0xFF191712)
    }
}

@Composable
internal fun playlistModernExpandedTopBarColor(
    playlistColor: Color
): Color {
    return resolvePlaylistTranslucentTopBarColor(
        playlistColor = playlistColor,
        collapseProgress = 0f
    )
}

@Composable
internal fun playlistModernCollapsedTopBarColor(
    playlistColor: Color? = null
): Color {
    return playlistColor?.let {
        resolvePlaylistTranslucentTopBarColor(
            playlistColor = it,
            collapseProgress = 1f
        )
    } ?: Color.Transparent
}

@Composable
internal fun playlistModernCollapsedTopBarContentColor(
    playlistColor: Color? = null
): Color {
    if (playlistColor == null) return playlistModernListPrimaryContentColor()
    return resolvePlaylistSolidTopBarContentColor(playlistColor)
}

internal fun resolvePlaylistSolidTopBarContentColor(
    playlistColor: Color
): Color {
    return if (playlistColor.luminance() > 0.48f) {
        Color(0xFF17191F)
    } else {
        Color.White.copy(alpha = 0.95f)
    }
}

internal fun resolvePlaylistTranslucentTopBarColor(
    playlistColor: Color,
    collapseProgress: Float
): Color {
    val progress = collapseProgress.coerceIn(0f, 1f)
    val alpha = 1f - progress
    return playlistColor.copy(alpha = alpha)
}

internal fun resolvePlaylistSelectionTopBarColor(
    playlistColor: Color,
    collapseProgress: Float
): Color {
    val progress = collapseProgress.coerceIn(0f, 1f)
    return if (progress < 1f) playlistColor else Color.Transparent
}

internal fun resolvePlaylistSelectionTopBarContentColor(
    playlistColor: Color,
    collapsedContentColor: Color,
    collapseProgress: Float
): Color {
    val progress = collapseProgress.coerceIn(0f, 1f)
    return if (progress < 1f) {
        resolvePlaylistSolidTopBarContentColor(playlistColor)
    } else {
        collapsedContentColor
    }
}

@Composable
internal fun playlistModernListPrimaryContentColor(): Color {
    return if (playlistModernUsesDarkSurface()) {
        Color.White.copy(alpha = 0.95f)
    } else {
        Color(0xFF17191F)
    }
}

/** 正在播放那一行的配色来源，没有封面取色的页面用主题色 */
@Composable
internal fun playlistPlayingRowAccent(): Color =
    LocalPlaylistHeroVisualColors.current?.readableAccentTarget ?: LocalNeriTargetColorScheme.current.primary

/** 列表里的歌名，正在播放的那首用强调色 */
@Composable
internal fun playlistSongTitleColor(current: Boolean): Color {
    val content = playlistModernListPrimaryContentColor()
    return if (current) playingRowTitleColor(playlistPlayingRowAccent(), content) else content
}

/** 正在播放那一行的跳动条 */
@Composable
internal fun playlistPlayingAccentColor(): Color = playingRowAccentColor(playlistPlayingRowAccent())

@Composable
internal fun playlistModernListSecondaryContentColor(): Color {
    return if (playlistModernUsesDarkSurface()) {
        Color.White.copy(alpha = 0.72f)
    } else {
        Color(0xFF4C505B)
    }
}

@Composable
internal fun playlistModernListTertiaryContentColor(): Color {
    return if (playlistModernUsesDarkSurface()) {
        Color.White.copy(alpha = 0.62f)
    } else {
        Color(0xFF5E6270)
    }
}

@Composable
private fun playlistModernListContainerColor(): Color {
    return MaterialTheme.colorScheme.background
}

@Composable
internal fun playlistModernUsesDarkSurface(): Boolean {
    return ColorUtils.calculateLuminance(
        playlistModernListContainerColor().toArgb()
    ) < 0.5
}
