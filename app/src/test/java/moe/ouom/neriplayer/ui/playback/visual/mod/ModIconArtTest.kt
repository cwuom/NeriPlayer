package moe.ouom.neriplayer.ui.playback.visual.mod

import android.app.Application
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.ui.OwnedIcon
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ModIconArtTest {
    private fun icon(vararg layers: ModIconLayer) = OwnedIcon("a.a", ModIcon(layers.toList()))

    @Test
    fun oneBrokenIconDoesNotTakeTheOthersWithIt() {
        val reported = mutableListOf<String>()
        val art = iconArt(
            mapOf(
                "nav.home" to icon(ModIconLayer("M4 4h16v16z", color = "#FF8800", stroke = 2f)),
                "nav.explore" to icon(ModIconLayer("M4 4 nonsense")),
                "nav.library" to icon(ModIconLayer("M4 4h16v16z", color = "orange-ish")),
                "nav.settings" to icon()
            )
        ) { modId, slot, _ -> reported += "$modId $slot" }
        assertEquals(setOf("nav.home"), art.keys)
        assertEquals(listOf("a.a nav.explore", "a.a nav.library", "a.a nav.settings"), reported.sorted())
    }

    @Test
    fun theNumberOfLayersIsLimited() {
        val layer = ModIconLayer("M0 0h1v1z")
        var refused = 0
        iconArt(mapOf("nav.home" to icon(*Array(ModIcon.MAX_LAYERS) { layer }))) { _, _, _ -> refused++ }
        assertEquals(0, refused)
        iconArt(mapOf("nav.home" to icon(*Array(ModIcon.MAX_LAYERS + 1) { layer }))) { _, _, _ -> refused++ }
        assertEquals(1, refused)
    }
}
