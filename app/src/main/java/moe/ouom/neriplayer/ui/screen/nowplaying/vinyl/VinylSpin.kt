package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import moe.ouom.neriplayer.ui.animation.uprightTurn

/** 每秒 18 度，二十秒一圈。真唱片快得多，但屏幕上那样转会晃眼 */
private const val FULL_SPEED = 18f

/** 起转用时不到一秒，停下来更快一些 */
private const val SPEED_UP = 22f
private const val SLOW_DOWN = 34f

/** 转得慢，一秒画六十次就看不出停顿。120 Hz 的屏幕隔一帧画一次，省一半的电 */
private const val FRAME_NANOS = 10_000_000L

/** 切到后台再回来时不会一下子转过一大截 */
private const val LONGEST_FRAME_SECONDS = 0.05f

/** 连着切歌时画面上最多同时有前后各三张正在滑出去，每一张都要记得停在哪里 */
private const val STOPPED_KEPT = 6

/** 唱片转到了哪里。离开播放页去看歌词时也留着，回来接着转 */
@Stable
internal class VinylSpin {
    /** 正在放的这张转到了多少度。只能在图层里读 */
    var angle by mutableFloatStateOf(0f)
        private set
    private var speed = 0f
    private var last = 0L
    private var song: String? = null

    /** 离开了中间的几张各自停在多少度，最近离开的排在最后 */
    private val stopped = LinkedHashMap<String, Float>()

    /** 换了歌就是另一张唱片，从头转起；刚离开中间的那张停在原来的角度滑出去，马上滑回来也还是那个角度 */
    fun turnTo(song: String?) {
        if (song == this.song) return
        val entering = stopped.remove(song) ?: 0f
        this.song?.let { stopped[it] = angle }
        if (stopped.size > STOPPED_KEPT) stopped.remove(stopped.keys.first())
        angle = entering
        this.song = song
    }

    /** 封面要飞去别处了，马上停住。转场中角度还在变的话，经过半圈时会突然朝另一边转 */
    fun halt() {
        speed = 0f
    }

    /** 旁边那张停在多少度 */
    fun angleBeside(song: String?): Float = stopped[song] ?: 0f

    /**
     * 封面飞走或者飞回来时，标签转过了多少度。[roll] 是它因为左右移动多转的
     *
     * 飞的时候唱片已经停住，只有 [roll] 还可能在变，所以先取近的那一边再加上它，飞到一半不会突然朝另一边转
     */
    fun flightTurn(roll: Float): Float = uprightTurn(angle) + roll

    /**
     * 一直转到被取消。[turning] 为 false 时慢慢停下来再返回
     *
     * 横屏切换歌词时有两页同时在画，同一帧只算一次，不会转快一倍
     */
    suspend fun run(turning: Boolean) {
        while (turning || speed > 0f) withInfiniteAnimationFrameNanos { now ->
            if (now - last >= FRAME_NANOS) {
                advance((now - last) / 1_000_000_000f, turning)
                last = now
            }
        }
    }

    fun advance(seconds: Float, turning: Boolean) {
        val time = seconds.coerceAtMost(LONGEST_FRAME_SECONDS)
        speed = if (turning) (speed + SPEED_UP * time).coerceAtMost(FULL_SPEED) else (speed - SLOW_DOWN * time).coerceAtLeast(0f)
        angle = (angle + speed * time) % 360f
    }
}
