package moe.ouom.neriplayer.core.player.engine

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegPreferredMediaCodecSelectorTest {

    @Test
    fun `FFmpeg preferred lossless formats do not query platform decoders`() {
        val delegate = RecordingMediaCodecSelector()
        val selector = FfmpegPreferredMediaCodecSelector(
            delegate = delegate,
            ffmpegPreferredMimeTypes = FFMPEG_PREFERRED_AUDIO_MIME_TYPES.toSet()
        )

        assertTrue(selector.getDecoderInfos(MimeTypes.AUDIO_FLAC, false, false).isEmpty())
        assertTrue(selector.getDecoderInfos(MimeTypes.AUDIO_ALAC, false, false).isEmpty())
        assertTrue(selector.getDecoderInfos("AUDIO/ALAC", false, false).isEmpty())
        assertTrue(delegate.requests.isEmpty())
    }

    @Test
    fun `format without FFmpeg support delegates to platform decoder`() {
        val delegate = RecordingMediaCodecSelector()
        val selector = FfmpegPreferredMediaCodecSelector(
            delegate = delegate,
            ffmpegPreferredMimeTypes = setOf(MimeTypes.AUDIO_FLAC)
        )

        selector.getDecoderInfos(MimeTypes.AUDIO_ALAC, true, true)

        assertEquals(
            listOf(DecoderRequest(MimeTypes.AUDIO_ALAC, true, true)),
            delegate.requests
        )
    }

    @Test
    fun `lossy formats retain the platform decoder selection`() {
        val delegate = RecordingMediaCodecSelector()
        val selector = FfmpegPreferredMediaCodecSelector(
            delegate = delegate,
            ffmpegPreferredMimeTypes = FFMPEG_PREFERRED_AUDIO_MIME_TYPES.toSet()
        )

        selector.getDecoderInfos(MimeTypes.AUDIO_MPEG, false, true)
        selector.getDecoderInfos(MimeTypes.AUDIO_AAC, false, false)

        assertEquals(
            listOf(
                DecoderRequest(MimeTypes.AUDIO_MPEG, false, true),
                DecoderRequest(MimeTypes.AUDIO_AAC, false, false)
            ),
            delegate.requests
        )
    }

    @Test
    fun `compatible playback sends lossy formats to FFmpeg only while it is on`() {
        var compatible = true
        val delegate = RecordingMediaCodecSelector()
        val selector = FfmpegPreferredMediaCodecSelector(
            delegate = delegate,
            ffmpegPreferredMimeTypes = FFMPEG_PREFERRED_AUDIO_MIME_TYPES.toSet(),
            compatibleMimeTypes = COMPATIBLE_PLAYBACK_MIME_TYPES.toSet(),
            compatiblePlayback = { compatible }
        )

        for (mimeType in COMPATIBLE_PLAYBACK_MIME_TYPES) {
            assertTrue(selector.getDecoderInfos(mimeType, false, false).isEmpty())
        }
        assertTrue(delegate.requests.isEmpty())

        selector.getDecoderInfos(MimeTypes.AUDIO_E_AC3_JOC, false, false)
        compatible = false
        COMPATIBLE_PLAYBACK_MIME_TYPES.forEach { selector.getDecoderInfos(it, false, false) }

        assertEquals(
            listOf(MimeTypes.AUDIO_E_AC3_JOC) + COMPATIBLE_PLAYBACK_MIME_TYPES,
            delegate.requests.map { it.mimeType }
        )
    }

    @Test
    fun `an AAC variant FFmpeg cannot decode stays with the platform decoder`() {
        val selector = FfmpegPreferredMediaCodecSelector(
            delegate = RecordingMediaCodecSelector(),
            ffmpegPreferredMimeTypes = emptySet(),
            compatibleMimeTypes = COMPATIBLE_PLAYBACK_MIME_TYPES.toSet(),
            compatiblePlayback = { true }
        )
        fun aac(codecs: String?) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setCodecs(codecs).build()

        assertSame(MediaCodecSelector.DEFAULT, selector.forFormat(aac("mp4a.40.42")))
        for (codecs in listOf(null, "mp4a.40.2", "mp4a.40.5", "mp4a.40.29")) {
            assertSame(codecs, selector, selector.forFormat(aac(codecs)))
        }
    }

    @Test
    fun `formats the audio chip can play stay with the platform`() {
        val selector = FfmpegPreferredMediaCodecSelector(MediaCodecSelector.DEFAULT, emptySet())
        val mp3 = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_MPEG).build()

        assertSame(MediaCodecSelector.DEFAULT, selector.forFormat(mp3) { it === mp3 })
        assertSame(selector, selector.forFormat(mp3) { false })
    }

    @Test
    fun `only common lossy formats can move to the app`() {
        fun format(mime: String, codecs: String? = null) =
            Format.Builder().setSampleMimeType(mime).setCodecs(codecs).build()

        val lossy = listOf(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_VORBIS)
        assertTrue(lossy.all { format(it).canDecodeInApp() })
        assertFalse(format(MimeTypes.AUDIO_AAC, "mp4a.40.42").canDecodeInApp())
        assertFalse(format(MimeTypes.AUDIO_E_AC3_JOC).canDecodeInApp())
    }
}

private class RecordingMediaCodecSelector : MediaCodecSelector {
    val requests = mutableListOf<DecoderRequest>()

    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean
    ): List<MediaCodecInfo> {
        requests += DecoderRequest(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder
        )
        return emptyList()
    }
}

private data class DecoderRequest(
    val mimeType: String,
    val requiresSecureDecoder: Boolean,
    val requiresTunnelingDecoder: Boolean
)
