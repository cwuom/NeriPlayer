package moe.ouom.neriplayer.core.player.audio.loudness

import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import moe.ouom.neriplayer.core.player.audio.output.sinkConfig
import moe.ouom.neriplayer.core.player.audio.processing.LoudnessMeasurement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class ReplayGainTagAudioSinkTest {
    @Test
    fun `configure hands the track gain tag over before the delegate is configured`() {
        val delegate = mock(AudioSink::class.java)
        val offered = mutableListOf<LoudnessMeasurement?>()
        val sink = ReplayGainTagAudioSink(delegate) { offered += it }
        val tagged = pcmFormat(Metadata(VorbisComment("REPLAYGAIN_TRACK_GAIN", "-3 dB")))

        sink.configure(sinkConfig(tagged))
        sink.configure(sinkConfig(pcmFormat(null)))

        assertEquals(2, offered.size)
        assertNotNull(offered[0])
        assertNull(offered[1])
        verify(delegate).configure(sinkConfig(tagged))
    }

    private fun pcmFormat(metadata: Metadata?): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setSampleRate(48_000)
        .setChannelCount(2)
        .setMetadata(metadata)
        .build()
}
