package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    private val job = Job()
    private val repository = AutoSettingSpecRepository(ApplicationProvider.getApplicationContext<Application>())

    private fun editor(headphones: String?) = SpatialTasteEditor(CoroutineScope(Dispatchers.IO + job), repository, headphones)

    private suspend fun change(headphones: String?, transform: (SpatialTaste) -> SpatialTaste) {
        editor(headphones).change(transform)
        job.children.toList().joinAll()
    }

    private suspend fun taste(headphones: String?) = editor(headphones).taste.first()

    @Test
    fun everyPairOfHeadphonesIsTunedOnItsOwn() = runBlocking {
        change(null) { it.copy(voice = 1f) }
        assertEquals("starts from what everyone shares", SpatialTaste(voice = 1f), taste("Enco X3"))
        change("Enco X3") { it.copy(high = -2f) }
        assertEquals(SpatialTaste(voice = 1f), taste("AirPods"))
        assertEquals(SpatialTaste(voice = 1f, high = -2f), taste("Enco X3"))
        change("Enco X3") { SpatialTaste() }
        assertEquals("resetting one pair leaves the rest", SpatialTaste(voice = 1f), taste(null))
    }

    /** 拖动时一下接一下地改，哪一下都不能丢 */
    @Test
    fun changesInARowAllCount() = runBlocking {
        val editor = editor("row")
        repeat(12) { editor.change { it.copy(voice = it.voice + 0.5f) } }
        job.children.toList().joinAll()
        assertEquals(SpatialTaste(voice = 6f), editor.taste.first().copy(high = 0f))
    }
}
