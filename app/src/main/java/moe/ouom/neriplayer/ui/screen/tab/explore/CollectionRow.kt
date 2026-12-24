package moe.ouom.neriplayer.ui.screen.tab.explore

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.ui.theme.neriRoundedShape

/** 正画在媒体库里。歌单、专辑和歌手的边距、间隔和字号跟应用自己的歌单一样，别处紧一些 */
internal val LocalShelfRows = staticCompositionLocalOf { false }

/** 一行歌单、专辑或者歌手的样子。[outer] 是按下时那块底色离两边和上下多远 */
internal class CollectionRowLook(val outer: Modifier, val coverShape: Shape, val gap: Dp, val title: TextStyle, val detail: TextStyle)

internal val collectionRowLook: CollectionRowLook
    @Composable @ReadOnlyComposable
    get() = with(MaterialTheme.typography) {
        if (LocalShelfRows.current) CollectionRowLook(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp).clip(neriRoundedShape(12.dp)), neriRoundedShape(8.dp), 16.dp, bodyLarge, bodyMedium
        )
        else CollectionRowLook(Modifier, neriRoundedShape(12.dp), 14.dp, titleMedium, bodySmall)
    }

/** 左边一个方块，右边标题和一行说明。[click] 是点了做什么 */
@Composable
internal fun CollectionRow(
    look: CollectionRowLook, detail: String, click: Modifier, leading: @Composable () -> Unit, title: @Composable () -> Unit, trailing: @Composable () -> Unit
) = Row(look.outer.fillMaxWidth().then(click).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    leading()
    Spacer(Modifier.width(look.gap))
    Column(Modifier.weight(1f)) {
        title()
        Text(detail, style = look.detail, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    trailing()
}
