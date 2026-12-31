package moe.ouom.neriplayer.core.player.karaoke

import android.os.SystemClock
import androidx.media3.common.C
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAcceleratorGuard
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAcceleratorLoader
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstaller
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNativeRuntime
import moe.ouom.neriplayer.core.player.karaoke.assets.acceleratorRuntimesFor
import moe.ouom.neriplayer.core.player.karaoke.device.adviseKaraoke
import moe.ouom.neriplayer.core.player.karaoke.device.readKaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.karaoke.engine.AcceleratedVocalSeparator
import moe.ouom.neriplayer.core.player.karaoke.engine.ExecuTorchVocalSeparator
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokeEngine
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokeEngineListener
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokeMixTarget
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokePcmFormat
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokeStream
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokeStreamProgress
import moe.ouom.neriplayer.core.player.karaoke.engine.MixGains
import moe.ouom.neriplayer.core.player.karaoke.engine.VocalSeparator
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 在真机上走一遍完整链路：导入发布文件、校验并载入运行库、分离、混音
 *
 * 模型不随仓库分发，需要先把发布目录和一段 16 位立体声的裸 PCM（input.pcm）
 * 放进测试应用的 files/karaoke-e2e，没有这些文件时跳过。结果写到同一目录的 output.pcm
 * PCM 默认按 44.1 kHz 处理，用测试参数 rate 指定别的采样率，用 tier 指定模型档位，accelerator=NPU 或 GPU 时用它计算
 */
@RunWith(AndroidJUnit4::class)
class KaraokeSeparationDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val source = File(context.filesDir, "karaoke-e2e")
    private val arguments = InstrumentationRegistry.getArguments()
    private val rate = arguments.getString("rate")?.toInt() ?: 44_100
    private val tier = arguments.getString("tier")?.let(KaraokeModelTier::valueOf) ?: KaraokeModelTier.STANDARD
    private val accelerator = arguments.getString("accelerator")?.let(KaraokeAccelerator::valueOf)
    private val format = checkNotNull(KaraokePcmFormat.of(rate, 2, C.ENCODING_PCM_16BIT))

    @Test
    fun importedModelRemovesVocalsFromStream() = runBlocking {
        val input = File(source, "input.pcm")
        assumeTrue("release files are not on this device", input.isFile)
        val profile = readKaraokeDeviceProfile(context)
        val abi = checkNotNull(profile.abi)
        val root = File(context.noBackupFilesDir, "karaoke-e2e").apply { deleteRecursively() }
        val installer = KaraokeInstaller(
            KaraokeAssetStore(root), KaraokeDownloader(OkHttpClient()), abi, acceleratorRuntimesFor(profile)
        )
        val releaseFiles = checkNotNull(source.listFiles { file -> file.extension in setOf("json", "zip", "pte", "gguf") })
        installer.importFiles(releaseFiles.map { file -> KaraokeImportSource { file.inputStream() } })
        val manifest = checkNotNull(installer.cachedManifest())
        val model = checkNotNull(manifest.choose("", tier))
        // 清单里没有这个档位时会退回到别的模型，测出来的就不是想测的那个
        assertEquals(tier, model.tier)
        assertTrue(installer.isInstalled(model))
        assertTrue(accelerator == null || installer.isInstalled(accelerator, model))
        val spec = checkNotNull(installer.specOf(model, accelerator))

        val report = StringBuilder("$profile\n${adviseKaraoke(profile)}\n")
        for (threads in if (accelerator != null) intArrayOf(1) else intArrayOf(1, 2, 4)) {
            val speeds = separate(input, spec, threads, abi)
            report.append("threads=$threads windows=${speeds.size} median=${speeds.sorted()[speeds.size / 2]}x first=${speeds.first()}x\n")
        }
        File(source, "report.txt").writeText(report.toString())
    }

    private fun separate(input: File, spec: KaraokeModelSpec, threads: Int, abi: String): List<Double> {
        val snapshot = KaraokeRuntimeSnapshot(
            enabled = true,
            gains = MixGains(vocal = 0f, accompaniment = 1f),
            model = spec,
            tuning = KaraokeTuning(threads = threads, overlapPercent = 50)
        )
        val speeds = ArrayList<Double>()
        val listener = RecordingListener(speeds)
        var loaded: VocalSeparator? = null
        val engine = KaraokeEngine(
            { snapshot },
            // 载入不了就立即失败，否则下面的循环会一直等不到输出
            { model, count -> checkNotNull(load(model, count, abi)).also { loaded = it } },
            listener
        )
        val stream = KaraokeStream(format, spec.layout.at(format.modelSampleRate).windowFrames, lookaheadFrames = 15 * format.sampleRate)
        stream.flush(holdForVocals = true)
        engine.attachForTest(stream)
        val pending = ByteBuffer.wrap(input.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val target = KaraokeMixTarget(wet = true, gains = snapshot.gains, holdTimeoutMs = Long.MAX_VALUE)
        var written = 0L
        try {
            File(source, "output.pcm").outputStream().channel.use { output ->
                while (!stream.isDrained) {
                    stream.offer(pending, 0L)
                    if (!pending.hasRemaining()) stream.markEnded()
                    while (engine.step()) Unit
                    while (true) {
                        // 只在人声已经算好的范围内取数据，模拟推理跑在播放前面
                        val chunk = stream.nextOutput(target, SystemClock.elapsedRealtime()) ?: break
                        written += output.write(chunk)
                        stream.commitOutput()
                        if (pending.hasRemaining() && stream.progress().bufferedVocalFrames < format.sampleRate) break
                    }
                }
            }
        } finally {
            loaded?.close()
        }
        assertEquals(input.length(), written)
        assertTrue(listener.failures.isEmpty())
        return speeds
    }

    private fun load(model: KaraokeModelSpec, threads: Int, abi: String): VocalSeparator? {
        val accelerated = model.accelerated
        if (accelerated != null) {
            check(KaraokeAcceleratorLoader.ensureLoaded(accelerated.directory, accelerated.runtime))
            return AcceleratedVocalSeparator.load(accelerated, model.layout, KaraokeAcceleratorGuard(File(source, "attempts")))
        }
        check(KaraokeNativeRuntime.ensureLoaded(model.runtimeDirectory, abi))
        return ExecuTorchVocalSeparator.load(model, threads)
    }

    private class RecordingListener(private val speeds: MutableList<Double>) : KaraokeEngineListener {
        val failures = ArrayList<Throwable?>()

        override fun onWindow(model: KaraokeModelSpec, threads: Int, audioSeconds: Double, computeSeconds: Double) {
            speeds += audioSeconds / computeSeconds
        }

        override fun onReused(model: KaraokeModelSpec) = Unit

        override fun onProgress(progress: KaraokeStreamProgress?, sampleRate: Int) = Unit

        override fun onLoadFailed(model: KaraokeModelSpec, error: Throwable?) {
            failures += error ?: IllegalStateException("separator unavailable")
        }

        override fun onMemoryShort(model: KaraokeModelSpec) {
            failures += IllegalStateException("not enough memory")
        }

        override fun onUnloaded() = Unit
    }
}
