package moe.ouom.neriplayer.ui.screen.playlist.detail

import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.lerp
import moe.ouom.neriplayer.ui.component.song.playingRowAccentColor
import moe.ouom.neriplayer.ui.screen.playlist.LocalPlaylistHeroVisualColors
import moe.ouom.neriplayer.ui.screen.playlist.playlistModernUsesDarkSurface
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistHeroVisualColors
import moe.ouom.neriplayer.ui.theme.LocalNeriTargetColorScheme

/** 托盘位于歌单列表外层，要在两者共同的上层决定这页的强调色 */
@Composable
internal fun PlaylistDetailPalette(
    coverUrl: String?,
    offlineMode: Boolean,
    selecting: Boolean,
    content: @Composable () -> Unit
) {
    val hero = rememberPlaylistHeroVisualColors(coverUrl, offlineMode)
    val base = MaterialTheme.colorScheme
    val dark = playlistModernUsesDarkSurface()
    // 加载中或没有封面时，头部的蓝灰色占位背景不能拿来当封面取色
    val accent = if (selecting && hero.hasCoverColor) playingRowAccentColor(hero.readableAccentTarget) else base.primary
    val visuals = when {
        !hero.hasCoverColor -> hero.copy(
            accent = accent,
            readableAccent = accent,
            // 按钮跟随主题渐变，播放行自己做过渡，只需要终点色
            readableAccentTarget = LocalNeriTargetColorScheme.current.primary
        )
        selecting -> hero.copy(accent = accent, readableAccent = accent)
        else -> hero
    }
    val scheme = remember(base, accent, dark) {
        // 歌名强调色已经按页面底色校正过对比度，反过来也可以把底色用作按钮文字
        if (accent == base.primary) base else base.copy(
            primary = accent,
            onPrimary = base.background,
            secondaryContainer = lerp(base.surfaceContainerLow, accent, if (dark) 0.20f else 0.12f),
            onSecondaryContainer = base.onSurface
        )
    }
    // 切换多选时保留列表和搜索框的组合位置，也保留简洁风格的按压反馈
    val indication = LocalIndication.current
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalPlaylistHeroVisualColors provides visuals,
            LocalIndication provides indication,
            content = content
        )
    }
}
