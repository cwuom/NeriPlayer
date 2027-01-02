package moe.ouom.neriplayer.core.player.spatial

import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import java.io.IOException
import java.util.function.BooleanSupplier

/** 边喂原曲边算，整首喂完再定摆法 */
internal interface SpatialMapBuilder : AutoCloseable {
    fun push(left: FloatArray, right: FloatArray, frames: Int)

    /** 一点声音都没有，或者 [mayContinue] 中途返回假时为空 */
    fun finish(mayContinue: () -> Boolean): ByteArray?
}

/** 把解码出的声音交给 [map]；每凑够几秒就算掉，不留声音，也不落盘 */
internal class SpatialAnalysis(private val map: SpatialMapBuilder, private val mayContinue: () -> Boolean) : PcmConsumer<ByteArray?>, AutoCloseable {
    override fun push(mid: FloatArray, side: FloatArray, count: Int) {
        for (frame in 0 until count) {
            val middle = mid[frame]
            mid[frame] = middle + side[frame]
            side[frame] = middle - side[frame]
        }
        map.push(mid, side, count)
    }

    override fun finish(): ByteArray? = map.finish(mayContinue)

    override fun close() = map.close()
}

/** 核心库里的分析。[network] 认出六种乐器各占多少，用 [lanes] 个线程算；关掉时等正在算的那一段做完 */
internal class NativeSpatialMapBuilder(sampleRate: Int, network: ByteArray, lanes: Int) : SpatialMapBuilder {
    private var handle = if (SpatialNativeBridge.available) SpatialNativeBridge.nativeAnalysisCreate(sampleRate, network, lanes) else 0L

    init {
        if (handle == 0L) throw IOException("spatial analysis is unavailable at $sampleRate Hz")
    }

    @Synchronized
    override fun push(left: FloatArray, right: FloatArray, frames: Int) {
        if (!SpatialNativeBridge.nativeAnalysisPush(handle, left, right, frames)) throw IOException("spatial analysis failed")
    }

    @Synchronized
    override fun finish(mayContinue: () -> Boolean): ByteArray? = SpatialNativeBridge.nativeAnalysisFinish(handle, BooleanSupplier(mayContinue))

    @Synchronized
    override fun close() {
        SpatialNativeBridge.nativeAnalysisRelease(handle)
        handle = 0L
    }
}
