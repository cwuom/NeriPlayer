package moe.ouom.neriplayer.platform.recognition.fingerprint

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.DeflaterOutputStream
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto

/** 指纹只看这个采样率的单声道声音 */
internal const val FINGERPRINT_RATE = 8_000

private const val VERSION = "hyai_1.2.0_client_1.0.0"
private const val HEADER_BYTES = 79
private const val PEAK_BYTES = 12

/** 写死在网易云公开网页组件里的常量，只用来打包指纹，不是用户密钥 */
private const val PACKING_KEY = "4B97221F27F02907"

/**
 * 算出网易云听歌识曲接口认得的指纹。
 *
 * 只上传谱峰的位置和强弱，录音本身不离开设备，也没法从指纹还原出声音。
 * 算法参照 GPL-3.0 项目 NeteaseCloudMusic-Audio-Recognize-Reverse 重新实现。
 */
internal object NeteaseFingerprint {

    fun of(samples: FloatArray): ByteArray = seal(describe(findSpectrumPeaks(samples), samples.size))

    internal fun describe(peaks: List<SpectrumPeak>, sampleCount: Int): ByteArray {
        val version = VERSION.toByteArray(Charsets.US_ASCII)
        val buffer = ByteBuffer.allocate(HEADER_BYTES + peaks.size * PEAK_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(version.size).put(version)
        buffer.putInt(0).putFloat(0f)
        buffer.putFloat(sampleCount.toFloat() / FINGERPRINT_RATE)
        buffer.put("FPVER".toByteArray(Charsets.US_ASCII)).putInt(version.size).put(version)
        buffer.put("Peak".toByteArray(Charsets.US_ASCII)).putInt(peaks.size)
        peaks.forEach { buffer.putInt(it.bin).putInt(it.frame).putFloat(it.level) }
        return buffer.array()
    }

    private fun seal(plain: ByteArray): ByteArray {
        val packed = ByteArrayOutputStream()
        DeflaterOutputStream(packed).use { it.write(plain) }
        return NeteaseCrypto.encryptEcb(packed.toByteArray(), PACKING_KEY)
    }
}
