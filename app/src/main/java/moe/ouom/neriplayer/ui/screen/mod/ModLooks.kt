package moe.ouom.neriplayer.ui.screen.mod

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.EmojiSymbols
import androidx.compose.material.icons.outlined.Equalizer
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Lyrics
import androidx.compose.material.icons.outlined.ManageSearch
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material.icons.outlined.ViewCompact
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material.icons.outlined.WebAsset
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.ui.ModColors
import moe.ouom.neriplayer.ui.playback.visual.mod.ModIconArt
import moe.ouom.neriplayer.ui.playback.visual.mod.ModIconImage
import moe.ouom.neriplayer.ui.playback.visual.mod.modIconVector
import moe.ouom.neriplayer.ui.theme.NeriDesign

internal fun modPermissionIcon(permission: ModPermission): ImageVector = when (permission) {
    ModPermission.Network -> Icons.Outlined.Language
    ModPermission.LocalNetwork -> Icons.Outlined.Router
    ModPermission.Storage -> Icons.Outlined.Save
    ModPermission.Source -> Icons.Outlined.LibraryMusic
    ModPermission.Account -> Icons.Outlined.AccountCircle
    ModPermission.PlayerRead -> Icons.Outlined.Equalizer
    ModPermission.AudioRead -> Icons.Outlined.GraphicEq
    ModPermission.PlayerControl -> Icons.Outlined.PlayCircle
    ModPermission.PlaybackModify -> Icons.Outlined.SwapHoriz
    ModPermission.AudioEffects -> Icons.Outlined.GraphicEq
    ModPermission.LyricsModify -> Icons.Outlined.Lyrics
    ModPermission.SearchModify -> Icons.Outlined.ManageSearch
    ModPermission.ListsModify -> Icons.AutoMirrored.Outlined.Sort
    ModPermission.MetadataModify -> Icons.Outlined.Sell
    ModPermission.Downloads -> Icons.Outlined.Download
    ModPermission.LibraryRead -> Icons.AutoMirrored.Outlined.QueueMusic
    ModPermission.LibraryWrite -> Icons.AutoMirrored.Outlined.PlaylistAdd
    ModPermission.PlatformRead -> Icons.Outlined.CloudQueue
    ModPermission.PlatformWrite -> Icons.Outlined.CloudUpload
    ModPermission.Server -> Icons.Outlined.Dns
    ModPermission.LanServer -> Icons.Outlined.Lan
    ModPermission.Menu -> Icons.Outlined.MoreHoriz
    ModPermission.Toast -> Icons.Outlined.Notifications
    ModPermission.Dialog -> Icons.Outlined.ChatBubbleOutline
    ModPermission.Share -> Icons.Outlined.Share
    ModPermission.Background -> Icons.Outlined.Wallpaper
    ModPermission.Effect -> Icons.Outlined.AutoAwesome
    ModPermission.Icon -> Icons.Outlined.EmojiSymbols
    ModPermission.Theme -> Icons.Outlined.Palette
    ModPermission.Text -> Icons.Outlined.TextFields
    ModPermission.HistoryRead -> Icons.Outlined.History
    ModPermission.DownloadsRead -> Icons.Outlined.DownloadDone
    ModPermission.DownloadsWrite -> Icons.Outlined.FileDownload
    ModPermission.Vibrate -> Icons.Outlined.Vibration
    ModPermission.Sound -> Icons.Outlined.NotificationsActive
    ModPermission.Volume -> Icons.AutoMirrored.Outlined.VolumeUp
    ModPermission.Device -> Icons.Outlined.PhoneAndroid
    ModPermission.HistoryModify -> Icons.Outlined.History
    ModPermission.Gesture -> Icons.Outlined.TouchApp
    ModPermission.Page -> Icons.Outlined.WebAsset
    ModPermission.Bar -> Icons.Outlined.ViewCompact
    ModPermission.Home -> Icons.Outlined.Home
}

/** 列表里用小图标说明这个模组带来了什么。联网、保存数据这类手段不算功能，不列出来 */
internal fun modCapabilities(mod: InstalledMod): List<ModPermission> = mod.manifest.requestedPermissions
    .filter { it in shownCapabilities && mod.isGranted(it) }

private val shownCapabilities = setOf(
    ModPermission.Source, ModPermission.PlaybackModify, ModPermission.LyricsModify, ModPermission.SearchModify,
    ModPermission.ListsModify, ModPermission.MetadataModify, ModPermission.Downloads, ModPermission.LibraryWrite,
    ModPermission.PlatformWrite, ModPermission.Server, ModPermission.Menu, ModPermission.AudioEffects, ModPermission.Gesture,
    ModPermission.Background, ModPermission.Effect, ModPermission.Icon, ModPermission.Theme, ModPermission.Text,
    ModPermission.HistoryRead, ModPermission.DownloadsWrite, ModPermission.Page, ModPermission.Bar, ModPermission.Home
)

/** 清单里带了图标就用它，颜色只取色相，深浅跟着主题走，和其他模组放在一起才整齐 */
@Composable
internal fun ModAvatar(manifest: ModManifest, size: Dp, modifier: Modifier = Modifier) {
    val art = remember(manifest.icon) { modManifestIcon(manifest.icon) }
    ModAvatar(manifest.id, manifest.name, size, modifier, remember(manifest) { modManifestHue(manifest) }, art)
}

/** 图标路径写错时当作没有，换成名字的第一个字 */
internal fun modManifestIcon(path: String): ModIconArt? = if (path.isEmpty()) null else try {
    ModIconArt(ModIcon.ofManifest(path))
} catch (_: IllegalArgumentException) {
    null
}

internal fun modManifestHue(manifest: ModManifest): Float = ModColors.parse(manifest.color)
    ?.let { color -> FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }[0] } ?: modHue(manifest.id)

/** 没有图标时用名字的第一个字和由标识算出来的颜色区分，同一个标识永远是同一种颜色 */
@Composable
internal fun ModAvatar(
    id: String, name: String, size: Dp, modifier: Modifier = Modifier, hue: Float = remember(id) { modHue(id) }, art: ModIconArt? = null
) {
    ModAvatarTile(hue, size, modifier) { ModAvatarFace(art, name, size) }
}

/** 图标底和墨色都从色相算出来，深浅跟着主题 */
@Composable
internal fun ModAvatarTile(hue: Float, size: Dp, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * 0.28f)).background(modTileColor(hue, dark)), contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(
            LocalContentColor provides modTileInk(hue, dark), content = content
        )
    }
}

internal fun modTileColor(hue: Float, dark: Boolean): Color = if (dark) Color.hsl(hue, 0.36f, 0.27f) else Color.hsl(hue, 0.52f, 0.86f)
internal fun modTileInk(hue: Float, dark: Boolean): Color = if (dark) Color.hsl(hue, 0.60f, 0.84f) else Color.hsl(hue, 0.58f, 0.28f)

@Composable
internal fun ModAvatarFace(art: ModIconArt?, name: String, size: Dp) {
    if (art != null) ModIconImage(art, contentDescription = null, size = size * 0.58f)
    else Text(
        modInitial(name), fontSize = (size.value * 0.44f).sp, lineHeight = (size.value * 0.5f).sp, fontWeight = FontWeight.SemiBold,
        color = LocalContentColor.current
    )
}

internal fun modHue(id: String): Float = (abs(id.hashCode().toLong() * 2_654_435_761L) % 360L).toFloat()

internal fun modInitial(name: String): String {
    val start = name.indexOfFirst(Char::isLetterOrDigit).takeIf { it >= 0 } ?: return "♪"
    return String(Character.toChars(name.codePointAt(start))).uppercase()
}

@Composable
internal fun rememberModIcon(icon: ModIcon?): ImageVector? = remember(icon) { icon?.let(::modIconVector) }

/** 圆形或方形的图标底，跟随当前界面风格，与设置首页一致。[slot] 是封面的形状，写了就和旁边的封面一样占满 [size] */
@Composable
internal fun ModIconTile(icon: ImageVector, size: Dp = 40.dp, warning: Boolean = false, slot: Shape? = null) {
    val colors = MaterialTheme.colorScheme
    val clean = NeriDesign.isClean
    val background = when {
        clean -> if (warning) colors.error else colors.primary
        warning -> colors.errorContainer
        else -> colors.secondaryContainer
    }
    val content = when {
        clean -> if (warning) colors.onError else colors.onPrimary
        warning -> colors.onErrorContainer
        else -> colors.onSecondaryContainer
    }
    Box(
        Modifier.size(if (clean && slot == null) size * 0.8f else size)
            .clip(slot ?: if (clean) RoundedCornerShape(size * 0.22f) else CircleShape).background(background),
        contentAlignment = Alignment.Center
    ) { Icon(icon, contentDescription = null, Modifier.size(size * 0.54f), tint = content) }
}

/** 模组相关页面共用的一行：左边图标，中间说明，右边控件 */
@Composable
internal fun ModRow(
    title: String,
    modifier: Modifier = Modifier,
    description: String = "",
    descriptionLines: Int = Int.MAX_VALUE,
    warning: Boolean = false,
    leading: @Composable () -> Unit,
    below: @Composable () -> Unit = {},
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    titleStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    trailing: @Composable RowScope.() -> Unit = {}
) = Row(
    modifier = modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(enabled, onClick = onClick))
        .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp)
) {
    leading()
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val colors = MaterialTheme.colorScheme
        Text(title, style = titleStyle, color = if (warning) colors.error else colors.onSurface)
        if (description.isNotBlank()) {
            Text(
                description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = descriptionLines, overflow = TextOverflow.Ellipsis
            )
        }
        below()
    }
    trailing()
}

@Composable
internal fun ModTag(text: String, warning: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Text(
        text, style = MaterialTheme.typography.labelSmall,
        color = if (warning) colors.onErrorContainer else colors.onSurfaceVariant,
        modifier = Modifier.clip(RoundedCornerShape(6.dp))
            .background(if (warning) colors.errorContainer else colors.onSurface.copy(alpha = 0.07f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}
