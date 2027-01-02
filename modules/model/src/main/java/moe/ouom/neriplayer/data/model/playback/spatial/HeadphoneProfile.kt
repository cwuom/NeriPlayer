package moe.ouom.neriplayer.data.model.playback.spatial

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** 和核心库分的频段一样多，每段 [HEADPHONE_PARTS] 个数 */
const val HEADPHONE_BANDS = 104
const val HEADPHONE_PARTS = 8

/** 画在屏幕上的曲线有几个点 */
const val HEADPHONE_CURVE = 48

/**
 * 一副耳机在这台手机上校准出来的结果。系统的空间音频装在手机里，所以换了手机也要重新校准
 *
 * [ears] 的含义见核心库的 measuredEars；没量到的低频全是 0
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class HeadphoneProfile(
    val phone: String,
    val headphones: String,
    val measuredAt: Long,
    val ears: List<Float>,
    /** 校正好以后复测出来的起伏；没复测过的是空的 */
    val checked: List<Float> = emptyList(),
    /** 校准以后又凭耳朵调了多少 */
    val tuned: EarTuning = EarTuning(),
    /** 导出的文件靠这一项认出来 */
    @EncodeDefault val format: String = FORMAT,
    @EncodeDefault val version: Int = VERSION
) {
    val valid: Boolean
        get() = known && tuned.valid && ears.complete(HEADPHONE_BANDS * HEADPHONE_PARTS) && (checked.isEmpty() || checked.complete(HEADPHONE_CURVE))

    private val known: Boolean get() = format == FORMAT && version == VERSION && phone.isNotBlank() && headphones.isNotBlank()

    private fun List<Float>.complete(count: Int): Boolean = size == count && all(Float::isFinite)

    companion object {
        const val FORMAT = "neriplayer-headphones"
        const val VERSION = 1
    }
}

object HeadphoneProfileCodec {
    /** 正常的不到 10 KB，再大就不是这种文件 */
    const val MOST_BYTES = 64 * 1_024

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(profile: HeadphoneProfile): String = json.encodeToString(HeadphoneProfile.serializer(), profile)

    /** 不是校准文件，或者内容不完整时为空 */
    fun decode(raw: String): HeadphoneProfile? = try {
        json.decodeFromString(HeadphoneProfile.serializer(), raw).takeIf(HeadphoneProfile::valid)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
