package moe.ouom.neriplayer.platform.recognition.clip

/**
 * 一段用来识别的单声道声音，采样值在 -1 到 1 之间。
 *
 * 保留录下来时的采样率：各家指纹要的采样率不一样，由来源自己换算。
 */
class RecognitionClip(val samples: FloatArray, val sampleRate: Int) {
    init {
        require(sampleRate > 0) { "Sample rate must be positive: $sampleRate" }
    }

    val seconds: Double get() = samples.size.toDouble() / sampleRate

    /** 从 [fromSeconds] 起截出最多 [lengthSeconds] 秒，超出末尾的部分不补静音 */
    fun slice(fromSeconds: Double, lengthSeconds: Double): RecognitionClip {
        val from = (fromSeconds * sampleRate).toInt().coerceIn(0, samples.size)
        val to = (from + lengthSeconds * sampleRate).toInt().coerceIn(from, samples.size)
        return RecognitionClip(samples.copyOfRange(from, to), sampleRate)
    }

    fun resampledTo(rate: Int): FloatArray =
        if (rate == sampleRate) samples else ClipResampler(sampleRate, rate).resample(samples)
}
