@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lifecycle.engine

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderStarvationFallbackTest {
    private val scope = CoroutineScope(SupervisorJob())
    private val engine = PlayerEngineHandles(mediaCacheMigrationScope = { scope })
    private var samples = 0
    private var decoderChoices = 0
    private var usbExclusive = false
    private var moment: PlaybackMoment? = null
    private var mainThreadBusy = false
    private val pending = mutableListOf<() -> Unit>()
    private val fallback = DecoderStarvationFallback(
        engine = engine,
        sampleThreadLoad = { samples++ },
        applyDecoderChoice = { decoderChoices++ },
        currentMoment = { moment },
        runAfterPositionUpdate = { if (mainThreadBusy) pending += it else it() },
        usbExclusive = { usbExclusive }
    )

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a starved platform decoder is replaced`() {
        start(aac)

        listOf(0L, 600L).forEach { underrun(it) }
        assertUnchanged()

        underrun(1_200L)
        assertTrue(engine.decoderStarvationFallbackActive)
        assertEquals(1, decoderChoices)
        assertEquals(3, samples)
    }

    /** 时间、进度和缓冲取自荣耀 X20 切到后台后的日志，从 11:20:32.220 的第一次断音算起 */
    @Test
    fun `the Honor X20 log switches after one second`() {
        start(aac)
        fun underrunAt(atMs: Long, positionMs: Long) = underrun(atMs, 252_772L - positionMs, positionMs)
        fun stateAt(atMs: Long, positionMs: Long, state: Int) =
            fallback.onPlaybackStateChanged(at(atMs, 252_772L - positionMs, positionMs), state)

        listOf(0L to 65_689L, 48L to 65_689L, 91L to 65_689L, 164L to 65_884L, 541L to 65_884L)
            .forEach { (atMs, positionMs) -> underrunAt(atMs, positionMs) }
        stateAt(546L, 65_991L, Player.STATE_BUFFERING)
        stateAt(749L, 65_991L, Player.STATE_READY)
        stateAt(1_001L, 66_362L, Player.STATE_BUFFERING)
        assertUnchanged()

        stateAt(1_073L, 66_362L, Player.STATE_READY)
        assertTrue(engine.decoderStarvationFallbackActive)
    }

    /** 恢复写入时才报告的欠载，和让播放器进缓冲的是同一次断音 */
    @Test
    fun `an underrun reported while buffering is not a second gap`() {
        start(aac)

        rebuffer(0L, 350L, reportedUnderrunMs = 330L)
        rebuffer(1_200L, 1_500L, positionMs = 900L)

        assertUnchanged()
    }

    @Test
    fun `rebuffering alone counts as well`() {
        start(aac)

        listOf(0L, 600L, 1_200L).forEach { rebuffer(it, it + 100L) }

        assertTrue(engine.decoderStarvationFallbackActive)
    }

    /** 主线程忙完才处理到的缓冲事件带着更早的位置，要等声音恢复后再比 */
    @Test
    fun `an old position delivered late is not judged`() {
        start(aac)
        underrun(0L, positionMs = 10_000L)
        underrun(400L, positionMs = 10_390L)

        fallback.onPlaybackStateChanged(at(1_200L, positionMs = 10_880L), Player.STATE_BUFFERING)
        assertUnchanged()
        fallback.onPlaybackStateChanged(at(1_201L, positionMs = 11_130L), Player.STATE_READY)
        assertUnchanged()
    }

    @Test
    fun `a slow network leaves the decoder alone`() {
        start(aac)

        repeat(6) { underrun(it * 600L, bufferedMs = 800L) }

        assertUnchanged()
        assertEquals(0, samples)
    }

    @Test
    fun `the bundled decoder has nothing to fall back to`() {
        start(aac, "ffmpeg8.0-aac")

        starve()

        assertUnchanged()
        assertEquals("还是要留下记录", 6, samples)
    }

    @Test
    fun `formats only the platform can decode stay there`() {
        for (format in listOf(format(MimeTypes.AUDIO_E_AC3_JOC), format(MimeTypes.AUDIO_AAC, "mp4a.40.42"))) {
            start(format)
            starve()
            assertUnchanged()
        }
    }

    @Test
    fun `system offload without a decoder is left alone`() {
        start(aac)
        fallback.onAudioDecoderReleased(at(0L), PLATFORM_DECODER)

        starve()

        assertUnchanged()
    }

    @Test
    fun `USB exclusive output keeps its decoder`() {
        usbExclusive = true
        start(aac)

        starve()

        assertUnchanged()
    }

    @Test
    fun `releasing the previous decoder late keeps the current one`() {
        start(aac)
        fallback.onAudioDecoderReleased(at(0L), "c2.android.mp3.decoder")

        starve()

        assertTrue(engine.decoderStarvationFallbackActive)
    }

    /** 换过以后又出现系统解码器，是刚关掉 USB 独占的歌还没重新选 */
    @Test
    fun `a song that was started for USB exclusive output can switch later`() {
        start(aac)
        starve()
        start(aac, "ffmpeg8.0-aac")
        assertEquals(1, decoderChoices)

        usbExclusive = true
        start(aac)
        starve()
        assertEquals(1, decoderChoices)

        usbExclusive = false
        starve()
        assertEquals(2, decoderChoices)
    }

    @Test
    fun `each decoder is asked to switch only once`() {
        start(aac)

        repeat(20) { underrun(it * 600L) }

        assertEquals(1, decoderChoices)
    }

    /** 主线程忙过一阵后连着送来两轮缓冲，前一轮带的还是旧位置 */
    @Test
    fun `several late rebuffers are judged by the latest position`() {
        start(aac)
        underrun(0L, positionMs = 10_000L)
        underrun(400L, positionMs = 10_390L)

        mainThreadBusy = true
        rebuffer(1_200L, 1_201L, positionMs = 10_880L)
        rebuffer(1_202L, 1_203L, positionMs = 11_130L)
        assertEquals("只确认一次", 1, pending.size)
        runPending()

        assertUnchanged()
    }

    @Test
    fun `a pause or a new rebuffer before the check calls the switch off`() {
        val interruptions = mapOf<String, () -> Unit>(
            "暂停" to { fallback.onPlayWhenReadyChanged(at(1_201L), false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) },
            "又在缓冲" to { moment = null },
            // 拖动后有三秒不计数，只能放在最后
            "拖动进度" to { seek(1_201L) },
        )
        for ((name, interrupt) in interruptions) {
            start(aac)
            mainThreadBusy = true
            listOf(0L, 600L, 1_200L).forEach { underrun(it) }
            interrupt()
            runPending()
            assertFalse(name, engine.decoderStarvationFallbackActive)
        }
    }

    /** 每一项都发生在两次断音之后，下一次断音不能和之前的合在一起算 */
    /** 播放器在确认途中被释放，确认就不会再回来 */
    @Test
    fun `a check that never comes back does not block the next song`() {
        start(aac)
        mainThreadBusy = true
        starve()
        pending.clear()
        mainThreadBusy = false
        assertUnchanged()

        start(aac)
        starve()

        assertTrue(engine.decoderStarvationFallbackActive)
    }

    @Test
    fun `gaps on both sides of an interruption are not added up`() {
        val interruptions = mapOf<String, () -> Unit>(
            "暂停" to { fallback.onPlayWhenReadyChanged(at(900L), false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) },
            "失去焦点" to {
                fallback.onPlaybackSuppressionReasonChanged(
                    at(900L), Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                )
            },
            "变速" to { fallback.onPlaybackParametersChanged(at(900L), PlaybackParameters(1.2f)) },
            "新的解码器" to { start(aac) },
            "停止" to { fallback.onPlaybackStateChanged(at(900L), Player.STATE_IDLE) },
        )
        for ((name, interrupt) in interruptions) {
            start(aac)
            underrun(0L)
            underrun(600L)
            interrupt()
            underrun(1_200L)
            assertFalse(name, engine.decoderStarvationFallbackActive)
        }
    }

    @Test
    fun `a new song, a seek or a new output gets time to settle`() {
        val interruptions = mapOf<String, (Long) -> Unit>(
            "新歌出声" to { fallback.onAudioTrackInitialized(at(it), trackConfig()) },
            "拖动进度" to { seek(it) },
            "换设备" to { fallback.onRouteChanged(AudioEffectsOutput(AudioOutputRoute.WIRED), it) },
        )
        var now = 0L
        for ((name, interrupt) in interruptions) {
            start(aac)
            interrupt(now)
            listOf(100L, 1_300L, 2_900L).forEach { underrun(now + it) }
            assertFalse(name, engine.decoderStarvationFallbackActive)
            assertEquals(name, 0, samples)
            now += 10_000L
        }
    }

    /** 每次恢复播放都会再报告一次当前设备 */
    @Test
    fun `hearing about the same output again does not restart the count`() {
        fallback.onRouteChanged(AudioEffectsOutput(AudioOutputRoute.SPEAKER), -10_000L)
        start(aac)

        listOf(0L, 600L, 1_200L).forEach {
            fallback.onRouteChanged(AudioEffectsOutput(AudioOutputRoute.SPEAKER), it)
            underrun(it)
        }

        assertTrue(engine.decoderStarvationFallbackActive)
    }

    @Test
    fun `progress is judged against the chosen speed`() {
        start(aac)
        fallback.onPlaybackParametersChanged(at(-1L), PlaybackParameters(0.5f))

        listOf(0L, 600L, 1_200L).forEach { underrun(it, positionMs = it / 2) }

        assertUnchanged()
    }

    /** 直播窗口前移时，窗口里的位置会往回退，声音其实一直在走 */
    @Test
    fun `a live window moving on is not lost progress`() {
        start(aac)

        listOf(0L to 0L, 600L to 0L, 1_200L to 2_000L).forEach { (atMs, windowMovedMs) ->
            fallback.onAudioUnderrun(atLive(atMs, 30_000L + atMs - windowMovedMs, windowMovedMs), 176_400, 1_000L, 40L)
        }

        assertUnchanged()
    }

    private fun assertUnchanged() {
        assertFalse(engine.decoderStarvationFallbackActive)
        assertEquals(0, decoderChoices)
    }

    private val aac = format(MimeTypes.AUDIO_AAC, "mp4a.40.2")

    private fun format(mime: String, codecs: String? = null) =
        Format.Builder().setSampleMimeType(mime).setCodecs(codecs).build()

    private fun start(format: Format, decoder: String = PLATFORM_DECODER) {
        fallback.onAudioDecoderInitialized(at(0L), decoder, 0L, 0L)
        fallback.onAudioInputFormatChanged(at(0L), format, null)
    }

    private fun runPending() {
        mainThreadBusy = false
        pending.toList().also { pending.clear() }.forEach { it() }
    }

    private fun starve() = repeat(6) { underrun(it * 600L) }

    /** 进度停在原地，和声音完全断掉一样 */
    private fun underrun(realtimeMs: Long, bufferedMs: Long = 180_000L, positionMs: Long = 0L) =
        fallback.onAudioUnderrun(at(realtimeMs, bufferedMs, positionMs), 176_400, 1_000L, 40L)

    private fun rebuffer(fromMs: Long, toMs: Long, positionMs: Long = 0L, reportedUnderrunMs: Long? = null) {
        fallback.onPlaybackStateChanged(at(fromMs, positionMs = positionMs), Player.STATE_BUFFERING)
        reportedUnderrunMs?.let { underrun(it, positionMs = positionMs) }
        fallback.onPlaybackStateChanged(at(toMs, positionMs = positionMs), Player.STATE_READY)
    }

    private fun seek(realtimeMs: Long) {
        val position = Player.PositionInfo(null, 0, null, null, 0, 0L, 0L, C.INDEX_UNSET, C.INDEX_UNSET)
        fallback.onPositionDiscontinuity(at(realtimeMs), position, position, Player.DISCONTINUITY_REASON_SEEK)
    }

    private fun trackConfig() = AudioSink.AudioTrackConfig(
        C.ENCODING_PCM_16BIT, 44_100, 12, false, false, 176_400
    )

    private fun at(realtimeMs: Long, bufferedMs: Long = 180_000L, positionMs: Long = 0L): AnalyticsListener.EventTime {
        moment = PlaybackMoment(realtimeMs, positionMs)
        return AnalyticsListener.EventTime(
            realtimeMs, Timeline.EMPTY, 0, null, positionMs, Timeline.EMPTY, 0, null, positionMs, bufferedMs
        )
    }

    private fun atLive(realtimeMs: Long, positionMs: Long, windowMovedMs: Long): AnalyticsListener.EventTime {
        val timeline = SinglePeriodTimeline(
            3_600_000_000L, 60_000_000L, windowMovedMs * 1_000L, 0L, true, true, true, null, MediaItem.EMPTY
        )
        val period = MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))
        moment = PlaybackMoment(realtimeMs, positionMs + windowMovedMs)
        return AnalyticsListener.EventTime(
            realtimeMs, timeline, 0, period, positionMs, timeline, 0, period, positionMs, 180_000L
        )
    }

    private companion object {
        const val PLATFORM_DECODER = "c2.android.aac.decoder.mtk"
    }
}
