@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.audio.output

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.upstream.BandwidthMeter
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class OffloadTrackSelectorTest {
    private var route = AudioOutputRoute.WIRED
    private val sink = mock(AudioSink::class.java)
    private val aac = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC)
        .setSampleRate(44_100).setChannelCount(2).build()
    private val mp3 = aac.buildUpon().setSampleMimeType(MimeTypes.AUDIO_MPEG).build()

    @Test
    fun anExistingSelectionLeavesAndRegainsOffloadWithoutAnyCapabilityOrDspChange() {
        for ((model, format) in listOf("V2505A" to aac, "V1838A" to mp3)) {
            checkRoutes(model, format) { selector, _, modes ->
                selector.onRouteChanged(AudioEffectsOutput(AudioOutputRoute.SPEAKER))
                selector.onRouteChanged(AudioEffectsOutput(AudioOutputRoute.SPEAKER))
                selector.onRouteChanged(AudioEffectsOutput(AudioOutputRoute.WIRED))
                assertEquals(listOf(true, false, true), modes)
            }
        }
    }

    @Test
    fun theOtherCodecKeepsOffloadWhenOnlyAacIsExcluded() {
        checkRoutes("V2505A", mp3) { selector, _, modes ->
            selector.onRouteChanged(AudioEffectsOutput(AudioOutputRoute.SPEAKER))
            assertEquals(listOf(true, true), modes)
        }
    }

    @Test
    fun aPreviousWriteFailureFollowsItsOutputWithoutAPlaybackRestart() {
        checkRoutes("other", aac) { selector, offload, modes ->
            selector.onRouteChanged(AudioEffectsOutput(AudioOutputRoute.SPEAKER))
            assertEquals(listOf(true), modes)
            offload.disable(aac)
            selector.onRouteChanged(AudioEffectsOutput(AudioOutputRoute.WIRED))
            selector.onRouteChanged(AudioEffectsOutput(AudioOutputRoute.SPEAKER))
            assertEquals(listOf(true, true, false), modes)
        }
    }

    @Test
    fun changingTheDecoderChoiceSelectsAgainEvenWhenNothingElseChanged() {
        checkRoutes("other", aac) { selector, _, modes ->
            selector.onDecoderChoiceChanged()
            assertEquals(listOf(true, true), modes)
        }
    }

    private fun checkRoutes(
        model: String,
        format: Format,
        exercise: (OffloadTrackSelector, SystemAudioOffload, List<Boolean>) -> Unit
    ) {
        route = AudioOutputRoute.WIRED
        val policy = SystemAudioOffload({ false }, { route }, 34, model)
        val selector = OffloadTrackSelector(RuntimeEnvironment.getApplication(), policy) { route = it.route }
        val renderer = mock(RendererCapabilities::class.java)
        val support = AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
        `when`(sink.getFormatOffloadSupport(format)).thenReturn(support)
        `when`(renderer.name).thenReturn("audio")
        `when`(renderer.trackType).thenReturn(C.TRACK_TYPE_AUDIO)
        `when`(renderer.supportsFormat(format)).thenAnswer {
            RendererCapabilities.create(
                C.FORMAT_HANDLED,
                RendererCapabilities.ADAPTIVE_NOT_SEAMLESS,
                RendererCapabilities.TUNNELING_NOT_SUPPORTED,
                if (policy.supportFor(format, sink).isFormatSupported) {
                    RendererCapabilities.AUDIO_OFFLOAD_SUPPORTED
                } else {
                    RendererCapabilities.AUDIO_OFFLOAD_NOT_SUPPORTED
                }
            )
        }
        val modes = mutableListOf<Boolean>()
        fun select() {
            val result = selector.selectTracks(
                arrayOf(renderer), TrackGroupArray(TrackGroup(format)), MediaPeriodId("track"), Timeline.EMPTY
            )
            val configuration = requireNotNull(result.rendererConfigurations.single())
            modes += configuration.offloadModePreferred != AudioSink.OFFLOAD_MODE_DISABLED
        }
        try {
            val preferences = AudioOffloadPreferences.Builder()
                .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED).build()
            selector.setParameters(selector.buildUponParameters().setAudioOffloadPreferences(preferences))
            selector.init({ select() }, mock(BandwidthMeter::class.java))
            select()
            exercise(selector, policy, modes)
        } finally {
            selector.release()
        }
    }
}
