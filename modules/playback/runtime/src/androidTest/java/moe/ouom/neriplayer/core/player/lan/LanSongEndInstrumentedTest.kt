package moe.ouom.neriplayer.core.player.lan

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.lan.LanAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanSongEndInstrumentedTest {
    @Test(timeout = 30_000L)
    fun aSongThatEndsWhileTheMainThreadIsBusyIsReportedAsAnEndAndNotAsAFault() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("lan-song-end-", ".flac", context.cacheDir)
        instrumentation.context.assets.open("lan-burst-96k.flac").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        try {
            withContext(Dispatchers.Main) {
                val reports = mutableListOf<String>()
                val audio = LanMedia3AudioEngine(context, false, { _, _, _ -> }, {}, { reports += "ended" }, { reports += "error" })
                try {
                    val id = UUID.randomUUID().toString()
                    assertTrue(audio.prepareFile(id, file, "audio/flac", 13_000))
                    val action = LanAction("PLAY", id, 13.0)
                    assertTrue("arm: ${audio.diagnostics()}", audio.arm(action, 0))
                    val committed = audio.commit(action, SystemClock.elapsedRealtime() + 1_000.0, 0.0, 0)
                    assertTrue("commit: ${audio.diagnostics()}", committed)
                    val nearEndSeconds = (checkNotNull(audio.seekableDurationMs) - 600) / 1000.0
                    withTimeoutOrNull(3_000) { while (reports.isEmpty() && audio.positionSeconds < nearEndSeconds) delay(20) }
                    assertTrue("before the end: $reports ${audio.diagnostics()}", audio.playing && reports.isEmpty() &&
                        audio.positionSeconds >= nearEndSeconds)

                    // 曲末落在卡顿里，每 200 毫秒一次的输出检查会排在“已播完”的通知前面
                    SystemClock.sleep(1_500)

                    withTimeoutOrNull(3_000) { while (reports.isEmpty()) delay(20) }
                    delay(500)
                    assertEquals(audio.diagnostics(), listOf("ended"), reports)
                } finally { audio.release() }
            }
        } finally { file.delete() }
    }
}
