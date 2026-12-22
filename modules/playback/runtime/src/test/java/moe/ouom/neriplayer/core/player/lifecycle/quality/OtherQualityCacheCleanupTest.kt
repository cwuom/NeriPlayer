package moe.ouom.neriplayer.core.player.lifecycle.quality

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OtherQualityCacheCleanupTest {
    private val chosen = MutableStateFlow(mapOf(NETEASE to setOf("exhigh"), BILI to setOf("high", "low")))
    private val stored = mutableMapOf<PlaybackAudioSource, QualityHold>()
    private val cached = mutableListOf<String>()
    private val batches = mutableListOf<Pair<Long, List<String>>>()
    private var playing = false
    private var failure: Exception? = null

    @Test
    fun `other qualities stay for fourteen days and then leave a few at a time`() = runTest {
        cached += (1..7).map { "netease-$it-lossless" } + "netease-1-exhigh"
        cleanup().start(backgroundScope)

        advanceTimeBy(EXPIRY - HOUR)
        assertTrue("nothing expires early", batches.isEmpty())

        advanceTimeBy(HOUR + CLEANUP_RECHECK_MS)
        assertEquals(listOf(3, 3, 1), batches.map { it.second.size })
        assertEquals(CLEANUP_PAUSE_MS, batches[1].first - batches[0].first)
        assertEquals(listOf("netease-1-exhigh"), cached)
    }

    @Test
    fun `playing slows the cleanup down to one song at a time`() = runTest {
        cached += (1..3).map { "netease-$it-lossless" }
        stored[NETEASE] = QualityHold(setOf("exhigh"), sinceMs = -EXPIRY)
        playing = true
        cleanup().start(backgroundScope)

        advanceTimeBy(CLEANUP_START_DELAY_MS + 2 * CLEANUP_PAUSE_WHILE_PLAYING_MS)
        runCurrent()

        assertEquals(listOf(1, 1, 1), batches.map { it.second.size })
        assertEquals(CLEANUP_PAUSE_WHILE_PLAYING_MS, batches[1].first - batches[0].first)
    }

    @Test
    fun `changing the quality stops the cleanup and starts the count again`() = runTest {
        cached += (1..9).map { "netease-$it-lossless" }
        stored[NETEASE] = QualityHold(setOf("exhigh"), sinceMs = -EXPIRY)
        cleanup().start(backgroundScope)
        advanceTimeBy(CLEANUP_START_DELAY_MS + 1)
        assertEquals(1, batches.size)

        chosen.value = chosen.value + (NETEASE to setOf("lossless"))
        advanceTimeBy(EXPIRY - HOUR)

        assertEquals(1, batches.size)
        assertEquals(setOf("lossless"), stored[NETEASE]?.qualities)
        assertEquals("the untouched platform keeps counting", 0L, stored[BILI]?.sinceMs)
    }

    @Test
    fun `each platform expires on its own and both chosen qualities are kept`() = runTest {
        cached += listOf(
            "netease-1-lossless",
            "bili-9-42-high", "bili-9-42-low", "bili-9-42-hires", "bili-auto-BV1-42-hires",
            "netease-preview-v1-1-standard", "server-song", "ytmusic-abc-high"
        )
        stored[BILI] = QualityHold(setOf("high", "low"), sinceMs = -EXPIRY)
        cleanup().start(backgroundScope)

        advanceTimeBy(CLEANUP_START_DELAY_MS + 1)

        assertEquals(listOf("bili-9-42-hires"), batches.single().second)
    }

    @Test
    fun `a failed round is retried later`() = runTest {
        cached += "netease-1-lossless"
        stored[NETEASE] = QualityHold(setOf("exhigh"), sinceMs = -EXPIRY)
        failure = IOException("disk")
        cleanup().start(backgroundScope)
        advanceTimeBy(CLEANUP_START_DELAY_MS + 1)

        failure = null
        advanceTimeBy(CLEANUP_RECHECK_MS)

        assertTrue(cached.isEmpty())
    }

    @Test
    fun `holds restart after a quality change or a clock moved back`() {
        val hold = QualityHold(setOf("exhigh"), sinceMs = 1_000L)

        assertEquals(hold, hold.advance(setOf("exhigh"), 5_000L))
        assertEquals(QualityHold(setOf("lossless"), 5_000L), hold.advance(setOf("lossless"), 5_000L))
        assertEquals(QualityHold(setOf("exhigh"), 500L), hold.advance(setOf("exhigh"), 500L))
        assertEquals(QualityHold(setOf("exhigh"), 7L), null.advance(setOf("exhigh"), 7L))
    }

    @Test
    fun `chosen qualities cover wifi and mobile data and skip what is not recognized`() {
        val defaults = mapOf(NETEASE to " Lossless ", BILI to "???")
        val mobile = mapOf(NETEASE to "standard", BILI to "low")

        assertEquals(mapOf(NETEASE to setOf("lossless", "standard")), chosenQualities(defaults, mobile, false))
        assertEquals(mapOf(NETEASE to setOf("lossless")), chosenQualities(defaults, mobile, true))
    }

    @Test
    fun `cache keys name their platform and quality`() {
        assertEquals(QualityCacheKey(NETEASE, "jymaster"), parseQualityCacheKey("netease-12-jymaster"))
        assertEquals(QualityCacheKey(NETEASE, "exhigh"), parseQualityCacheKey("netease-12-exhigh-fallback-v1"))
        assertEquals(QualityCacheKey(BILI, "dolby"), parseQualityCacheKey("bili-BV1x-77-dolby"))
        assertEquals(
            QualityCacheKey(PlaybackAudioSource.YOUTUBE_MUSIC, "very_high"),
            parseQualityCacheKey("ytmusic-a-b_c-very_high-stable-m4a")
        )
        assertNull(parseQualityCacheKey("netease-12-unknown"))
        assertNull(parseQualityCacheKey("youtube-resource-v1-0a1b"))
        assertNull(parseQualityCacheKey("listen-together-stream-0a1b-high"))
    }

    private fun TestScope.cleanup() = OtherQualityCacheCleanup(
        chosenQualities = { chosen },
        holdStore = {
            object : QualityHoldStore {
                override fun load(source: PlaybackAudioSource) = stored[source]
                override fun save(source: PlaybackAudioSource, hold: QualityHold) {
                    stored[source] = hold
                }
            }
        },
        removeIdleAudio = { limit, isExpired ->
            failure?.let { throw it }
            val expired = cached.filter(isExpired)
            val removed = expired.take(limit)
            cached -= removed.toSet()
            if (removed.isNotEmpty()) batches += currentTime to removed
            IdleAudioRemoval(removed.size, freedBytes = 0L, hasMore = removed.size < expired.size)
        },
        isPlaying = { playing },
        nowMs = { currentTime }
    )

    private companion object {
        val NETEASE = PlaybackAudioSource.NETEASE
        val BILI = PlaybackAudioSource.BILIBILI
        val EXPIRY = OTHER_QUALITY_EXPIRY_MS
        val HOUR = TimeUnit.HOURS.toMillis(1)
    }
}
