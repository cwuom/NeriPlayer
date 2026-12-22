package moe.ouom.neriplayer.ui.playback.visual.mod

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.mod.manifest.ModBackground
import moe.ouom.neriplayer.mod.ui.ModColors

/** 模组对内置动态背景的调整，全部限制在不会闪烁、不会糊成一片的范围内 */
internal data class ModBackgroundTuning(
    val speed: Float = 1f,
    val reactivity: Float = 1f,
    private val saturation: Float = 0f,
    private val brightness: Float = 0f,
    private val colors: List<Int> = emptyList()
) {
    fun saturate(offset: Float): Float = offset + saturation

    fun light(offset: Float): Float = offset + brightness

    /** [points] 是内置背景每个色点的 RGBA；模组给的颜色不够时循环使用 */
    fun colors(points: FloatArray): FloatArray {
        if (colors.isEmpty()) return points
        return FloatArray(points.size) { index ->
            if (index % RGBA == RGBA - 1) points[index]
            else ModColors.floats(colors[index / RGBA % colors.size])[index % RGBA]
        }
    }

    companion object {
        val None = ModBackgroundTuning()
        private const val RGBA = 4
        private const val MAX_COLORS = 5
        private const val MAX_FACTOR = 3f
        private const val MAX_OFFSET = 0.5f

        fun of(background: ModBackground): ModBackgroundTuning = ModBackgroundTuning(
            speed = factor(background.speed),
            reactivity = factor(background.reactivity),
            saturation = offset(background.saturation),
            brightness = offset(background.brightness),
            colors = background.colors.orEmpty().mapNotNull(ModColors::parse).take(MAX_COLORS)
        )

        private fun factor(value: Float?): Float = (value ?: 1f).coerceIn(0f, MAX_FACTOR)

        private fun offset(value: Float?): Float = (value ?: 0f).coerceIn(-MAX_OFFSET, MAX_OFFSET)
    }
}

@Composable
internal fun currentModBackgroundTuning(): ModBackgroundTuning {
    val background = LocalModVisuals.current?.appearance?.background?.background ?: return ModBackgroundTuning.None
    return remember(background) { ModBackgroundTuning.of(background) }
}
