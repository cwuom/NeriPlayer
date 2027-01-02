package moe.ouom.neriplayer.ui.component.song

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.playlist.favorites.NeteaseFavoriteSync
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModBadge
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartColors
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartSource
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ui.component.settings.ThemeColorPickerColor

// 一列歌名旁会有很多颗红心，播放页那种亮橘红放在这里太抢眼，默认用压低了饱和度的红
private val SoftRedOnDark = Color(0xFFD9797B)
private val SoftRedOnLight = Color(0xFFC75A5E)

/** 红心的样子，和网易云账号 [neteaseAccount] 里收藏了哪些歌。[neteaseIds] 为 null 表示没登录或者还没读到 */
@Immutable
internal data class FavoriteHeartLook(
    val enabled: Boolean = true,
    val filled: Boolean = true,
    val color: String = FavoriteHeartColors.DEFAULT,
    val source: FavoriteHeartSource = FavoriteHeartSource.BOTH,
    val neteaseIds: Set<Long>? = null,
    val neteaseAccount: Long? = null
) {
    /** [localLiked] 是这首歌在不在本机的收藏里 */
    fun marks(song: SongItem, localLiked: Boolean): Boolean = enabled && when (source) {
        FavoriteHeartSource.LOCAL -> localLiked
        FavoriteHeartSource.NETEASE -> likedOnNetease(song)
        FavoriteHeartSource.BOTH -> localLiked || likedOnNetease(song)
    }

    private fun likedOnNetease(song: SongItem): Boolean =
        neteaseIds != null && FavoritesPlaylist.originalNeteaseSongId(song) in neteaseIds
}

/** 由主界面统一订阅一次，歌曲行只取用，不用每一行各读一遍设置 */
internal val LocalFavoriteHeartLook = compositionLocalOf { FavoriteHeartLook() }

/** [allLiked] 表示这一页列的就是收藏，每行都有红心等于没标，所以不标 */
@Composable
internal fun FavoriteHeartScope(allLiked: Boolean, content: @Composable () -> Unit) {
    val look = LocalFavoriteHeartLook.current
    CompositionLocalProvider(LocalFavoriteHeartLook provides look.copy(enabled = look.enabled && !allLiked), content)
}

@Composable
internal fun rememberFavoriteHeartLook(
    settings: SettingsRepository,
    neteaseFavorites: Flow<NeteaseFavoriteSync.FavoriteState?>
): FavoriteHeartLook {
    val enabled by settings.favoriteHeartEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val filled by settings.favoriteHeartFilledFlow.collectAsStateWithLifecycle(initialValue = true)
    val color by settings.favoriteHeartColorFlow.collectAsStateWithLifecycle(initialValue = FavoriteHeartColors.DEFAULT)
    val source by settings.favoriteHeartSourceFlow.collectAsStateWithLifecycle(initialValue = FavoriteHeartSource.BOTH)
    val favorites by neteaseFavorites.collectAsStateWithLifecycle(initialValue = null)
    return remember(enabled, filled, color, source, favorites) {
        FavoriteHeartLook(enabled, filled, color, source, favorites?.ids, favorites?.account)
    }
}

@Composable
internal fun favoriteHeartColor(value: String): Color =
    if (value == FavoriteHeartColors.THEME) MaterialTheme.colorScheme.primary
    else favoriteHeartColor(value, darkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f)

/** 自己选过的颜色原样使用，默认的红按底色深浅各配一个 */
internal fun favoriteHeartColor(hex: String, darkSurface: Boolean): Color =
    ThemeColorPickerColor.hexToRgb(hex)?.let { (red, green, blue) -> Color(red, green, blue) }
        ?: if (darkSurface) SoftRedOnDark else SoftRedOnLight

@Composable
internal fun FavoriteHeart(look: FavoriteHeartLook, modifier: Modifier = Modifier) {
    Icon(
        imageVector = if (look.filled) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
        contentDescription = stringResource(CoreCommonR.string.favorite_added),
        tint = favoriteHeartColor(look.color),
        modifier = modifier.size(14.dp)
    )
}

/** 歌名，收藏过的后面跟一颗红心。[liked] 是这首歌在不在本机的收藏里，网易云的收藏在这里一起看 */
@Composable
internal fun SongTitleWithFavoriteHeart(
    song: SongItem,
    liked: Boolean,
    style: TextStyle,
    color: Color = Color.Unspecified,
    badges: List<ModBadge>? = null
) {
    val look = LocalFavoriteHeartLook.current
    val marked = remember(song, liked, look) { look.marks(song, liked) }
    if (!marked) return SongTitle(song, style, color, badges = badges)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        // 歌名太长时先缩歌名，红心始终看得见
        SongTitle(song.displayName(), badges, style, Modifier.weight(1f, fill = false), color, song.subtitle)
        FavoriteHeart(look)
    }
}
