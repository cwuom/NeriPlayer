package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import moe.ouom.neriplayer.data.roaming.RoamingCatalog
import moe.ouom.neriplayer.data.roaming.RoamingFeeling
import moe.ouom.neriplayer.ui.component.insight.SwellCharacter
import moe.ouom.neriplayer.ui.component.insight.smoothStep
import moe.ouom.neriplayer.ui.component.playback.progress.ChorusMark

/** 一根音柱代表一首分析过的歌，正好是够漫游的数目 */
internal const val STAGE_BARS = RoamingCatalog.FULL_TRACKS

private const val VALLEY = 0.16f
private const val TURN = (2 * PI).toFloat()

/** 音柱比进度条高得多，同样的起伏要再放大一点才看得出来 */
private const val RIPPLE_SCALE = 1.5f

/** 情绪小图形放大以后的样子：轮廓和律动都用 [SwellCharacter]，和进度条、统计里同一种情绪是一个样 */
internal class MoodBars private constructor(private val swells: List<Swell>) {
    private class Swell(val character: SwellCharacter, val height: Float)

    private class Bar(val at: Float, val mark: ChorusMark, val character: SwellCharacter, val resting: Float)

    /** 律动时每一帧都要用，先摆好，画的时候不再新建对象 */
    private val bars = List(STAGE_BARS) { bar ->
        val at = (bar + 0.5f) / STAGE_BARS
        val index = (at * swells.size).toInt().coerceIn(swells.indices)
        val swell = swells[index]
        // 两头收成一个点，中间的低谷留一点高度，看着还是连着的一段
        val rest = VALLEY * smoothStep((minOf(at, 1f - at) * swells.size * 2f).coerceIn(0f, 1f))
        Bar(
            at = at, mark = ChorusMark(index.toFloat() / swells.size, (index + 1f) / swells.size, at), character = swell.character,
            resting = rest + (1f - rest) * swell.character.liftAt(at * swells.size - index) * swell.height
        )
    }

    /** 第 [bar] 根此刻的高度，0..1。[flow] 是律动的强弱，0 是静止 */
    fun heightAt(bar: Int, phase: Float, flow: Float): Float = bars[bar].run {
        if (flow <= 0f) return resting
        // 只往下收，不往上顶，最高的几根才不会被画布削平
        val dip = mark.rippleAt(at, phase * TURN, character) - 1f - character.ripple
        resting * (1f + dip * RIPPLE_SCALE * flow)
    }

    companion object {
        /** [feeling] 为空是什么心情都行，四种轮廓各来一段 */
        fun of(feeling: RoamingFeeling?): MoodBars {
            if (feeling == null) return MoodBars(
                listOf(
                    Swell(SwellCharacter.Bloom, 0.78f), Swell(SwellCharacter.Ebb, 1f), Swell(SwellCharacter.Drift, 0.85f), Swell(SwellCharacter.Surge, 0.92f)
                )
            )
            val character = SwellCharacter.of(feeling.face)
            // 起伏快的情绪多几段
            val heights = if (character.cycles > 1) listOf(0.72f, 1f, 0.62f) else listOf(1f, 0.68f)
            return MoodBars(heights.map { Swell(character, it) })
        }
    }
}

/** 传进来的都是函数，又单独占一层：变化时只重画这一块，卡片上别的东西不动。前 [lit] 根亮着，其余缩成一个点，等着歌 */
@Composable
internal fun MoodBarsCanvas(height: (Int) -> Float, lit: () -> Float, color: () -> Color, idle: Color, modifier: Modifier = Modifier) = Spacer(
    modifier.graphicsLayer().drawBehind {
        // 和小图形一样，柱子和空隙一样宽
        val width = size.width / (STAGE_BARS * 2 - 1)
        val live = lit()
        val ink = color()
        repeat(STAGE_BARS) { bar ->
            val awake = (live - bar).coerceIn(0f, 1f)
            val half = (size.height - width) / 2f * height(bar) * awake
            val x = width * (bar * 2 + 0.5f)
            drawLine(lerp(idle, ink, awake), Offset(x, center.y - half), Offset(x, center.y + half), width, StrokeCap.Round)
        }
    }
)
