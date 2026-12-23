package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.mod.page.ModPageButton
import moe.ouom.neriplayer.mod.page.PageButtonStyle
import moe.ouom.neriplayer.ui.component.control.Button
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.control.FilledTonalButton
import moe.ouom.neriplayer.ui.component.control.OutlinedButton
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import moe.ouom.neriplayer.ui.screen.mod.rememberModIcon
import moe.ouom.neriplayer.ui.screen.tab.settings.page.settingsCardFallbackColor
import moe.ouom.neriplayer.ui.theme.NeriDesign
import moe.ouom.neriplayer.util.media.fastScrollableImageRequest

/** 卡片的一段。上下相连的几段拼成一张，每一段都是列表里单独的一项，再长也只画看得见的 */
@Composable
internal fun PagePanel(first: Boolean, last: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val radius = if (NeriDesign.isClean) 22.dp else 24.dp
    val top = if (first) radius else 0.dp
    val bottom = if (last) radius else 0.dp
    Column(
        Modifier.fillMaxWidth().padding(horizontal = LocalPageInset.current).clip(RoundedCornerShape(top, top, bottom, bottom))
            .background(settingsCardFallbackColor).padding(top = if (first) 4.dp else 0.dp, bottom = if (last) 4.dp else 0.dp),
        content = content
    )
}

/** 按钮上的文字和图标，等了一会儿还没做完时图标换成转圈 */
@Composable
internal fun PageButton(button: ModPageButton, scene: PageScene, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val click: () -> Unit = {
        context.performHapticFeedback()
        button.action?.let(scene.page::act)
    }
    val icon = rememberModIcon(button.icon)
    val slow = rememberSlow(scene.isBusy(button.action))
    val enabled = button.enabled && button.action != null
    val label: @Composable RowScope.() -> Unit = {
        if (slow) CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
        else if (icon != null) Icon(icon, contentDescription = null, Modifier.size(18.dp))
        if (slow || icon != null) Spacer(Modifier.width(8.dp))
        Text(button.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    when (button.style) {
        PageButtonStyle.Tonal -> FilledTonalButton(click, modifier, enabled, content = label)
        PageButtonStyle.Primary -> Button(click, modifier, enabled, content = label)
        PageButtonStyle.Outline -> OutlinedButton(click, modifier, enabled, content = label)
        PageButtonStyle.Text -> TextButton(click, modifier, enabled, content = label)
        PageButtonStyle.Danger -> Button(
            click, modifier, enabled, content = label,
            colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
        )
    }
}

/** 图片加载好之前和加载不了时都有底色，不会空出一块 */
@Composable
internal fun PagePicture(
    url: String?, sizePx: Int, offlineMode: Boolean, shape: Shape, modifier: Modifier, onClick: (() -> Unit)? = null, below: @Composable () -> Unit = {}
) = Box(
    modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
        .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)),
    contentAlignment = Alignment.Center
) {
    below()
    if (url.isNullOrEmpty()) return@Box
    val context = LocalContext.current
    val request = remember(context, url, sizePx, offlineMode) {
        fastScrollableImageRequest(context, data = url, sizePx = sizePx, offlineMode = offlineMode)
    }
    AsyncImage(request, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}

/** 什么也没有、出错了或者已经关掉时的说明 */
@Composable
internal fun PageMessage(
    title: String, detail: String, icon: ImageVector?, modifier: Modifier = Modifier, padding: Dp = 40.dp, action: @Composable () -> Unit = {}
) = Column(
    modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = padding), horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(8.dp)
) {
    val colors = MaterialTheme.colorScheme
    if (icon != null) Icon(icon, contentDescription = null, Modifier.padding(bottom = 4.dp).size(44.dp), tint = colors.onSurfaceVariant.copy(alpha = 0.72f))
    if (title.isNotEmpty()) Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    if (detail.isNotEmpty()) Text(
        detail, Modifier.widthIn(max = 420.dp), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center
    )
    Box(Modifier.padding(top = 4.dp)) { action() }
}
