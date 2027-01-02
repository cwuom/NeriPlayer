package moe.ouom.neriplayer.ui.bigscreen.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.song.songTitleText
import moe.ouom.neriplayer.ui.theme.inAppFont

/** 电视上最小也要 14sp，正文 16sp 起；用户选了自定义字体时一起换 */
internal object BigText {
    private val Hero = TextStyle(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold)
    private val Page = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold)
    private val Section = TextStyle(fontSize = 20.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold)
    private val Title = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)
    private val Body = TextStyle(fontSize = 16.sp, lineHeight = 22.sp)
    private val Label = TextStyle(fontSize = 14.sp, lineHeight = 19.sp)

    val hero: TextStyle @Composable @ReadOnlyComposable get() = Hero.inAppFont()
    val page: TextStyle @Composable @ReadOnlyComposable get() = Page.inAppFont()
    val section: TextStyle @Composable @ReadOnlyComposable get() = Section.inAppFont()
    val title: TextStyle @Composable @ReadOnlyComposable get() = Title.inAppFont()
    val body: TextStyle @Composable @ReadOnlyComposable get() = Body.inAppFont()
    val label: TextStyle @Composable @ReadOnlyComposable get() = Label.inAppFont()
}

@Composable
internal fun BigPageTitle(text: String, modifier: Modifier = Modifier) = Text(
    text = text,
    style = BigText.page,
    color = MaterialTheme.colorScheme.onSurface,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
    modifier = modifier.semantics { heading() }
)

/** 一行放不下的字，拿到焦点时滚动显示全 */
@Composable
internal fun BigLine(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    scrolling: Boolean = false,
    alpha: Float = 1f,
    textAlign: TextAlign? = null,
    songSubtitle: String? = null
) = Text(
    text = songTitleText(text, songSubtitle, LocalContentColor.current.copy(alpha = alpha)),
    style = style,
    color = LocalContentColor.current.copy(alpha = alpha),
    maxLines = 1,
    overflow = if (scrolling) TextOverflow.Clip else TextOverflow.Ellipsis,
    textAlign = textAlign,
    modifier = if (scrolling) modifier.basicMarquee(iterations = Int.MAX_VALUE) else modifier
)

@Composable
internal fun BigButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    focusKey: String? = null,
    enabled: Boolean = true,
    colors: BigSurfaceColors = BigSurfaceDefaults.filled()
) = BigSurface(
    onClick = onClick,
    shape = CircleShape,
    modifier = modifier.heightIn(min = 48.dp),
    focusKey = focusKey,
    enabled = enabled,
    colors = colors
) {
    Row(
        modifier = Modifier.padding(start = if (icon == null) 22.dp else 16.dp, end = 22.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
        BigLine(text, BigText.title)
    }
}

@Composable
internal fun BigIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    active: Boolean = false,
    enabled: Boolean = true,
    focusKey: String? = null,
    colors: BigSurfaceColors = if (active) BigSurfaceDefaults.selected() else BigSurfaceDefaults.quiet()
) = BigSurface(
    onClick = onClick,
    shape = CircleShape,
    modifier = modifier.size(size).semantics { contentDescription = label },
    focusKey = focusKey,
    enabled = enabled,
    colors = colors,
    focusedScale = 1.1f
) { focused ->
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (active && !focused) MaterialTheme.colorScheme.primary else LocalContentColor.current,
        modifier = Modifier.size(size * 0.54f)
    )
}

/** 飞快按过去的标签不算，停住了才切换 */
private const val TabSettleMillis = 220L

/** 焦点停上去就选中，不用再按确定 */
@Composable
internal fun BigSelectOnFocus(focused: Boolean, selected: Boolean, onSelect: () -> Unit) {
    val select by rememberUpdatedState(onSelect)
    LaunchedEffect(focused, selected) {
        if (!focused || selected) return@LaunchedEffect
        delay(TabSettleMillis)
        select()
    }
}

/** 分类标签：焦点停上去就切换；[selected] 的那个在焦点离开后仍然亮着 */
@Composable
internal fun BigTab(text: String, selected: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier, focusKey: String? = null) =
    BigSurface(
        onClick = onSelect,
        shape = CircleShape,
        modifier = modifier.semantics { this.selected = selected },
        focusKey = focusKey,
        colors = if (selected) BigSurfaceDefaults.selected() else BigSurfaceDefaults.quiet(),
        role = Role.Tab
    ) { focused ->
        BigSelectOnFocus(focused, selected, onSelect)
        BigLine(text, BigText.title, Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
    }

/** 从别处进到这一排标签时先停在 [selected] 上，不会顺手把标签换掉 */
internal fun Modifier.bigTabRow(selected: FocusRequester): Modifier =
    focusProperties { onEnter = { selected.requestFocus() } }.focusGroup()

/** 说明文字基本都能显示全，只防着特别长的把一行撑得太高 */
private const val SummaryLines = 5
private const val FocusedTitleLines = 5

/** 设置和选项列表里的一行；[value] 是当前的选择，[switched] 不为空时画成开关 */
@Composable
internal fun BigOptionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    value: String? = null,
    icon: ImageVector? = null,
    checked: Boolean = false,
    switched: Boolean? = null,
    enabled: Boolean = true,
    focusKey: String? = null
) = BigSurface(
    onClick = onClick,
    shape = BigMetrics.rowShape,
    modifier = modifier.fillMaxWidth().then(if (switched == null) Modifier else Modifier.semantics { toggleableState = ToggleableState(switched) }),
    role = if (switched == null) Role.Button else Role.Switch,
    focusKey = focusKey,
    enabled = enabled,
    colors = if (checked) BigSurfaceDefaults.selected() else BigSurfaceDefaults.quiet(),
    focusedScale = 1.02f,
    contentAlignment = Alignment.CenterStart
) { focused ->
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            // 分 P 名常常只有最后几个字不一样，停在上面时写全
            Text(title, style = BigText.title, maxLines = if (focused) FocusedTitleLines else 2, overflow = TextOverflow.Ellipsis)
            if (!summary.isNullOrBlank()) {
                Text(
                    summary, style = BigText.label, color = LocalContentColor.current.copy(alpha = 0.7f),
                    maxLines = SummaryLines, overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (value != null) BigLine(value, BigText.body, Modifier.widthIn(max = 220.dp), scrolling = focused, alpha = 0.76f)
        if (switched != null) BigSwitchMark(switched)
        if (checked) Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(22.dp))
    }
}

/** 一格一格调的一行：左右两个按钮减和加，遥控器、旋钮和手指都能用 */
@Composable
internal fun BigStepRow(
    title: String,
    value: String,
    onLess: () -> Unit,
    onMore: () -> Unit,
    summary: String? = null,
    icon: ImageVector? = null,
    canLess: Boolean = true,
    canMore: Boolean = true
) = Row(
    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp)
) {
    if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.padding(end = 6.dp).size(24.dp))
    Column(Modifier.weight(1f)) {
        Text(title, style = BigText.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!summary.isNullOrBlank()) Text(summary, style = BigText.label, color = LocalContentColor.current.copy(alpha = 0.7f))
    }
    // 到头了也留着焦点，按钮只是不再起作用
    BigIconButton(Icons.Rounded.Remove, "$title −", { if (canLess) onLess() }, size = 42.dp)
    BigLine(value, BigText.body, Modifier.widthIn(min = 68.dp), textAlign = TextAlign.Center)
    BigIconButton(Icons.Rounded.Add, "$title +", { if (canMore) onMore() }, size = 42.dp)
}

/** 只画样子，按整行切换 */
@Composable
private fun BigSwitchMark(on: Boolean) {
    val shift by animateFloatAsState(if (on) 1f else 0f, label = "big_switch")
    val color = LocalContentColor.current
    val background = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(46.dp, 26.dp)) {
        val radius = size.height / 2
        drawRoundRect(lerp(color.copy(alpha = 0.26f), background, shift), cornerRadius = CornerRadius(radius))
        drawCircle(Color.White, radius = radius - 3.dp.toPx(), center = Offset(radius + (size.width - 2 * radius) * shift, radius))
    }
}

/** 整页的加载、为空和出错；有 [action] 时焦点能落在按钮上，重试期间 [busy] 只换图标，按钮不消失 */
@Composable
internal fun BigNotice(
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    icon: ImageVector? = null,
    busy: Boolean = false,
    action: (@Composable () -> Unit)? = null
) = Column(
    modifier = modifier.fillMaxSize().padding(horizontal = 48.dp),
    verticalArrangement = Arrangement.Center,
    horizontalAlignment = Alignment.CenterHorizontally
) {
    if (busy) {
        CircularProgressIndicator(Modifier.size(52.dp).padding(6.dp))
        Spacer(Modifier.height(16.dp))
    } else if (icon != null) {
        Icon(icon, null, Modifier.size(52.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
        Spacer(Modifier.height(16.dp))
    }
    Text(title, style = BigText.section, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
    if (message != null) {
        Spacer(Modifier.height(6.dp))
        Text(
            message, style = BigText.body, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 460.dp)
        )
    }
    if (action != null) {
        Spacer(Modifier.height(20.dp))
        action()
    }
}

@Composable
internal fun BigLoading(modifier: Modifier = Modifier) =
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(40.dp)) }

internal val BigPanelShape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp)
