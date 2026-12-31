package moe.ouom.neriplayer.ui.component.song

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.core.player.heartbeat.playAllStartIndex
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModBadge
import moe.ouom.neriplayer.ui.feedback.AppFeedback

/** 模组说这首歌放不了，值是写给用户看的原因 */
internal val SongItem.disabledReason: String? get() = modInfo?.disabled

/** 歌名和跟在后面的小标签。没有标签的歌和原来一样只有一行字 */
@Composable
internal fun SongTitle(
    title: String, badges: List<ModBadge>?, style: TextStyle, modifier: Modifier = Modifier,
    color: Color = Color.Unspecified, subtitle: String? = null
) {
    val text = songTitleText(title, subtitle, color)
    if (badges.isNullOrEmpty()) return Text(text, modifier, color, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style)
    Row(modifier, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        // 歌名太长时先缩歌名，标签始终看得全
        Text(text, Modifier.weight(1f, fill = false), color, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style)
        badges.forEach { ModBadgeLabel(it) }
    }
}

@Composable
internal fun ModBadgeLabel(badge: ModBadge, modifier: Modifier = Modifier) {
    val color = modToneColor(badge.tone, MaterialTheme.colorScheme)
    Text(
        badge.text,
        modifier.background(color.copy(alpha = 0.14f), RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 1.dp).widthIn(max = 96.dp),
        color, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall
    )
}

/** 颜色跟着主题走，写了不认识的名字就用普通的次要文字颜色 */
internal fun modToneColor(tone: String?, colors: ColorScheme): Color = when (tone) {
    "primary", "info" -> colors.primary
    "secondary", "success" -> colors.secondary
    "tertiary", "warning" -> colors.tertiary
    "error", "danger" -> colors.error
    else -> colors.onSurfaceVariant
}

/** 放不了的歌变淡 */
internal fun Modifier.dimmedWhenDisabled(song: SongItem): Modifier = if (song.disabledReason == null) this else alpha(DISABLED_ALPHA)

/** 放得了的歌和它们在新列表里的位置。放不了的不进队列，不然放到它时会停下来 */
internal class PlayableSongs(all: List<SongItem>) {
    private val skipped = all.runningFold(0) { count, song -> if (song.disabledReason == null) count else count + 1 }
    val songs: List<SongItem> = if (skipped.last() == 0) all else all.filter { it.disabledReason == null }

    fun position(index: Int): Int = index - skipped[index]
}

/** 点了放不了的歌说出原因，别的照常放 */
internal fun playOrExplain(songs: List<SongItem>, index: Int, explain: (String) -> Unit = ::toast, play: (List<SongItem>, Int) -> Unit) {
    val reason = songs[index].disabledReason
    if (reason != null) return explain(reason)
    val playable = PlayableSongs(songs)
    play(playable.songs, playable.position(index))
}

/** 播放全部时从 [index] 开始，那一首放不了就从它后面放得了的开始 */
internal fun playFrom(songs: List<SongItem>, index: Int, explain: (String) -> Unit = ::toast, play: (List<SongItem>, Int) -> Unit) {
    val playable = PlayableSongs(songs)
    if (playable.songs.isEmpty()) return explain(songs[index].disabledReason.orEmpty())
    play(playable.songs, playable.position(index).coerceAtMost(playable.songs.lastIndex))
}

/** 播放全部或者随机播放。放不了的先去掉，再避开「不喜欢」名单选第一首 */
internal fun playWhole(songs: List<SongItem>, shuffled: Boolean, explain: (String) -> Unit = ::toast, play: (List<SongItem>, Int) -> Unit) {
    val playable = PlayableSongs(songs).songs
    if (playable.isEmpty()) return explain(songs.first().disabledReason.orEmpty())
    play(playable, playAllStartIndex(playable, shuffled))
}

private fun toast(message: String) = AppFeedback.showToast(message = message)

private const val DISABLED_ALPHA = 0.45f
