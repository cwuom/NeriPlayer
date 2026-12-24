package moe.ouom.neriplayer.ui.screen.mod.snack

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.mod.ModSnack
import moe.ouom.neriplayer.mod.broker.ModSnackbar
import moe.ouom.neriplayer.mod.broker.ModSnackbarEnd
import moe.ouom.neriplayer.mod.broker.ModSnackbarTone
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.screen.mod.ask.ModAskGlyph
import moe.ouom.neriplayer.ui.screen.mod.ask.modNameLine
import moe.ouom.neriplayer.ui.screen.mod.modTileInk
import moe.ouom.neriplayer.ui.theme.NeriMotion

internal const val MOD_SNACKBAR_TAG = "mod_snackbar"
internal val SnackbarMaxWidth = 600.dp

/** 和应用自己的提示条是同一个样子，开头写着模组的名字，和模组的 toast 一样 */
@Composable
internal fun ModSnackbarCard(snack: ModSnack, modifier: Modifier = Modifier) {
    val snackbar = snack.snackbar
    val scope = rememberCoroutineScope()
    val swipe = remember(snack) { SnackSwipe(scope) { snack.finish(ModSnackbarEnd.Dismissed) } }
    Snackbar(
        modifier.widthIn(max = SnackbarMaxWidth).swiped(swipe).padding(12.dp).testTag(MOD_SNACKBAR_TAG).semantics {
            liveRegion = LiveRegionMode.Polite
            dismiss {
                snack.finish(ModSnackbarEnd.Dismissed)
                true
            }
        },
        action = snackbar.action?.let { title ->
            {
                TextButton(
                    onClick = { snack.finish(ModSnackbarEnd.Action) }, colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor)
                ) { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    ) {
        // 三行时系统的提示条不在下面留空，自己留一点，上下才一样宽
        Row(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            SnackbarIcon(snackbar)
            Text("${modNameLine(snack.modName)}: ${snackbar.text}", maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SnackbarIcon(snackbar: ModSnackbar) {
    val look = toneLook(snackbar.tone)
    val ink = look?.second?.let { hue -> modTileInk(hue, dark = SnackbarDefaults.color.luminance() < 0.5f) } ?: LocalContentColor.current
    CompositionLocalProvider(LocalContentColor provides ink) {
        val icon = snackbar.icon
        if (icon != null) ModAskGlyph(icon, 20.dp)
        else look?.first?.let { Icon(it, contentDescription = null, Modifier.size(20.dp)) }
    }
}

/** 没写图标时用哪一个，和它的色相。提示条的底色和页面相反，不能直接用主题里的颜色 */
private fun toneLook(tone: ModSnackbarTone): Pair<ImageVector, Float>? = when (tone) {
    ModSnackbarTone.Normal -> null
    ModSnackbarTone.Success -> Icons.Outlined.CheckCircleOutline to 140f
    ModSnackbarTone.Warning -> Icons.Outlined.WarningAmber to 42f
    ModSnackbarTone.Error -> Icons.Outlined.ErrorOutline to 4f
}

/** 提示条跟着手指走。松手以后不是弹回来就是顺着推的方向离开 */
@Stable
private class SnackSwipe(private val scope: CoroutineScope, private val onLeave: () -> Unit) {
    private val moved = Animatable(Offset.Zero, Offset.VectorConverter)
    val offset: Offset get() = moved.value

    /** 上面没有地方可以收，往上只跟着动一点点 */
    fun drag(by: Offset) {
        scope.launch { moved.snapTo(offset + if (offset.y + by.y < 0f) by.copy(y = by.y * STIFF) else by) }
    }

    fun drop(velocity: Offset, size: Size, flick: Float) {
        val leaves = snackLeaves(offset, velocity, size, flick)
        scope.launch { moved.animateTo(if (leaves) snackExit(offset, velocity, size) else Offset.Zero, NeriMotion.smooth(), velocity) }
        if (leaves) onLeave()
    }

    private companion object {
        const val STIFF = 0.2f
    }
}

/** 往两边或者往下推得够远，或者甩得够快 */
internal fun snackLeaves(offset: Offset, velocity: Offset, size: Size, flick: Float): Boolean {
    val aside = abs(offset.x) > size.width * 0.35f || abs(velocity.x) > flick && offset.x * velocity.x > 0f
    val down = offset.y > size.height * 0.5f || velocity.y > flick && offset.y > 0f
    return aside || down
}

/** 往哪边推得多就从哪边离开 */
internal fun snackExit(offset: Offset, velocity: Offset, size: Size): Offset {
    val aside = abs(offset.x) + abs(velocity.x) * GLIDE_SECONDS
    val down = offset.y + velocity.y * GLIDE_SECONDS
    return if (aside / size.width * size.height >= down) Offset(if (offset.x < 0f) -size.width else size.width, offset.y) else Offset(offset.x, size.height * 2)
}

private const val GLIDE_SECONDS = 0.15f

/** 手指认的是没有动过的位置，速度才不会算错 */
private fun Modifier.swiped(swipe: SnackSwipe): Modifier = pointerInput(swipe) {
    val tracker = VelocityTracker()
    detectDragGestures(
        onDragStart = { tracker.resetTracking() },
        onDragEnd = { tracker.calculateVelocity().let { swipe.drop(Offset(it.x, it.y), size.toSize(), 400.dp.toPx()) } },
        onDragCancel = { swipe.drop(Offset.Zero, size.toSize(), Float.MAX_VALUE) }
    ) { change, by ->
        tracker.addPointerInputChange(change)
        change.consume()
        swipe.drag(by)
    }
}.graphicsLayer {
    translationX = swipe.offset.x
    translationY = swipe.offset.y
    alpha = 1f - (abs(swipe.offset.x) / size.width).coerceIn(0f, 1f) * 0.7f
}
