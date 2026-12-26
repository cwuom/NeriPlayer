package moe.ouom.neriplayer.core.player.lifecycle.engine

import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackThreadLoadTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val reports = mutableListOf<String>()
    private var enabled = true

    private fun TestScope.load() = PlaybackThreadLoad(
        scope = { backgroundScope },
        elapsedRealtimeMs = { testScheduler.currentTime },
        processDir = temp.root,
        enabled = { enabled },
        report = { reports += it }
    )

    private fun thread(tid: Int, name: String, runNs: Long, waitNs: Long) {
        val dir = File(temp.root, "task/$tid").apply { mkdirs() }
        File(dir, "comm").writeText("$name\n")
        File(dir, "schedstat").writeText("$runNs $waitNs 7\n")
    }

    private fun TestScope.finishSample() {
        testScheduler.advanceTimeBy(501L)
        testScheduler.runCurrent()
    }

    @Test
    fun `the report tells running from waiting for a CPU`() = runTest {
        File(temp.root, "cgroup").writeText("4:cpuset:/background\n3:cpu:/background\n2:memory:/\n0::/uid_1\n")
        File(temp.root, "status").writeText("Name:\tneri\nCpus_allowed_list:\t0-3\n")
        thread(11, "ExoPlayer:Playb", 5_000_000L, 1_000_000L)
        File(temp.root, "task/11/cgroup").writeText("4:cpuset:/audio-app\n")
        File(temp.root, "task/11/status").writeText("Cpus_allowed_list:\t0-7\n")
        thread(12, "idle", 9_000_000L, 0L)

        load().sample()
        testScheduler.runCurrent()
        thread(11, "ExoPlayer:Playb", 125_000_000L, 301_500_000L)
        thread(13, "just started", 400_000_000L, 0L)
        finishSample()

        assertEquals(
            listOf(
                "playback thread load: elapsedMs=500, main=(group=cpuset:/background|cpu:/background cpus=0-3), " +
                    "threadsMs=[ExoPlayer:Playb/11 run=120.0 wait=300.5 group=cpuset:/audio-app cpus=0-7, " +
                    "idle/12 run=0.0 wait=0.0]"
            ),
            reports
        )
    }

    @Test
    fun `a playback thread waiting for another service is never left out`() = runTest {
        thread(11, "ExoPlayer:Playb", 0L, 0L)
        thread(12, "MediaCodec_loop", 0L, 0L)
        repeat(6) { thread(20 + it, "busy$it", 0L, 0L) }

        load().sample()
        testScheduler.runCurrent()
        repeat(6) { thread(20 + it, "busy$it", 100_000_000L * (it + 1), 0L) }
        finishSample()

        val names = reports.single().substringAfter("threadsMs=[").split(", ").map { it.substringBefore('/') }
        assertEquals(setOf("ExoPlayer:Playb", "MediaCodec_loop"), names.take(2).toSet())
        assertEquals(listOf("busy5", "busy4", "busy3", "busy2"), names.drop(2))
    }

    @Test
    fun `an unreadable process directory still gives a report`() = runTest {
        load().sample()
        finishSample()

        assertEquals(listOf("playback thread load: elapsedMs=500, main=(group= cpus=), threadsMs=[]"), reports)
    }

    @Test
    fun `repeated underruns are sampled at most every half minute`() = runTest {
        val load = load()

        repeat(5) { load.sample() }
        finishSample()
        assertEquals(1, reports.size)

        testScheduler.advanceTimeBy(30_000L)
        load.sample()
        finishSample()
        assertEquals(2, reports.size)
    }

    @Test
    fun `nothing is read while file logging is off`() = runTest {
        enabled = false

        load().sample()
        finishSample()

        assertEquals(emptyList<String>(), reports)
    }

    @Test
    fun `damaged schedstat lines are skipped`() {
        assertNull(parseSchedStat(""))
        assertNull(parseSchedStat("12"))
        assertNull(parseSchedStat("12 x"))
        assertEquals(ThreadCpuTime(12L, 3L), parseSchedStat("12 3 4\n"))
    }
}
