package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste
import moe.ouom.neriplayer.data.settings.AutoSettingSpecRepository
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SpatialTasteEditorTest {
    private val headphones = MutableStateFlow<String?>(null)
    private val job = Job()
    private val editor = SpatialTasteEditor(CoroutineScope(Dispatchers.IO + job), AutoSettingSpecRepository(ApplicationProvider.getApplicationContext<Application>()), headphones)

    private suspend fun change(transform: (SpatialTaste) -> SpatialTaste) {
        editor.change(transform)
        job.children.toList().joinAll()
    }

    @Test
    fun everyPairOfHeadphonesIsTunedOnItsOwn() = runBlocking {
        change { it.copy(voice = 1f) }
        headphones.value = "Enco X3"
        assertEquals("starts from what everyone shares", SpatialTaste(voice = 1f), editor.taste.first())
        change { it.copy(high = -2f) }
        headphones.value = "AirPods"
        assertEquals(SpatialTaste(voice = 1f), editor.taste.first())
        headphones.value = "Enco X3"
        assertEquals(SpatialTaste(voice = 1f, high = -2f), editor.taste.first())
        change { SpatialTaste() }
        headphones.value = null
        assertEquals("resetting one pair leaves the rest", SpatialTaste(voice = 1f), editor.taste.first())
    }

    /** 拖动时一下接一下地改，哪一下都不能丢 */
    @Test
    fun changesInARowAllCount() = runBlocking {
        headphones.value = "row"
        repeat(12) { editor.change { it.copy(voice = it.voice + 0.5f) } }
        job.children.toList().joinAll()
        assertEquals(SpatialTaste(voice = 6f), editor.taste.first().copy(high = 0f))
    }
}
