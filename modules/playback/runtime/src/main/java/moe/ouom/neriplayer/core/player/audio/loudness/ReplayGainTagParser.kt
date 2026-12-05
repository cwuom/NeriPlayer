package moe.ouom.neriplayer.core.player.audio.loudness

import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import java.util.Locale
import kotlin.math.abs
import moe.ouom.neriplayer.core.player.audio.processing.LoudnessMeasurement

/**
 * 从容器元数据读取曲目级响度标签:
 * ID3 TXXX (MP3), Vorbis Comment (FLAC / Ogg / Opus), iTunes 自定义条目 (MP4)
 * 只取 track gain, 逐曲均衡不使用 album gain
 */
@UnstableApi
object ReplayGainTagParser {
    private const val TRACK_GAIN = "replaygain_track_gain"
    private const val TRACK_PEAK = "replaygain_track_peak"
    private const val R128_TRACK_GAIN = "r128_track_gain"

    // R128 以 -23 LUFS 为参考, ReplayGain 2.0 以 -18 LUFS 为参考
    private const val R128_TO_REPLAY_GAIN_OFFSET_DB = 5f
    private const val R128_Q78_SCALE = 256f
    private const val MAX_ABS_GAIN_DB = 60f
    private const val MAX_PEAK = 10f
    private val leadingNumber = Regex("""^\s*([+-]?\d+(?:[.,]\d+)?)""")

    fun parse(metadata: Metadata?): LoudnessMeasurement? {
        if (metadata == null) return null
        val tags = HashMap<String, String?>()
        for (index in 0 until metadata.length()) {
            val (key, value) = metadata.get(index).tagOrNull() ?: continue
            tags.putIfAbsent(key.lowercase(Locale.ROOT), value)
        }
        val gainDb = parseGainDb(tags[TRACK_GAIN]) ?: parseR128GainDb(tags[R128_TRACK_GAIN]) ?: return null
        return LoudnessMeasurement.fromReplayGain(gainDb, parsePeak(tags[TRACK_PEAK]))
    }

    private fun Metadata.Entry.tagOrNull(): Pair<String, String?>? = when (this) {
        is TextInformationFrame -> description?.takeIf { id == "TXXX" }?.let { it to values.firstOrNull() }
        is VorbisComment -> key to value
        is InternalFrame -> description to text
        else -> null
    }

    internal fun parseGainDb(value: String?): Float? =
        parseLeadingNumber(value)?.takeIf { abs(it) <= MAX_ABS_GAIN_DB }

    private fun parsePeak(value: String?): Float? =
        parseLeadingNumber(value)?.takeIf { it > 0f && it <= MAX_PEAK }

    private fun parseLeadingNumber(value: String?): Float? {
        val match = value?.let(leadingNumber::find) ?: return null
        return match.groupValues[1].replace(',', '.').toFloatOrNull()
    }

    private fun parseR128GainDb(value: String?): Float? {
        val q78 = value?.trim()?.toIntOrNull() ?: return null
        return (q78 / R128_Q78_SCALE + R128_TO_REPLAY_GAIN_OFFSET_DB).takeIf { abs(it) <= MAX_ABS_GAIN_DB }
    }
}
