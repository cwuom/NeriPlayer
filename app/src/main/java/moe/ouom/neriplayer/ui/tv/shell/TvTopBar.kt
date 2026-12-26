package moe.ouom.neriplayer.ui.tv.shell

import android.text.format.DateFormat
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Date
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.bigscreen.component.BigCover
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigMetrics
import moe.ouom.neriplayer.ui.bigscreen.component.BigSelectOnFocus
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurface
import moe.ouom.neriplayer.ui.bigscreen.component.BigSurfaceDefaults
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.bigscreen.shell.BigNavigator
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.component.focus.requestWhenLaidOut

private val BarHeight = 46.dp

/** 用方向键最后走到的那个栏目 */
private class ReachedSection {
    var section: BigSection? = null
}

/**
 * 顶部导航
 *
 * 左右键停到哪一栏就换到哪一栏，按下键或确定键进内容。
 * 从内容按上键回来时先停在当前这一栏。
 * [onFocusSelect] 返回假表示焦点不是用户移过来的，这时回到当前这一栏
 */
@Composable
internal fun TvTopBar(
    navigator: BigNavigator,
    song: SongItem?,
    coverUrl: String?,
    requester: FocusRequester,
    onFocusSelect: (BigSection) -> Boolean,
    onEnter: (BigSection) -> Unit,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val selected = remember { FocusRequester() }
    var inside by remember { mutableStateOf(false) }
    val reached = remember { ReachedSection() }
    // 停在导航栏上按返回回到首页时，焦点跟着选中的栏目走。
    // 自己用方向键走到的不用管：页面切换要一点时间，这时再去要焦点，会把已经走到下一个的焦点拉回来
    LaunchedEffect(navigator.section) { if (inside && reached.section != navigator.section) selected.requestWhenLaidOut() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { inside = it.hasFocus }
            .focusRequester(requester)
            .focusProperties { this.onEnter = { selected.requestFocus() } }
            .focusGroup()
            .padding(start = BigMetrics.edge - 12.dp, end = BigMetrics.edge, top = 24.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        navigator.sections.forEach { section ->
            val current = navigator.section == section
            TvBarItem(
                section, current, if (current) Modifier.focusRequester(selected) else Modifier,
                onFocusSelect = {
                    if (onFocusSelect(section)) reached.section = section else selected.requestFocus()
                },
                onClick = { onEnter(section) }
            )
        }
        Spacer(Modifier.weight(1f))
        if (song != null) TvPlayingPill(song, coverUrl, onOpenPlayer)
        TvClock()
    }
}

@Composable
private fun TvBarItem(section: BigSection, current: Boolean, modifier: Modifier, onFocusSelect: () -> Unit, onClick: () -> Unit) = BigSurface(
    onClick = onClick,
    shape = CircleShape,
    modifier = modifier.height(BarHeight).semantics { selected = current },
    colors = if (current) BigSurfaceDefaults.selected() else BigSurfaceDefaults.quiet(),
    role = Role.Tab
) { focused ->
    BigSelectOnFocus(focused, current, onFocusSelect)
    Row(
        Modifier.padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            section.icon, contentDescription = null, modifier = Modifier.size(22.dp),
            tint = if (current && !focused) MaterialTheme.colorScheme.primary else LocalContentColor.current
        )
        BigLine(stringResource(section.labelRes), BigText.title, alpha = if (current || focused) 1f else 0.78f)
    }
}

/** 正在播放的歌，按确定键回到播放页 */
@Composable
private fun TvPlayingPill(song: SongItem, coverUrl: String?, onClick: () -> Unit) {
    val label = "${stringResource(AppR.string.tv_now_playing)} ${song.displayName()}"
    BigSurface(
        onClick = onClick,
        shape = CircleShape,
        modifier = Modifier.height(BarHeight).semantics { contentDescription = label }
    ) { focused ->
        Row(
            Modifier.padding(start = 6.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BigCover(coverUrl, 34.dp, Modifier.size(34.dp), shape = CircleShape)
            BigLine(song.displayName(), BigText.body, Modifier.widthIn(max = 170.dp), scrolling = focused)
        }
    }
}

/** 播放器常常全屏开着，角上留个时间 */
@Composable
private fun TvClock() {
    val context = LocalContext.current
    val time by produceState(DateFormat.getTimeFormat(context).format(Date()), context) {
        while (true) {
            delay(MinuteMillis - System.currentTimeMillis() % MinuteMillis)
            value = DateFormat.getTimeFormat(context).format(Date())
        }
    }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        BigLine(time, BigText.title, Modifier.padding(start = 14.dp), alpha = 0.8f)
    }
}

private const val MinuteMillis = 60_000L
