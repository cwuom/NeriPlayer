package moe.ouom.neriplayer.core.player.audio.loudness

import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.CommentFrame
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplayGainTagParserTest {
    @Test
    fun `id3 txxx track gain and peak are read case insensitively`() {
        val measurement = parse(
            TextInformationFrame("TXXX", "replaygain_track_gain", listOf("-6.50 dB")),
            TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_PEAK", listOf("0.988000"))
        )

        assertEquals(rmsForGain(-6.5f), measurement!!.rms, 0.0001f)
        assertEquals(0.988f, measurement.peak, 0.0001f)
    }

    @Test
    fun `vorbis comments and mp4 freeform tags are supported`() {
        val vorbis = parse(VorbisComment("REPLAYGAIN_TRACK_GAIN", "+3,20 dB"))
        val mp4 = parse(InternalFrame("com.apple.iTunes", "replaygain_track_gain", "-2.00 dB"))

        assertEquals(rmsForGain(3.2f), vorbis!!.rms, 0.0001f)
        assertEquals(0f, vorbis.peak, 0f)
        assertEquals(rmsForGain(-2f), mp4!!.rms, 0.0001f)
    }

    @Test
    fun `r128 gain is converted from the minus 23 lufs reference`() {
        val measurement = parse(VorbisComment("R128_TRACK_GAIN", "-1280"))

        assertEquals(rmsForGain(0f), measurement!!.rms, 0.0001f)
    }

    @Test
    fun `replay gain wins over r128 when both are present`() {
        val measurement = parse(
            VorbisComment("R128_TRACK_GAIN", "256"),
            VorbisComment("REPLAYGAIN_TRACK_GAIN", "-4 dB")
        )

        assertEquals(rmsForGain(-4f), measurement!!.rms, 0.0001f)
    }

    @Test
    fun `album gain unrelated frames and malformed values are ignored`() {
        assertNull(ReplayGainTagParser.parse(null))
        assertNull(parse(VorbisComment("REPLAYGAIN_ALBUM_GAIN", "-3 dB")))
        assertNull(parse(TextInformationFrame("TIT2", "replaygain_track_gain", listOf("-3 dB"))))
        assertNull(parse(VorbisComment("REPLAYGAIN_TRACK_GAIN", "loud")))
        assertNull(parse(VorbisComment("REPLAYGAIN_TRACK_GAIN", "-300 dB")))
        assertNull(parse(VorbisComment("R128_TRACK_GAIN", "1.5")))
        assertNull(parse(VorbisComment("R128_TRACK_GAIN", "99999")))
        assertNull(parse(TextInformationFrame("TXXX", null, listOf("-3 dB"))))
        assertNull(parse(CommentFrame("eng", "replaygain_track_gain", "-3 dB")))
    }

    @Test
    fun `malformed peak is dropped while the gain is kept`() {
        val measurement = parse(
            VorbisComment("REPLAYGAIN_TRACK_GAIN", "-1 dB"),
            VorbisComment("REPLAYGAIN_TRACK_PEAK", "40")
        )

        assertEquals(0f, measurement!!.peak, 0f)
    }

    private fun parse(vararg entries: Metadata.Entry) = ReplayGainTagParser.parse(Metadata(*entries))

    // 与 VolumeNormalizer.TARGET_RMS 一致 (-18 dBFS)
    private val TARGET_RMS = 0.12589254f

    private fun rmsForGain(gainDb: Float) = TARGET_RMS / 10f.pow(gainDb / 20f)
}
