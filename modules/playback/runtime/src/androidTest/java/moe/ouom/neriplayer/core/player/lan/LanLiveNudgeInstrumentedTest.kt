package moe.ouom.neriplayer.core.player.lan

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.player.lan.timing.LanHardwareObservation
import moe.ouom.neriplayer.core.player.lan.timing.LanRoomOutputTiming
import moe.ouom.neriplayer.data.model.lan.LanAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanLiveNudgeInstrumentedTest {
    @Test(timeout = 40_000L)
    fun absoluteNudgesAndResetKeepTheCommittedOutputAndMediaTimeline() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("lan-live-nudge-", ".flac", context.cacheDir)
        instrumentation.context.assets.open("lan-burst-96k.flac").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        val failures = AtomicInteger()
        try {
            withContext(Dispatchers.Main) {
                val audio = LanMedia3AudioEngine(context, false, { _, _, _ -> }, {}, {}, { failures.incrementAndGet() })
                var phase = "prepare"
                try {
                    val id = UUID.randomUUID().toString()
                    assertTrue(audio.prepareFile(id, file, "audio/flac", 0))
                    val action = LanAction("PLAY", id, 0.0)
                    assertTrue(audio.diagnostics(), audio.arm(action, 0))
                    assertTrue(audio.diagnostics(), audio.commit(action, SystemClock.elapsedRealtime() + 1_000.0, 0.0, 0))
                    phase = "live-output"
                    withTimeout(3_000) { while (!audio.liveNudgeSupported || audio.positionSeconds < .5) delay(20) }
                    val before = audio.diagnostics()
                    val output = number(before, "outputId")
                    val generation = number(before, "generation")
                    val rate = number(before, "sampleRate")
                    val timing = LanMedia3AudioEngine::class.java.getDeclaredField("timing").apply { isAccessible = true }
                        .get(audio) as LanRoomOutputTiming
                    phase = "initial-observation"
                    val start = awaitObservation(audio, timing, generation, SystemClock.elapsedRealtime().toDouble())

                    audio.changeNudge(20)
                    val committedGeneration = LanMedia3AudioEngine::class.java.getDeclaredField("committedOutputGeneration")
                        .apply { isAccessible = true }
                    committedGeneration.set(audio, null)
                    delay(250)
                    committedGeneration.set(audio, generation)
                    phase = "advance"
                    val advanced = awaitApplied(audio, timing, generation, 20, rate * 20 / 1000)
                    assertEquals("before=$start advanced=$advanced ${audio.diagnostics()}",
                        start.mediaPositionMs + advanced.elapsedMs - start.elapsedMs + 20,
                        advanced.mediaPositionMs, 10.0)
                    audio.changeNudge(20)
                    delay(300)
                    phase = "same-offset"
                    awaitApplied(audio, timing, generation, 20, rate * 20 / 1000)
                    audio.changeNudge(0)
                    phase = "reset"
                    val reset = awaitApplied(audio, timing, generation, 0, 0)
                    assertEquals("before=$start reset=$reset ${audio.diagnostics()}",
                        start.mediaPositionMs + reset.elapsedMs - start.elapsedMs,
                        reset.mediaPositionMs, 10.0)
                    audio.changeNudge(20)
                    delay(30)
                    audio.changeNudge(40)
                    delay(30)
                    audio.changeNudge(0)
                    delay(200)
                    phase = "rapid-reset"
                    awaitApplied(audio, timing, generation, 0, 0)

                    val after = audio.diagnostics()
                    Log.i("LanLiveNudgeTest", "before=$start advanced=$advanced reset=$reset $after")
                    assertEquals(output, number(after, "outputId"))
                    assertEquals(generation, number(after, "generation"))
                    assertTrue(after, audio.playing && audio.liveNudgeSupported)
                    assertTrue(after, "speed=1.0 " in after)
                    assertEquals(0, failures.get())
                } catch (timeout: TimeoutCancellationException) {
                    throw AssertionError("phase=$phase ${audio.diagnostics()}", timeout)
                } finally { audio.release() }
            }
        } finally { file.delete() }
    }

    private suspend fun awaitApplied(
        audio: LanMedia3AudioEngine, timing: LanRoomOutputTiming, generation: Long, target: Int, frames: Long
    ): LanHardwareObservation = withTimeout(3_000) {
            var editEnd: Long? = null
            while (editEnd == null) {
                val diagnostics = audio.diagnostics()
                val progress = Regex("liveNudge=LanLiveNudgeProgress\\(target=$target, netFrames=$frames, targetFrames=$frames, editEndFrame=(\\d+), rawHead=(\\d+)")
                    .find(diagnostics)
                if (progress != null && progress.groupValues[2].toLong() >= progress.groupValues[1].toLong()) {
                    editEnd = progress.groupValues[1].toLong()
                } else delay(10)
            }
            val previous = timing.hardware.observation(generation)
            val reference = checkNotNull(timing.hardware.committedPrerollStamp(checkNotNull(timing.hardware.plan)))
            val editElapsed = reference.elapsedMs + (editEnd - reference.frame) * 1000.0 / reference.sampleRate
            // 越过编辑边界后再取一轮新观测，不能复用 rawHead 更新前的媒体快照
            awaitObservation(audio, timing, generation, maxOf(previous?.elapsedMs ?: Double.NEGATIVE_INFINITY, editElapsed + 25))
    }

    private suspend fun awaitObservation(
        audio: LanMedia3AudioEngine, timing: LanRoomOutputTiming, generation: Long, minimumElapsed: Double
    ): LanHardwareObservation = withTimeout(3_000) {
        var observation = timing.hardware.observation(generation)
        while (observation == null || observation.elapsedMs <= minimumElapsed) {
            assertTrue(audio.diagnostics(), timing.hardware.prerollValid(generation))
            delay(10)
            observation = timing.hardware.observation(generation)
        }
        observation
    }

    private fun number(diagnostics: String, name: String): Long =
        checkNotNull(Regex("$name=(\\d+)").find(diagnostics)) { diagnostics }.groupValues[1].toLong()
}
