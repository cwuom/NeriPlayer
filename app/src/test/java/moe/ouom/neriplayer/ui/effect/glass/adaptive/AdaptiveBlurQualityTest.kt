package moe.ouom.neriplayer.ui.effect.glass.adaptive

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality.Default
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality.Low
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality.UltraLow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AdaptiveBlurQualityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val screen = SimulatedScreen()
    private val automatic = BlurConditions(
        storedQuality = Default, chosenByUser = false, lens = false, enhanced = false, powerPressure = false
    )
    private var framesWatched = 0

    @Before
    fun startWithoutAnyMeasurement() {
        MeasuredBlurStore.openPreferences(context).edit().clear().commit()
    }

    @Test
    fun `a slow phone goes down one step each time it is left until it keeps up`() = runTest {
        val phone = openApp()
        val gpuMs = mapOf(Default to 16f, Low to 12f, UltraLow to 10f)

        val shown = List(4) {
            val visible = phone.shown()
            phone.scroll(gpuMs)
            assertEquals("nothing may change in front of the user", visible, phone.shown())
            phone.switchWhileHidden()
            visible
        }

        assertEquals(listOf(Default, Low, UltraLow, UltraLow), shown)
    }

    @Test
    fun `a step that is fast enough is kept`() = runTest {
        val phone = openApp()
        repeat(3) {
            phone.scroll(mapOf(Default to 12f, Low to 5f))
            phone.switchWhileHidden()
        }

        assertEquals(Low, phone.shown())
        assertStopsWatching(phone)
        assertEquals("it stays after a restart", Low, openApp().shown())
        assertStopsWatching(openApp())
    }

    @Test
    fun `a fast phone is measured once and never again`() = runTest {
        val phone = openApp()
        phone.scroll(mapOf(Default to 4f))
        phone.switchWhileHidden()

        assertEquals(Default, phone.shown())
        assertStopsWatching(phone)
        assertStopsWatching(openApp())
    }

    @Test
    fun `nothing more is measured at the cheapest step`() = runTest {
        val phone = openApp()
        repeat(2) {
            phone.scroll(mapOf(Default to 40f, Low to 40f))
            phone.switchWhileHidden()
        }

        assertEquals(UltraLow, phone.shown())
        assertStopsWatching(phone)
    }

    @Test
    fun `a result survives the app being killed before it was hidden`() = runTest {
        openApp().scroll(mapOf(Default to 16f))

        assertEquals(Low, openApp().shown())
    }

    @Test
    fun `a system update starts over because the graphics driver may have changed`() = runTest {
        val slow = openApp(systemBuild = "one")
        slow.scroll(mapOf(Default to 16f))
        assertEquals(Low, openApp(systemBuild = "one").shown())

        val updated = openApp(systemBuild = "two")
        assertEquals(Default, updated.shown())
        updated.scroll(mapOf(Default to 4f))
        assertEquals(Default, openApp(systemBuild = "two").shown())
        assertStopsWatching(openApp(systemBuild = "two"))
    }

    @Test
    fun `a quality the user chose is never touched`() = runTest {
        val phone = openApp()
        phone.scroll(mapOf(Default to 16f))
        phone.switchWhileHidden()
        assertEquals(Low, phone.shown())

        AdvancedBlurQuality.entries.forEach { choice ->
            val chosen = automatic.copy(storedQuality = choice, chosenByUser = true)
            assertEquals(choice, phone.qualityFor(chosen))
            assertFalse("$choice must not be measured", chosen.measurable)
        }
    }

    @Test
    fun `liquid glass keeps its lens`() = runTest {
        val phone = openApp()
        phone.scroll(mapOf(Default to 16f))
        phone.switchWhileHidden()

        val lens = automatic.copy(lens = true)
        assertEquals("the cheaper steps cannot draw the lens", Default, phone.qualityFor(lens))
        assertFalse(lens.measurable)
    }

    @Test
    fun `a phone that already starts at the cheapest step is left alone`() {
        val dimensity = automatic.copy(storedQuality = UltraLow)

        assertEquals(UltraLow, openApp().qualityFor(dimensity))
        assertFalse(dimensity.measurable)
    }

    @Test
    fun `battery saver and settings that are still loading are no time to measure`() {
        assertTrue(automatic.measurable)
        assertFalse(automatic.copy(powerPressure = true).measurable)
        assertFalse(automatic.copy(chosenByUser = null).measurable)
    }

    @Test
    fun `returning to automatic after a choice measures again`() = runTest {
        val phone = openApp()
        phone.scroll(mapOf(Default to 16f))
        phone.switchWhileHidden()

        phone.forget()

        assertEquals(Default, phone.shown())
        assertEquals(Default, openApp().shown())
        phone.scroll(mapOf(Default to 16f))
        phone.switchWhileHidden()
        assertEquals(Low, phone.shown())
    }

    @Test
    fun `keeping up at 60 Hz is not enough for a 120 Hz screen`() = runTest {
        val phone = openApp()
        // 只放着歌，屏幕降到 60 Hz，够快；接着一滑回到 120 Hz 就跟不上
        val frames = screen.scroll(60f, seconds = 15f, gpuMs = 11f) + screen.scroll(120f, seconds = 15f, gpuMs = 11f)
        val ahead = frames.iterator()
        phone.measure(BlurLoad(120f, enhanced = false)) { judge ->
            judge.watch(ahead.asSequence()) ?: GpuVerdict.Unknown
        }
        phone.switchWhileHidden()

        assertEquals(Low, phone.shown())
    }

    /** 不滚就没有东西可看，也就不该看；挂着监听看一首歌的播放条是白费电 */
    @Test
    fun `a quiet screen is left alone until it scrolls faster than what is already settled`() = runTest {
        val phone = openApp()
        val scrolls = Channel<Unit>()
        val waitedAbove = mutableListOf<Float>()
        val screens = ArrayDeque(
            listOf(
                screen.scroll(60f, seconds = 13f, gpuMs = 11f),
                screen.scroll(60f, seconds = 60f, gpuMs = 11f),
                screen.scroll(120f, seconds = 1f, gpuMs = 11f) + screen.scroll(60f, seconds = 60f, gpuMs = 11f),
                screen.scroll(120f, seconds = 10f, gpuMs = 11f)
            )
        )
        val measuring = launch {
            phone.keepMeasuring(
                load = BlurLoad(120f, enhanced = false),
                nextScroll = { provenHz ->
                    waitedAbove += provenHz
                    scrolls.receive()
                }
            ) { judge -> checkNotNull(judge.watch(screens.removeFirst().asSequence())) }
        }
        runCurrent()
        assertEquals("one look while nothing scrolls", listOf(60f), waitedAbove)

        scrolls.send(Unit)
        runCurrent()
        assertEquals("a short scroll does not tell enough", listOf(60f, 60f), waitedAbove)

        scrolls.send(Unit)
        measuring.join()
        phone.switchWhileHidden()
        assertEquals(Low, phone.shown())
    }

    @Test
    fun `a phone that does not report GPU time is not watched again`() = runTest {
        val phone = openApp()
        val silent = screen.scroll(120f, seconds = 60f, gpuMs = 20f).map { it.copy(gpuNanos = 0L) }
        phone.keepMeasuring(BlurLoad(120f, enhanced = false), nextScroll = { error("nothing to wait for") }) { judge ->
            checkNotNull(judge.watch(silent.asSequence()))
        }

        assertEquals(Default, phone.shown())
        assertStopsWatching(phone)
    }

    @Test
    fun `turning on more blur is measured separately`() = runTest {
        val phone = openApp()
        phone.scroll(mapOf(Default to 4f))
        assertStopsWatching(phone)

        phone.scroll(mapOf(Default to 16f), enhanced = true)
        phone.switchWhileHidden()

        assertEquals(Low, phone.shown())
    }

    @Test
    fun `scrolling between visits to the player adds up`() = runTest {
        val phone = openApp()
        repeat(8) {
            screen.pause(seconds = 20f)
            val visit = launch {
                phone.measure(BlurLoad(120f, enhanced = false)) { judge ->
                    judge.watch(screen.scroll(120f, seconds = 1f, gpuMs = 14f).asSequence()) ?: awaitCancellation()
                }
            }
            runCurrent()
            visit.cancel()
        }
        phone.switchWhileHidden()

        assertEquals(Low, phone.shown())
    }

    /** 存储慢，画面都出来了才读到上次的结论：画质不能当着用户的面变 */
    @Test
    fun `a result that is read too late for the first frame waits until the app is hidden`() = runTest {
        val saved = CompletableDeferred<MeasuredBlur>()
        val phone = AdaptiveBlurQuality(MeasuredBlurStore(context), saved)
        assertEquals(Default, phone.shown())

        saved.complete(MeasuredBlur(Low, provenHz = 120f))
        phone.awaitRestored()
        assertEquals("the user is looking at it", Default, phone.shown())

        phone.switchWhileHidden()
        assertEquals(Low, phone.shown())
        assertStopsWatching(phone)
    }

    /** 旋转屏幕、换深色模式都会重建界面，画质不能因此当着用户的面变 */
    @Test
    fun `a rebuilt screen goes on with the quality and the measurement of the one before`() = runTest {
        val phone = AdaptiveBlurQuality.shared(ContextWrapper(context))
        phone.awaitRestored()
        try {
            phone.scroll(mapOf(Default to 16f))

            val rebuilt = AdaptiveBlurQuality.shared(ContextWrapper(context))
            assertEquals("the user is looking at it", Default, rebuilt.shown())

            rebuilt.switchWhileHidden()
            assertEquals("the screen before was measured as too slow", Low, rebuilt.shown())
        } finally {
            // 整个进程共用一份，别留给后面的测试
            phone.forget()
        }
    }

    @Test
    fun `starting the app does not make the main thread wait for the stored result`() = runTest {
        openApp(systemBuild = Build.VERSION.INCREMENTAL).scroll(mapOf(Default to 16f))
        val storage = StorageAccess(context)

        val saved = loadMeasuredBlur(storage)

        assertEquals(Low, saved.await().quality)
        assertTrue("it must be read", storage.threads.isNotEmpty())
        assertFalse("the main thread must not touch the storage", Thread.currentThread() in storage.threads)
    }

    @Test
    @Config(sdk = [32])
    fun `phones that cannot measure never open the stored result`() = runTest {
        val storage = StorageAccess(context)

        assertEquals(MeasuredBlur(), loadMeasuredBlur(storage).await())

        assertEquals(emptyList<Thread>(), storage.threads)
    }

    /** 界面关了，放着歌进程还在。还拿着那个界面的话，它就一直占着内存 */
    @Test
    fun `the result is stored without the screen it was measured on`() {
        val screen = ClosableScreen(context)
        val store = MeasuredBlurStore(screen)
        screen.closed = true

        store.save(MeasuredBlur(Low))

        assertEquals(Low, MeasuredBlurStore(context).load().quality)
    }

    private class ClosableScreen(base: Context) : ContextWrapper(base) {
        var closed = false

        override fun getApplicationContext(): Context {
            check(!closed) { "a closed screen is still in use" }
            return super.getApplicationContext()
        }

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            check(!closed) { "a closed screen is still in use" }
            return super.getSharedPreferences(name, mode)
        }
    }

    /** 记下是哪些线程打开了设置文件 */
    private class StorageAccess(base: Context) : ContextWrapper(base) {
        val threads = CopyOnWriteArrayList<Thread>()

        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            threads += Thread.currentThread()
            return super.getSharedPreferences(name, mode)
        }
    }

    private fun openApp(systemBuild: String = "one"): AdaptiveBlurQuality {
        val store = MeasuredBlurStore(context, systemBuild)
        return AdaptiveBlurQuality(store, CompletableDeferred(store.load()))
    }

    private fun AdaptiveBlurQuality.shown(): AdvancedBlurQuality = qualityFor(automatic)

    /** 在列表里滑上半分钟；每档画质的 GPU 用时见 [gpuMs] */
    private suspend fun AdaptiveBlurQuality.scroll(gpuMs: Map<AdvancedBlurQuality, Float>, enhanced: Boolean = false) {
        val cost = gpuMs.getValue(shown())
        measure(BlurLoad(120f, enhanced)) { judge ->
            judge.watch(screen.scroll(120f, seconds = 30f, gpuMs = cost).asSequence()) ?: GpuVerdict.Unknown
        }
    }

    private fun GpuFrameJudge.watch(frames: Sequence<Frame>): GpuVerdict? = frames.firstNotNullOfOrNull {
        framesWatched++
        onFrame(it.vsyncNanos, it.gpuNanos, it.refreshRateHz)
    }

    private suspend fun assertStopsWatching(phone: AdaptiveBlurQuality) {
        val before = framesWatched
        phone.scroll(AdvancedBlurQuality.entries.associateWith { 40f })
        assertEquals("the phone must not be watched any longer", before, framesWatched)
    }
}
