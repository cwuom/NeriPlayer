@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.NoSampleRenderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.EmptySampleStream
import androidx.media3.exoplayer.source.MediaSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FfmpegInputRendererTest {
    private val input = FfmpegInput()
    private val renderer = FfmpegInputRenderer(object : NoSampleRenderer() {
        override fun getName() = "test"

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) = Unit
    }, input)
    private val period = MediaSource.MediaPeriodId("song")

    @Test
    fun `lossy songs are recognised when playback starts and between songs`() {
        assertFalse(input.lossy)

        renderer.enable(
            RendererConfiguration.DEFAULT, formats(MimeTypes.AUDIO_AAC), EmptySampleStream(), 0L, false, true, 0L, 0L, period
        )
        assertTrue(input.lossy)

        next(MimeTypes.AUDIO_FLAC)
        assertFalse(input.lossy)
        next(MimeTypes.AUDIO_MPEG)
        assertTrue(input.lossy)
    }

    private fun next(mime: String) = renderer.replaceStream(formats(mime), EmptySampleStream(), 0L, 0L, period)

    private fun formats(mime: String) = arrayOf(Format.Builder().setSampleMimeType(mime).build())
}
