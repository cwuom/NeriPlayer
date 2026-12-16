package moe.ouom.neriplayer.ui.component.insight

import kotlin.math.pow
import moe.ouom.neriplayer.data.model.insight.MusicMood

/**
 * 情绪的起势：同一种情绪在进度条、统计与标签里共用同一种轮廓。
 *
 * 进度条不加任何记号，轨道自己在高潮处隆起；隆起的轮廓和律动由主情绪决定。
 *
 * @property rise 起势到顶占整段的比例（没有实测峰值时使用），越小越突然
 * @property crest 顶部的饱满程度，越大越像高原，越小越像山尖
 * @property height 隆起高度的倍率
 * @property ripple 播放到这里时，轨道起伏的幅度
 * @property cycles 每个动画周期起伏的次数，必须是整数才能首尾相接
 */
internal enum class SwellCharacter(
    val rise: Float,
    val crest: Float,
    val height: Float,
    val ripple: Float,
    val cycles: Int
) {
    /** 激昂：陡起，顶部饱满，起伏明显 */
    Surge(0.22f, 2.4f, 1.00f, 0.17f, 2),

    /** 明亮：匀称饱满，轻快 */
    Bloom(0.42f, 1.7f, 0.90f, 0.13f, 2),

    /** 舒缓：低而宽的山丘，缓慢呼吸 */
    Drift(0.50f, 1.2f, 0.70f, 0.10f, 1),

    /** 低回：先涌起再长长地退下去 */
    Ebb(0.28f, 1.0f, 0.84f, 0.09f, 1);

    /** 轮廓在 [position]（0..1）处的高度，[peak] 是最高点的位置。 */
    fun liftAt(position: Float, peak: Float = rise): Float {
        if (position <= 0f || position >= 1f) return 0f
        val slope = if (position < peak) position / peak else (1f - position) / (1f - peak)
        val eased = smoothStep(slope.coerceIn(0f, 1f))
        return (1f - (1f - eased).pow(crest)) * height
    }

    companion object {
        fun of(mood: MusicMood?): SwellCharacter = when (mood) {
            MusicMood.Energetic, MusicMood.Euphoric, MusicMood.Passionate,
            MusicMood.Confident, MusicMood.Tense -> Surge

            MusicMood.Calm, MusicMood.Relaxed, MusicMood.Healing, MusicMood.Dreamy -> Drift
            MusicMood.Sad, MusicMood.Lonely, MusicMood.Heartbroken,
            MusicMood.Melancholy, MusicMood.Longing -> Ebb

            MusicMood.Happy, MusicMood.Sweet, MusicMood.Romantic, null -> Bloom
        }
    }
}

internal fun smoothStep(value: Float): Float = value * value * (3f - 2f * value)
