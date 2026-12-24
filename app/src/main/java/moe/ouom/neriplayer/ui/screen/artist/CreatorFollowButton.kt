package moe.ouom.neriplayer.ui.screen.artist

import moe.ouom.neriplayer.ui.component.control.neriOutlinedButtonColors
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ButtonColors
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.ui.theme.neriOutlinedButtonBorder
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.ButtonDefaults
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.ui.haptic.HapticButton
import java.io.IOException
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.i18n.asString
import moe.ouom.neriplayer.ui.i18n.failureReason
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

internal class CreatorFollowException(val unavailable: Boolean) : IOException()

internal fun creatorFollowFailureText(error: Exception): UiText = when (error) {
    is CreatorFollowException -> UiText.Resource(
        if (error.unavailable) AppR.string.media_follow_load_failed else AppR.string.media_follow_save_failed
    )
    else -> failureReason(error)
}

internal suspend fun toggleCreatorFollow(
    repository: FavoritePlaylistRepository,
    favorite: FavoritePlaylist
) {
    if (!repository.awaitInitialized()) {
        throw CreatorFollowException(unavailable = true)
    }
    val followed = repository.isFavorite(favorite.id, favorite.source)
    if (followed) {
        repository.removeFavorite(favorite.id, favorite.source)
    } else {
        repository.addFavorite(
            id = favorite.id,
            name = favorite.name,
            coverUrl = favorite.coverUrl,
            trackCount = favorite.trackCount,
            source = favorite.source,
            browseId = favorite.browseId,
            playlistId = favorite.playlistId,
            subtitle = favorite.subtitle,
            songs = favorite.songs
        )
    }
    if (!repository.awaitInitialized() ||
        repository.isFavorite(favorite.id, favorite.source) == followed
    ) {
        throw CreatorFollowException(unavailable = false)
    }
}

internal fun List<FavoritePlaylist>.containsCreator(favorite: FavoritePlaylist): Boolean =
    any { it.id == favorite.id && it.source == favorite.source }

/**
 * 关注按钮两态: 未关注时 Clean 浅灰填充 / Material 浅色填充, 关注后统一换成主题色实心且去掉描边;
 * 颜色渐变过渡, 切换时不跳
 */
@Composable
internal fun creatorFollowButtonColors(followed: Boolean): ButtonColors {
    val colors = MaterialTheme.colorScheme
    val clean = NeriDesign.isClean
    val container by animateColorAsState(
        targetValue = when {
            followed -> colors.primary
            clean -> neriOutlinedButtonColors().containerColor
            else -> colors.secondaryContainer
        },
        label = "creatorFollowContainer"
    )
    val content by animateColorAsState(
        targetValue = when {
            followed -> colors.onPrimary
            clean -> colors.onSurface
            else -> colors.onSecondaryContainer
        },
        label = "creatorFollowContent"
    )
    // 请求进行中只是暂时禁用, 保持当前配色只降一点透明度, 不闪成灰色
    return ButtonDefaults.buttonColors(
        containerColor = container,
        contentColor = content,
        disabledContainerColor = container.copy(alpha = container.alpha * 0.7f),
        disabledContentColor = content.copy(alpha = 0.7f)
    )
}

@Composable
internal fun creatorFollowButtonBorder(followed: Boolean, enabled: Boolean): BorderStroke? =
    if (NeriDesign.isClean && !followed) neriOutlinedButtonBorder(enabled) else null

@Composable
internal fun CreatorFollowButton(
    favorite: FavoritePlaylist,
    modifier: Modifier = Modifier,
    onToggled: (followed: Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val repository = remember(context) {
        FavoritePlaylistRepository.getInstance(context)
    }
    val favorites by repository.favorites.collectAsStateWithLifecycle()
    val followed = favorites.containsCreator(favorite)
    key(favorite.source, favorite.id) {
        val scope = rememberStorageSafeScope()
        var updating by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<UiText?>(null) }
        Column(modifier = modifier) {
            HapticButton(
                onClick = {
                    if (!updating) {
                        updating = true
                        error = null
                        val following = !followed
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    toggleCreatorFollow(repository, favorite)
                                }
                                onToggled(following)
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (failure: Exception) {
                                error = creatorFollowFailureText(failure)
                            } finally {
                                updating = false
                            }
                        }
                    }
                },
                enabled = !updating,
                modifier = Modifier.widthIn(min = 132.dp).heightIn(min = CreatorButtonHeight),
                shape = neriRoundedShape(CreatorButtonCorner),
                colors = creatorFollowButtonColors(followed),
                border = creatorFollowButtonBorder(followed, enabled = !updating),
                contentPadding = CreatorButtonPadding
            ) {
                if (updating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = LocalContentColor.current,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = if (followed) {
                            Icons.Outlined.Favorite
                        } else {
                            Icons.Outlined.FavoriteBorder
                        },
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        if (followed) CoreCommonR.string.artist_followed else CoreCommonR.string.artist_follow
                    ),
                    maxLines = 1
                )
            }
            error?.let { message ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(CoreCommonR.string.artist_follow_failed, message.asString()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

/** 挨着关注按钮的别的按钮也用这一套，才一样高、一样圆 */
internal val CreatorButtonHeight = 48.dp
internal val CreatorButtonCorner = 18.dp
internal val CreatorButtonPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)
