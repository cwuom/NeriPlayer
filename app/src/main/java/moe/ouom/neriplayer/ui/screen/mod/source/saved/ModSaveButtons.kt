package moe.ouom.neriplayer.ui.screen.mod.source.saved

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.mod.source.toFavorite
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.screen.artist.CreatorFollowButton
import moe.ouom.neriplayer.ui.screen.artist.containsCreator

/** 详情页顶栏上的爱心，和内置平台的歌单一样收进应用的收藏。[tellPlatform] 为 false 时不告诉平台，用在用户自己的歌单上 */
@Composable
internal fun ModSaveButton(
    target: ModTarget, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current, tellPlatform: Boolean = true,
    onSave: (ModTarget, Boolean) -> Unit = { item, saved -> AppContainer.mods.sources.save(item, saved, tellPlatform) }
) {
    val saved = rememberModSaved(target)
    HapticIconButton(onClick = { onSave(target, !saved) }, modifier = modifier) {
        Icon(
            if (saved) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            stringResource(if (saved) CoreCommonR.string.action_unfavorite else saveLabel(target.kind)), tint = tint
        )
    }
}

private fun saveLabel(kind: ModTargetKind): Int =
    if (kind == ModTargetKind.Playlist) CoreCommonR.string.action_favorite_playlist else CoreCommonR.string.favorite_add

/** 歌手页的关注按钮，和内置平台的是同一个 */
@Composable
internal fun ModFollowButton(target: ModTarget, modifier: Modifier = Modifier) =
    CreatorFollowButton(remember(target) { target.toFavorite() }, modifier) { followed -> AppContainer.mods.sources.tellSaved(target, followed) }

@Composable
internal fun rememberModSaved(target: ModTarget): Boolean {
    val context = LocalContext.current
    val favorites by remember(context) { FavoritePlaylistRepository.getInstance(context) }.favorites.collectAsStateWithLifecycle()
    return remember(favorites, target) { favorites.containsCreator(target.toFavorite()) }
}
