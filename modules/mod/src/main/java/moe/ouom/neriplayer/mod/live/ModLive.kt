package moe.ouom.neriplayer.mod.live

import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.manifest.ModLiveSpec

/** 正在播放的声音，由宿主实现。没有人听时不能有任何开销 */
interface ModLive {
    /** 现在听不听得到，听不到是为什么。[background] 为真的退到后台也听 */
    fun state(background: Boolean): ModLiveState

    /**
     * 一直运行到被取消，听不到的时候安静地等着
     *
     * [onFrame] 返回以后才能给下一帧，处理得慢的只会少收到几帧
     */
    suspend fun listen(spec: ModLiveSpec, onFrame: suspend (ModLiveFrame) -> Unit)

    object None : ModLive {
        override fun state(background: Boolean) = ModLiveState.Unsupported
        override suspend fun listen(spec: ModLiveSpec, onFrame: suspend (ModLiveFrame) -> Unit) = Unit
    }
}

/** [reason] 是交给模组的名字，听得到时为空 */
enum class ModLiveState(val reason: String?) {
    Live(null), Paused("paused"), Background("background"), Casting("casting"), Unsupported("unsupported"),

    /** 听的函数一直出错，应用不再送了 */
    Failed("failed")
}

/** 正在响的这一刻。除了波形是 -1 到 1，其余都是 0 到 1；数组只在这一次回调里有效 */
class ModLiveFrame(
    val positionMs: Long, val bands: FloatArray, val low: Float, val mid: Float, val high: Float,
    val rms: Float, val peak: Float, val beat: Float, val waveform: FloatArray = FloatArray(0)
) {
    /** 每秒要送几十次，只留两三位小数 */
    internal fun toJson(): JsonObject = buildJsonObject {
        put("positionMs", positionMs)
        put("bands", numbers(bands))
        put("low", short(low))
        put("mid", short(mid))
        put("high", short(high))
        put("rms", JsonPrimitive((rms * 1_000).roundToInt() / 1_000f))
        put("peak", JsonPrimitive((peak * 1_000).roundToInt() / 1_000f))
        put("beat", short(beat))
        if (waveform.isNotEmpty()) put("waveform", numbers(waveform))
    }

    private fun numbers(values: FloatArray) = JsonArray(values.map(::short))

    private fun short(value: Float): JsonPrimitive {
        val hundredths = (value * 100).roundToInt()
        return if (hundredths % 100 == 0) JsonPrimitive(hundredths / 100) else JsonPrimitive(hundredths / 100f)
    }
}
