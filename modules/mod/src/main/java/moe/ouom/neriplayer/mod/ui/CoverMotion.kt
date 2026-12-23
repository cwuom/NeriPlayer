package moe.ouom.neriplayer.mod.ui

import kotlin.math.abs
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.manifest.ModCoverPose

/** 两张封面叠在一起时哪张在上面 */
enum class CoverTop(val id: String) {
    /** 离中间近的 */
    Near("near"),

    /** 靠前的那首 */
    Previous("previous"),

    /** 靠后的那首 */
    Next("next")
}

/** 一张封面这一刻的样子。每张封面留着自己的一份反复写，画每一帧都不用新建对象 */
class CoverPose {
    var x = 0f
    var y = 0f
    var scale = 1f
    var rotate = 0f
    var rotateX = 0f
    var rotateY = 0f
    var alpha = 1f
    var pivotX = 0.5f
    var pivotY = 0.5f
}

/**
 * 换歌时封面怎样过渡
 *
 * 位置以张为单位：0 是停着的样子，1 是后一首，-1 是前一首。切歌就是所有封面一起平移一张，每张按自己的位置查表。
 * 表里的几个点之间用保持单调的三次曲线连起来：匀速的地方仍是匀速，封面跟得住手指；拐弯的地方是圆的，看不出折角
 */
class CoverMotion(spec: ModCoverMotion) {
    val always: Boolean = spec.always
    val stiffness: Float = usable(spec.stiffness)?.coerceIn(40f, 2_000f) ?: STIFFNESS
    val damping: Float = usable(spec.damping)?.coerceIn(0.3f, 2f) ?: DAMPING
    val top: CoverTop

    private val points: List<ModCoverPose>
    private val places: FloatArray
    private val x: FloatArray
    private val y: FloatArray
    private val scale: FloatArray
    private val rotate: FloatArray
    private val rotateX: FloatArray
    private val rotateY: FloatArray
    private val alpha: FloatArray

    init {
        val style = CoverStyle.entries.firstOrNull { it.id == spec.style } ?: CoverStyle.Slide
        val own = spec.poses.filter(::isUsable).take(MAX_POSES)
        points = arranged(own.ifEmpty { style.poses })
        top = CoverTop.entries.firstOrNull { it.id == spec.top } ?: if (own.isEmpty()) style.top else CoverTop.Near
        places = FloatArray(points.size) { points[it].at }
        x = track(ModCoverPose::x)
        y = track(ModCoverPose::y)
        scale = track(ModCoverPose::scale)
        rotate = track(ModCoverPose::rotate)
        rotateX = track(ModCoverPose::rotateX)
        rotateY = track(ModCoverPose::rotateY)
        alpha = track(ModCoverPose::alpha)
    }

    /** 手指拖过封面边长的这么多倍，正好换一张。封面在原地翻转、淡出的样式里没有横向位移，就按一个边长算 */
    val span: Float = CoverPose().let { pose ->
        pose(1f, pose)
        val right = pose.x
        pose(-1f, pose)
        ((right - pose.x) / 2f).takeIf { it >= MIN_SPAN } ?: 1f
    }

    /** 离中间 [at] 张远时的样子，写进 [into] */
    fun pose(at: Float, into: CoverPose) {
        val first = places.first()
        val last = places.last()
        val inside = at.coerceIn(first, last)
        val index = segment(inside)
        val width = places[index + 1] - places[index]
        val progress = (inside - places[index]) / width
        // 表外面的封面照原来的方向继续走，同时淡出
        val beyond = at - inside
        into.x = value(x, index, width, progress) + beyond * edgeSlope(x, beyond)
        into.y = value(y, index, width, progress) + beyond * edgeSlope(y, beyond)
        into.scale = value(scale, index, width, progress)
        into.rotate = value(rotate, index, width, progress)
        into.rotateX = value(rotateX, index, width, progress)
        into.rotateY = value(rotateY, index, width, progress)
        into.alpha = (value(alpha, index, width, progress) * (1f - abs(beyond) / BEYOND)).coerceIn(0f, 1f)
        // 转轴不能渐变，不然封面会漂。离中间远的那个点说了算，经过 0 时没有旋转，换过去看不出来
        val pivot = points[if (inside > 0f) index + 1 else index]
        into.pivotX = pivot.pivotX
        into.pivotY = pivot.pivotY
    }

    private fun segment(at: Float): Int {
        var index = 0
        while (index < places.size - 2 && at > places[index + 1]) index++
        return index
    }

    private fun edgeSlope(track: FloatArray, beyond: Float): Float = when {
        beyond == 0f -> 0f
        beyond > 0f -> track[track.size - 1]
        else -> track[places.size]
    }

    /** 前一半是各个点的值，后一半是那里的斜率 */
    private fun track(read: (ModCoverPose) -> Float): FloatArray {
        val count = points.size
        val track = FloatArray(count * 2)
        points.forEachIndexed { index, pose -> track[index] = read(pose) }
        val rises = FloatArray(count - 1) { (track[it + 1] - track[it]) / (places[it + 1] - places[it]) }
        for (index in 0 until count) {
            track[count + index] = when (index) {
                0 -> rises.first()
                count - 1 -> rises.last()
                else -> slope(rises[index - 1], rises[index], places[index] - places[index - 1], places[index + 1] - places[index])
            }
        }
        return track
    }

    private fun value(track: FloatArray, index: Int, width: Float, t: Float): Float {
        val count = places.size
        val from = track[index]
        val to = track[index + 1]
        val leaving = track[count + index] * width
        val arriving = track[count + index + 1] * width
        val rest = 1f - t
        return rest * rest * ((1f + 2f * t) * from + t * leaving) + t * t * ((1f + 2f * rest) * to - rest * arriving)
    }

    companion object {
        const val STIFFNESS = 380f
        const val DAMPING = 0.88f
        const val MAX_POSES = 16
        private const val MIN_SPAN = 0.4f

        /** 离开表的边缘半张以后就看不见了 */
        private const val BEYOND = 0.5f

        /** 两边方向相反或者有一边是平的，这个点就是平的；否则取按距离加权的调和平均，曲线不会冲过头 */
        private fun slope(before: Float, after: Float, left: Float, right: Float): Float {
            if (before * after <= 0f) return 0f
            val near = 2f * right + left
            val far = right + 2f * left
            return (near + far) / (near / before + far / after)
        }

        private fun usable(value: Float?): Float? = value?.takeIf(Float::isFinite)

        private fun isUsable(pose: ModCoverPose): Boolean = pose.at != 0f && abs(pose.at) <= 2f && with(pose) {
            listOf(x, y, scale, rotate, rotateX, rotateY, alpha, pivotX, pivotY).all(Float::isFinite)
        }

        /** 只写了一边时另一边是它的镜像。中间永远是停着的样子 */
        private fun arranged(poses: List<ModCoverPose>): List<ModCoverPose> {
            val (left, right) = poses.partition { it.at < 0f }
            return (left.ifEmpty { right.map(::mirrored) } + ModCoverPose(0f) + right.ifEmpty { left.map(::mirrored) })
                .distinctBy(ModCoverPose::at).sortedBy(ModCoverPose::at)
        }

        private fun mirrored(pose: ModCoverPose): ModCoverPose = pose.copy(
            at = -pose.at, x = -pose.x, rotate = -pose.rotate, rotateY = -pose.rotateY, pivotX = 1f - pose.pivotX
        )
    }
}
