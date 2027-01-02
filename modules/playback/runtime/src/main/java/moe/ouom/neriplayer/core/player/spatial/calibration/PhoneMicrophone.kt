package moe.ouom.neriplayer.core.player.spatial.calibration

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MicrophoneInfo
import android.view.Display
import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger

/** 正对着屏幕看，手机的哪一条边 */
enum class PhoneEdge { BOTTOM, LEFT, TOP, RIGHT }

/** 录音的麦克风在 [edge] 这条边上；[along] 是从左到右、从上到下到了几成 */
data class MicrophonePlace(val edge: PhoneEdge = PhoneEdge.BOTTOM, val along: Float = 0.5f) {
    companion object {
        /** 厂商填的坐标会有一点出入，屏幕外面还有边框 */
        private const val OUTSIDE = 0.02f

        /**
         * 从手机左下角量起，往右 [x] 米、往上 [y] 米；手机宽 [width]、高 [height]
         *
         * 不少手机没填，或者填了零、填成别的单位，那就说不准，返回空
         */
        fun of(x: Float, y: Float, width: Float, height: Float): MicrophonePlace? {
            if (x == 0f && y == 0f) return null
            if (x !in -OUTSIDE..width + OUTSIDE || y !in -OUTSIDE..height + OUTSIDE) return null
            val across = (x / width).coerceIn(0f, 1f)
            val down = (1 - y / height).coerceIn(0f, 1f)
            return listOf(
                y to MicrophonePlace(PhoneEdge.BOTTOM, across), height - y to MicrophonePlace(PhoneEdge.TOP, across),
                x to MicrophonePlace(PhoneEdge.LEFT, down), width - x to MicrophonePlace(PhoneEdge.RIGHT, down)
            ).minBy { it.first }.second
        }
    }
}

/** 手机自己的麦克风。有的手机还报一个朝后的，贴着边缘绕是找不到它的，所以放在最后 */
internal fun AudioManager.phoneMicrophone(): AudioDeviceInfo? =
    getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }.minByOrNull { if (it.address == "back") 1 else 0 }

/** 录音的麦克风在哪里，只用来画动画；手机没说就当作在底部 */
internal fun microphonePlace(context: Context): MicrophonePlace {
    val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val microphones = try {
        manager.microphones
    } catch (error: IOException) {
        NPLogger.w(TAG, "microphones are not described", error)
        return MicrophonePlace()
    }
    val (width, height) = context.phoneSize() ?: return MicrophonePlace()
    val used = manager.phoneMicrophone()?.id
    val place = microphones.firstOrNull { it.id == used }?.position?.takeIf { it != MicrophoneInfo.POSITION_UNKNOWN }?.let { MicrophonePlace.of(it.x, it.y, width, height) }
    NPLogger.i(TAG, "microphones ${microphones.joinToString { "${it.id}/${it.address} ${it.position.x},${it.position.y}" }}, recording with $used, phone $width x $height, shown at $place")
    return place ?: MicrophonePlace()
}

/** 屏幕竖着时有多宽多高，单位是米 */
private fun Context.phoneSize(): Pair<Float, Float>? {
    val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY) ?: return null
    val metrics = resources.displayMetrics
    if (metrics.xdpi <= 0 || metrics.ydpi <= 0) return null
    return display.mode.physicalWidth / metrics.xdpi * METRES_PER_INCH to display.mode.physicalHeight / metrics.ydpi * METRES_PER_INCH
}

private const val TAG = "HeadphoneCalibration"
private const val METRES_PER_INCH = 0.0254f
