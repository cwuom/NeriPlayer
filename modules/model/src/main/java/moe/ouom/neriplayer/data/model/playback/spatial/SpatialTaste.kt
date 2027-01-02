package moe.ouom.neriplayer.data.model.playback.spatial

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 强弱和左右平衡最多调这么多分贝，再大的话认错乐器的地方就听得出来 */
const val SPATIAL_STRENGTH_DB = 6f
const val SPATIAL_DEPTH_MAX = 2f

/** 头最多比普通大小大或者小几成 */
const val SPATIAL_HEAD_APART = 0.15f

/** 乐器怎么摆：自动时按歌选，另外两种所有歌都一样。数值交给核心库，次序不能变 */
@Serializable
enum class SpatialWay { AUTO, PLACED, PLAIN }

/** 每个人自己调的空间音频；[calibrate] 开着时，强弱在每首歌校准过的基础上加减 */
@Serializable
data class SpatialTaste(
    val way: SpatialWay = SpatialWay.PLACED,
    val calibrate: Boolean = true,
    /** 人声比伴奏再大多少，总响度不变 */
    val voice: Float = 0f,
    val drums: Float = 0f,
    val bass: Float = 0f,
    val others: Float = 0f,
    val low: Float = 0f,
    val high: Float = 0f,
    /** 1 是全在正中，0 是照原曲的左右 */
    val centre: Float = 1f,
    /** 乐器往身后放多少，1 是按歌算的 */
    val behind: Float = 1f,
    /** 鼓有几成在身后 */
    val drumsBehind: Float = 0f,
    /** 挤在中间的鼓和乐器散开多少，1 是按歌算的 */
    val open: Float = 1f,
    /** 抵消系统渲染带来的音色变化，按耳机校准的结果补；没校准过时不起作用 */
    @SerialName("correction")
    val tone: Float = 1f,
    /** 右边比左边大多少分贝 */
    val balance: Float = 0f,
    /** 房间感，只在由应用渲染时有 */
    val room: Float = 1f,
    /** 头是普通大小的几倍，越大两侧的声音越靠外；只在由应用渲染时起作用 */
    val head: Float = 1f
) {
    fun normalized(): SpatialTaste = copy(
        voice = voice.strength(), drums = drums.strength(), bass = bass.strength(), others = others.strength(),
        low = low.strength(), high = high.strength(), balance = balance.strength(),
        centre = centre.within(1f, fallback = 1f),
        behind = behind.within(SPATIAL_DEPTH_MAX, fallback = 1f),
        drumsBehind = drumsBehind.within(1f, fallback = 0f),
        open = open.within(SPATIAL_DEPTH_MAX, fallback = 1f),
        tone = tone.within(1f, fallback = 1f),
        room = room.within(SPATIAL_DEPTH_MAX, fallback = 1f),
        head = if (head.isNaN()) 1f else head.coerceIn(1 - SPATIAL_HEAD_APART, 1 + SPATIAL_HEAD_APART)
    )

    private fun Float.strength(): Float = if (isNaN()) 0f else coerceIn(-SPATIAL_STRENGTH_DB, SPATIAL_STRENGTH_DB)

    private fun Float.within(most: Float, fallback: Float): Float = if (isNaN()) fallback else coerceIn(0f, most)
}
