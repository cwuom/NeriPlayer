package moe.ouom.neriplayer.ui.component.song

import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModBadge

internal val LocalShowSongSubtitles = compositionLocalOf { true }

@Composable
internal fun SongTitle(
    song: SongItem,
    style: TextStyle,
    color: Color = Color.Unspecified,
    title: String = song.displayName(),
    badges: List<ModBadge>? = null
) {
    SongTitle(title, badges, style, color = color, subtitle = song.subtitle)
}

@Composable
internal fun songTitleText(song: SongItem, color: Color = Color.Unspecified): AnnotatedString =
    songTitleText(song.displayName(), song.subtitle, color)

/** 主副标题共享省略和滚动逻辑，仅在展示时拼接，复制时仍使用原歌名。 */
@Composable
internal fun songTitleText(title: String, subtitle: String?, color: Color): AnnotatedString {
    val visibleSubtitle = if (subtitle != null && LocalShowSongSubtitles.current) subtitle else null
    val contentColor = color.takeOrElse { LocalContentColor.current }
    return remember(title, visibleSubtitle, contentColor) {
        val extra = visibleSubtitle?.trim()
        if (extra.isNullOrEmpty() || title.trim().equals(extra, ignoreCase = true)) {
            return@remember AnnotatedString(title)
        }
        buildAnnotatedString {
            append(title)
            val secondary = contentColor.copy(alpha = contentColor.alpha * 0.68f)
            withStyle(SpanStyle(color = secondary)) {
                append("（$extra）")
            }
        }
    }
}
