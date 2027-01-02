package moe.ouom.neriplayer.core.player.spatial

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokePcmCodec
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokePcmFormat
import moe.ouom.neriplayer.core.player.karaoke.engine.MODEL_CHANNELS
import moe.ouom.neriplayer.core.player.karaoke.engine.ResampleKernel
import moe.ouom.neriplayer.core.player.karaoke.engine.VocalStreamAssembler
import moe.ouom.neriplayer.core.player.karaoke.engine.VocalStreamAssembler.Step
import moe.ouom.neriplayer.core.player.karaoke.engine.WindowDecimator
import moe.ouom.neriplayer.core.player.karaoke.engine.hopFramesFor
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 从一个窗口的立体声里取出人声 */
internal interface VocalWindows {
    val layout: KaraokeStftLayout

    fun separate(layout: KaraokeStftLayout, input: FloatArray, validFrames: Int, output: FloatArray)
}

/** 边喂原曲和人声边算摆法 */
internal interface SpatialMapBuilder : AutoCloseable {
    /** 两边都是立体声交错，从 [offset] 帧开始取 [frames] 帧 */
    fun push(mix: FloatArray, voice: FloatArray, offset: Int, frames: Int)

    /** 一点声音都没有时为空 */
    fun finish(): SpatialResult?
}

/** 窗口之间只重叠一点：这里只看人声在哪、有多响，不会真的放出来 */
private const val OVERLAP_PERCENT = 10

/**
 * 边解码边分离人声，同时算出这首歌的空间摆法
 *
 * 只留一个窗口（几秒）的声音，不落盘。采样率太高的先降下来，摆法按秒和赫兹记，和播放哪种音质无关
 */
@OptIn(UnstableApi::class)
internal class SpatialAnalysis(
    sampleRate: Int,
    private val vocals: VocalWindows,
    builder: (sampleRate: Int) -> SpatialMapBuilder
) : PcmConsumer<SpatialResult?>, AutoCloseable {
    private val format = KaraokePcmFormat.of(sampleRate, MODEL_CHANNELS, C.ENCODING_PCM_FLOAT)
        ?: throw IOException("Unsupported sample rate for separation: $sampleRate")
    private val ratio = format.modelRatio
    private val layout = vocals.layout.at(format.modelSampleRate)
    private val codec = KaraokePcmCodec(format)
    private val decimator = if (ratio == 1) null else WindowDecimator(ResampleKernel(ratio), codec)
    private val assembler = VocalStreamAssembler(layout.windowFrames, hopFramesFor(layout.windowFrames, OVERLAP_PERCENT), origin = 0L)

    /** 还没分离完的原曲，采样率没有降过 */
    private val held = ByteBuffer.allocate(layout.windowFrames * ratio * format.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
    private val mix = FloatArray(layout.windowFrames * MODEL_CHANNELS)
    private val voice = FloatArray(layout.windowFrames * MODEL_CHANNELS)
    private val map = builder(format.modelSampleRate)

    override fun push(mid: FloatArray, side: FloatArray, count: Int) {
        for (index in 0 until count) {
            held.putFloat(mid[index] + side[index])
            held.putFloat(mid[index] - side[index])
            if (!held.hasRemaining()) work(ended = false)
        }
    }

    override fun finish(): SpatialResult? {
        work(ended = true)
        return map.finish()
    }

    override fun close() = map.close()

    private fun work(ended: Boolean) {
        while (true) {
            val heldFrames = held.position() / format.frameBytes
            val available = assembler.frontier + if (ended) (heldFrames + ratio - 1) / ratio else heldFrames / ratio
            when (val step = assembler.next(available, ended)) {
                Step.Wait, Step.Done -> return
                // 上一个窗口的原曲还在 mix 里，剩下的就是它的末尾
                Step.FlushTail -> assembler.flushTail { data, offset, frames -> emitTail(data, offset, frames) }
                is Step.Run -> {
                    load(heldFrames)
                    vocals.separate(layout, mix, step.validFrames, voice)
                    assembler.stitch(voice, step) { data, offset, frames -> map.push(mix, data, offset, frames) }
                    drop(if (step.last) heldFrames else assembler.hopFrames * ratio)
                }
            }
        }
    }

    private fun emitTail(data: FloatArray, offset: Int, frames: Int) {
        val tail = mix.copyOfRange(assembler.hopFrames * MODEL_CHANNELS, (assembler.hopFrames + frames) * MODEL_CHANNELS)
        map.push(tail, data, offset, frames)
    }

    private fun load(heldFrames: Int) {
        if (decimator != null) {
            val valid = (heldFrames + ratio - 1) / ratio
            decimator.decimate(held, heldFrames, mix, valid)
            mix.fill(0f, valid * MODEL_CHANNELS)
            return
        }
        codec.decodeStereo(held, 0, heldFrames, mix, 0)
        mix.fill(0f, heldFrames * MODEL_CHANNELS)
    }

    private fun drop(frames: Int) {
        held.flip()
        held.position(frames * format.frameBytes)
        held.compact()
    }
}

/** 核心库里的分析 */
internal class NativeSpatialMapBuilder(sampleRate: Int) : SpatialMapBuilder {
    private var handle = if (SpatialNativeBridge.available) SpatialNativeBridge.nativeAnalysisCreate(sampleRate) else 0L

    init {
        if (handle == 0L) throw IOException("spatial analysis is unavailable")
    }

    override fun push(mix: FloatArray, voice: FloatArray, offset: Int, frames: Int) {
        if (!SpatialNativeBridge.nativeAnalysisPush(handle, mix, voice, offset, frames)) throw IOException("spatial analysis failed")
    }

    override fun finish(): SpatialResult? {
        val keeps = BooleanArray(1)
        val data = SpatialNativeBridge.nativeAnalysisFinish(handle, keeps) ?: return null
        return if (keeps[0]) SpatialResult.Map(data) else SpatialResult.KeepOriginal
    }

    override fun close() {
        SpatialNativeBridge.nativeAnalysisRelease(handle)
        handle = 0L
    }
}
