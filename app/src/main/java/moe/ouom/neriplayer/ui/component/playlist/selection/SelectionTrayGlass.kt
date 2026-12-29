package moe.ouom.neriplayer.ui.component.playlist.selection

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassHost
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassController
import moe.ouom.neriplayer.ui.effect.glass.LocalAdvancedGlassSceneOpacity
import moe.ouom.neriplayer.ui.effect.glass.canSampleAdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.effect.glass.captureAdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.effect.glass.enhancedGlassRim
import moe.ouom.neriplayer.ui.effect.glass.rememberAdvancedGlassBackdrop
import moe.ouom.neriplayer.ui.theme.LocalHasCustomBackground
import moe.ouom.neriplayer.ui.theme.NeriDesign

/**
 * 托盘就在页面里面，不能和迷你播放器一样取样整个页面，不然会把自己也模糊掉，所以页面的内容要单独取样
 *
 * 没有开启高级模糊，或者托盘没有升起时返回 null，页面不会多画一层
 */
@Composable
internal fun rememberSelectionTrayBackdrop(rise: State<Float>): AdvancedGlassBackdrop? {
    val risen by remember(rise) { derivedStateOf { rise.value > 0f } }
    val backdrop = remember { AdvancedGlassBackdrop(cropsAboveRegions = true) }
    val frosted = canSampleAdvancedGlassBackdrop(LocalAdvancedGlassController.current, 0, AdvancedGlassRole.SelectionTray)
    return backdrop.takeIf { risen && frosted }
}

/** 标在页面的内容上，托盘的毛玻璃从这里取样 */
internal fun Modifier.behindSelectionTray(backdrop: AdvancedGlassBackdrop?): Modifier =
    if (backdrop == null) this else captureAdvancedGlassBackdrop(backdrop)

/** 托盘的毛玻璃底，与下面的迷你播放器是同一种玻璃。[page] 是页面的取样层，[opacity] 是托盘现在的透明度，只在取样时读取 */
@Composable
internal fun SelectionTrayGlass(page: AdvancedGlassBackdrop, color: Color, shape: Shape, opacity: () -> Float, modifier: Modifier) {
    val scene = LocalAdvancedGlassSceneOpacity.current
    val visible = remember(scene, opacity) { { scene() * opacity() } }
    // 背景图不在页面的内容里，由页面外面的取样层来模糊。这一层只登记要模糊的范围，自己什么都不画，不然边会描两遍
    if (LocalHasCustomBackground.current) {
        CompositionLocalProvider(LocalAdvancedGlassSceneOpacity provides visible) {
            AdvancedGlassSurface(AdvancedGlassRole.SelectionTray, modifier.drawWithContent {}, shape) {}
        }
    }
    val rim = if (hasGlassRim()) Modifier.enhancedGlassRim(shape, MaterialTheme.colorScheme.surface.luminance() < 0.5f) else Modifier
    AdvancedGlassHost(LocalAdvancedGlassController.current, backgroundBackdrop = page, contentBackdrop = rememberAdvancedGlassBackdrop()) {
        CompositionLocalProvider(LocalAdvancedGlassSceneOpacity provides visible) {
            AdvancedGlassSurface(AdvancedGlassRole.SelectionTray, modifier.then(rim), shape, fallbackColor = color, tintColor = color) {}
        }
    }
}

/** 这时玻璃自己带着高光边，不用再描一圈 */
@Composable
internal fun hasGlassRim(): Boolean = NeriDesign.tokens.enhancedEffects
