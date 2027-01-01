package moe.ouom.neriplayer.ui.component.song

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModBadge
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartSource
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartStyleDefaults

/** 红心标记的默认颜色，和网易云官方一致 */
private val DefaultFavoriteHeartColor = Color(0xFFFF3B00)

/** 6 位大写 HEX（可带 #）转 Compose 颜色；非法值回退默认红 */
private fun hexColor(hex: String): Color = try {
    Color(("FF" + hex.removePrefix("#")).toLong(16))
} catch (error: NumberFormatException) {
    DefaultFavoriteHeartColor
}

/** 歌曲是否在官方网易云红心列表里；[neteaseIds] 为 null（未登录/未同步）时为否 */
internal fun isNeteaseLiked(song: SongItem, neteaseIds: Set<Long>?): Boolean =
    neteaseIds != null && FavoritesPlaylist.originalNeteaseSongId(song)?.let { it in neteaseIds } == true

/** 按口径合并本地收藏与网易云红心，得到最终是否亮起红心 */
internal fun resolveFavoriteHeartLiked(
    localLiked: Boolean,
    neteaseLiked: Boolean,
    source: FavoriteHeartSource
): Boolean = when (source) {
    FavoriteHeartSource.LOCAL -> localLiked
    FavoriteHeartSource.NETEASE -> neteaseLiked
    FavoriteHeartSource.BOTH -> localLiked || neteaseLiked
}

/** 歌曲旁的红心。已经收藏才显示，没收藏的不占位置 */
@Composable
internal fun FavoriteHeart(
    liked: Boolean,
    filled: Boolean = true,
    tint: Color = DefaultFavoriteHeartColor,
    modifier: Modifier = Modifier
) {
    if (!liked) return
    Icon(
        imageVector = if (filled) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
        contentDescription = stringResource(CoreCommonR.string.favorite_added),
        tint = tint,
        modifier = modifier.size(15.dp)
    )
}

/**
 * 歌名 + 收藏红心，用在歌曲列表的行里。没收藏时和原来的 [SongTitle] 一样只有一行字。
 *
 * [liked] 是调用方按「本地收藏」算好的结果；这里再按设置的口径叠加官方网易云红心，
 * 并应用用户选的红心样式（实心/空心 + 颜色）。
 */
@Composable
internal fun SongTitleWithFavoriteHeart(
    song: SongItem,
    liked: Boolean,
    style: TextStyle,
    color: Color = Color.Unspecified,
    badges: List<ModBadge>? = null,
    modifier: Modifier = Modifier
) {
    val settings = AppContainer.settingsRepo
    val filled by settings.favoriteHeartFilledFlow.collectAsState(initial = true)
    val colorHex by settings.favoriteHeartColorFlow.collectAsState(initial = FavoriteHeartStyleDefaults.DEFAULT_COLOR_HEX)
    val source by settings.favoriteHeartSourceFlow.collectAsState(initial = FavoriteHeartSource.BOTH)
    val neteaseFavorites by AppContainer.neteaseFavoriteSync.favorites.collectAsState(initial = null)

    val neteaseLiked = remember(song, neteaseFavorites) { isNeteaseLiked(song, neteaseFavorites?.ids) }
    val effectiveLiked = resolveFavoriteHeartLiked(liked, neteaseLiked, source)
    val heartColor = remember(colorHex) { hexColor(colorHex) }

    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        SongTitle(
            title = song.displayName(),
            badges = badges,
            style = style,
            modifier = Modifier.weight(1f, fill = false),
            color = color,
            subtitle = song.subtitle
        )
        FavoriteHeart(effectiveLiked, filled = filled, tint = heartColor)
    }
}
