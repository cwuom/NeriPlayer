package moe.ouom.neriplayer.ui.screen.mod.ask

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.dialog.ModDialogIcon
import moe.ouom.neriplayer.mod.dialog.ModDialogImage
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.ui.playback.visual.mod.ModIconImage
import moe.ouom.neriplayer.ui.playback.visual.mod.usableIconArt
import moe.ouom.neriplayer.ui.screen.mod.ModAvatar
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest

private const val WIDE_PIXELS = 960
private const val SQUARE_PIXELS = 448
internal const val MOD_PICTURE_RATIO = 16f / 9f

/** 这个弹窗是哪个模组弹的。由应用写上，模组改不掉也去不掉。[shown] 已经是模组自己的图标时，这里不再画一遍 */
@Composable
internal fun ModAskByline(
    modName: String, owner: ModManifest?, shown: ModDialogIcon?, modifier: Modifier = Modifier, centered: Boolean = false
) = Row(
    modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start), Alignment.CenterVertically
) {
    if (owner != null && shown != ModDialogIcon.Own) ModAvatar(owner, 18.dp)
    Text(
        stringResource(CoreCommonR.string.mod_dialog_from, modNameLine(modName)), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis
    )
}

/**
 * 写在应用自己那句话里的模组名
 *
 * 有的语言把“模组”两个字放在名字后面，名字太长就会把它们挤掉；换行和改变文字方向的符号也能让整句话变样
 */
internal fun modNameLine(name: String): String {
    val line = name.map { if (it.isWhitespace()) ' ' else it }.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT && it != JOINER }
        .joinToString("").trim()
    return if (line.length <= MAX_NAME_CHARS) line else line.take(MAX_NAME_CHARS - 1).trimEnd(Char::isHighSurrogate).trimEnd() + "…"
}

/** 有的表情由几个符号连成，靠它连着 */
private const val JOINER = '\u200D'
private const val MAX_NAME_CHARS = 40

/** 标题上方的图标。[danger] 时跟着主按钮用警示色 */
@Composable
internal fun ModAskIcon(icon: ModDialogIcon, owner: ModManifest?, danger: Boolean = false, size: Dp = 52.dp) {
    if (icon is ModDialogIcon.Own) {
        if (owner != null) ModAvatar(owner, size)
        return
    }
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.32f)).background(color.copy(alpha = 0.13f)), contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides color) { ModAskGlyph((icon as ModDialogIcon.Drawn).icon, size * 0.54f) }
    }
}

/** 已经核对过，仍然画不出来的话空着 */
@Composable
internal fun ModAskGlyph(icon: ModIcon, size: Dp, modifier: Modifier = Modifier) {
    val art = remember(icon) { usableIconArt(icon) }
    if (art != null) ModIconImage(art, contentDescription = null, modifier, size = size)
}

/** 大小由应用定，图片只是裁切后填满。还在加载、断网或加载失败时是一块带图标的底色，版面不会跳动 */
@Composable
internal fun ModAskPicture(image: ModDialogImage, modifier: Modifier, corner: Dp = 18.dp) = Box(
    modifier.clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)), contentAlignment = Alignment.Center
) {
    Icon(Icons.Outlined.Image, contentDescription = null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f))
    val context = LocalContext.current
    val request = remember(context, image) {
        fastScrollableImageRequest(context, data = image.url, sizePx = if (image.wide) WIDE_PIXELS else SQUARE_PIXELS)
    }
    AsyncImage(request, image.description.ifBlank { null }, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}
