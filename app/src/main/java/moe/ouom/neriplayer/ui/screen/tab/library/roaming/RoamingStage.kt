package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.roaming.RoamingCatalog
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingFeeling
import moe.ouom.neriplayer.data.roaming.RoamingScene
import moe.ouom.neriplayer.ui.component.insight.MoodPalette
import moe.ouom.neriplayer.ui.theme.NeriMotion

/** 转盘上的心情，第一个是什么都行 */
internal val StageMoods: List<RoamingFeeling?> = listOf(null) + RoamingFeeling.entries
private val StageBars = StageMoods.map(MoodBars::of)
private const val AWAKEN_MILLIS = 900

/**
 * 漫游卡片此刻的样子。音柱的颜色和轮廓都跟着 [wheel] 连续变化，只在绘制时读。
 *
 * 放在列表外面记着，卡片滚出去再回来还是原样
 */
@Stable
internal class RoamingStage(
    val wheel: MoodWheelState,
    private val motion: BarsMotion,
    private val colors: List<Color>,
    private val energy: State<Float>,
    private val lit: State<Float>
) {
    fun color(): Color {
        val index = wheel.position.toInt().coerceIn(StageMoods.indices)
        return lerp(colors[index], colors[(index + 1).coerceAtMost(StageMoods.lastIndex)], wheel.position - index)
    }

    fun heightAt(bar: Int): Float {
        val index = wheel.position.toInt().coerceIn(StageMoods.indices)
        val from = StageBars[index].heightAt(bar, motion.phase, motion.flow)
        val between = wheel.position - index
        // 转盘停着时只用算一种心情
        val own = if (between == 0f) from else from + (StageBars[(index + 1).coerceAtMost(StageMoods.lastIndex)].heightAt(bar, motion.phase, motion.flow) - from) * between
        // 换场景时会弹一下，可能超过满格
        return motion.shape((own * energy.value).coerceIn(0f, 1f), bar, STAGE_BARS)
    }

    /** 有几根已经有了歌 */
    fun litBars(): Float = lit.value
}

/** 场景只让音柱更高或更平，轮廓和颜色还是那种心情的 */
internal fun energyOf(scene: RoamingScene?): Float = when (scene) {
    null, RoamingScene.COMMUTE -> 0.92f
    RoamingScene.WORKOUT -> 1f
    RoamingScene.CAFE -> 0.84f
    RoamingScene.STUDY -> 0.76f
    RoamingScene.SLEEP -> 0.58f
}

@Composable
internal fun rememberRoamingStage(choice: RoamingChoice, catalog: RoamingCatalog<SongItem>?, active: Boolean, playing: Boolean): RoamingStage {
    val locked = catalog != null && !catalog.ready
    val accent = MaterialTheme.colorScheme.primary
    val onDark = MoodPalette.isOnDark(MaterialTheme.colorScheme.onSurface)
    // 没选心情时就是主题色，选了以后是情绪自己的颜色，往主题色靠一点
    val colors = remember(accent, onDark) { StageMoods.map { mood -> mood?.let { MoodPalette.color(it.face, onDark, accent) } ?: accent } }
    val wheel = rememberMoodWheelState(if (locked) 0 else StageMoods.indexOf(choice.feeling), StageMoods.size)
    val energy = animateFloatAsState(energyOf(choice.scene.takeUnless { locked }), NeriMotion.bouncy(), label = "roaming-energy")
    val lit = animateFloatAsState(litBarsOf(catalog), tween(AWAKEN_MILLIS, easing = NeriMotion.Emphasized), label = "roaming-lit-bars")
    val motion = rememberBarsMotion(active, flowing = active && playing)
    return remember(wheel, motion, colors) { RoamingStage(wheel, motion, colors, energy, lit) }
}

/** 一首歌一根。范围小、不用三十首就够时按比例算，够了总是全部亮着 */
internal fun litBarsOf(catalog: RoamingCatalog<SongItem>?): Float = when {
    catalog == null -> 0f
    catalog.ready -> STAGE_BARS.toFloat()
    else -> STAGE_BARS * catalog.tracks.size.toFloat() / catalog.required
}
