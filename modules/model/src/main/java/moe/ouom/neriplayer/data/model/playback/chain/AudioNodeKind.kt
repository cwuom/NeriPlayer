package moe.ouom.neriplayer.data.model.playback.chain

/** 一个参数能取的范围，超出的部分会被收回来 */
data class AudioNodeParam(
    val name: String,
    val min: Float,
    val max: Float,
    val default: Float,
    val unit: String = ""
)

/**
 * 效果链里能用的环节。顺序与 native 的 ChainNodeKind 一致，参数的顺序就是数组里的顺序，只能往后加
 *
 * 模组脚本、软件内的说明和 native 都以这张表为准
 */
enum class AudioNodeKind(
    val id: String,
    val params: List<AudioNodeParam>,
    val defaultMix: Float = 1f,
    /** 只有左右两路时才有意义，单声道里会被跳过 */
    val stereoOnly: Boolean = false
) {
    GAIN("gain", listOf(AudioNodeParam("gain", MUTE_DB, 12f, 0f, DB))),
    PEAK("peak", filter(frequency = 1_000f, q = 1f)),
    LOW_SHELF("lowshelf", filter(frequency = 100f)),
    HIGH_SHELF("highshelf", filter(frequency = 8_000f)),
    LOW_PASS("lowpass", filter(frequency = 12_000f).take(2)),
    HIGH_PASS("highpass", filter(frequency = 40f).take(2)),
    BAND_PASS("bandpass", filter(frequency = 1_000f).take(2)),
    NOTCH("notch", filter(frequency = 1_000f, q = 4f).take(2)),
    DELAY(
        "delay",
        listOf(
            AudioNodeParam("time", 1f, 1_000f, 250f, MS),
            AudioNodeParam("feedback", 0f, 0.9f, 0.3f),
            AudioNodeParam("tone", 200f, 20_000f, 8_000f, HZ),
            AudioNodeParam("pingpong", 0f, 1f, 0f)
        ),
        defaultMix = 0.3f
    ),
    CHORUS(
        "chorus",
        listOf(
            AudioNodeParam("rate", 0.02f, 10f, 0.8f, HZ),
            AudioNodeParam("depth", 0f, 10f, 3f, MS),
            AudioNodeParam("delay", 0.5f, 30f, 8f, MS),
            AudioNodeParam("feedback", 0f, 0.9f, 0f)
        ),
        defaultMix = 0.5f
    ),
    REVERB(
        "reverb",
        listOf(
            AudioNodeParam("decay", 0.1f, 10f, 1.5f, "s"),
            AudioNodeParam("size", 0f, 1f, 0.5f),
            AudioNodeParam("damping", 0f, 1f, 0.5f),
            AudioNodeParam("predelay", 0f, 200f, 10f, MS),
            AudioNodeParam("width", 0f, 1f, 1f)
        ),
        defaultMix = 0.25f
    ),
    COMPRESSOR(
        "compressor",
        listOf(
            AudioNodeParam("threshold", -60f, 0f, -24f, DB),
            AudioNodeParam("ratio", 1f, 20f, 3f),
            AudioNodeParam("attack", 0.1f, 200f, 10f, MS),
            AudioNodeParam("release", 5f, 2_000f, 150f, MS),
            AudioNodeParam("knee", 0f, 24f, 6f, DB),
            AudioNodeParam("makeup", 0f, 12f, 0f, DB)
        )
    ),
    LIMITER(
        "limiter",
        listOf(AudioNodeParam("ceiling", -24f, 0f, -1f, DB), AudioNodeParam("release", 5f, 1_000f, 80f, MS))
    ),
    SATURATION("saturation", listOf(AudioNodeParam("drive", 0f, 24f, 6f, DB))),
    TREMOLO(
        "tremolo",
        listOf(
            AudioNodeParam("rate", 0.05f, 20f, 4f, HZ),
            AudioNodeParam("depth", 0f, 1f, 0.5f),
            AudioNodeParam("spread", 0f, 1f, 0f)
        )
    ),
    WIDTH(
        "width",
        listOf(AudioNodeParam("width", 0f, 2f, 1f), AudioNodeParam("monoBelow", 0f, 300f, 0f, HZ)),
        stereoOnly = true
    ),
    BALANCE("balance", listOf(AudioNodeParam("position", -1f, 1f, 0f)), stereoOnly = true),
    PAN("pan", listOf(AudioNodeParam("position", -1f, 1f, 0f)), stereoOnly = true),
    CHANNELS(
        "channels",
        listOf(
            AudioNodeParam("ll", -1f, 1f, 1f),
            AudioNodeParam("lr", -1f, 1f, 0f),
            AudioNodeParam("rl", -1f, 1f, 0f),
            AudioNodeParam("rr", -1f, 1f, 1f)
        ),
        stereoOnly = true
    ),
    CROSSFEED("crossfeed", listOf(AudioNodeParam("amount", 0f, 1f, 0.3f)), stereoOnly = true);

    companion object {
        private val byId = entries.associateBy { it.id }

        fun of(id: String): AudioNodeKind? = byId[id]
    }
}

private const val DB = "dB"
private const val HZ = "Hz"
private const val MS = "ms"

/** 增益调到最低就是完全静音 */
private const val MUTE_DB = -60f

private fun filter(frequency: Float, q: Float = 0.707f) = listOf(
    AudioNodeParam("frequency", 10f, 22_000f, frequency, HZ),
    AudioNodeParam("q", 0.1f, 18f, q),
    AudioNodeParam("gain", -24f, 18f, 0f, DB)
)
