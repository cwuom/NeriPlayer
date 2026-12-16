package moe.ouom.neriplayer.ui.util

import android.app.Application
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.window.layout.DisplayFeature
import androidx.window.layout.FoldingFeature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class FoldPostureTest {
    @Test
    fun `half opened horizontal fold is a tabletop hinge`() {
        val fold = Fold(Rect(0, 884, 2208, 900))

        assertEquals(TabletopHinge(884, 900), resolveTabletopHinge(listOf(Cutout, fold)))
    }

    @Test
    fun `flat screens and book postures keep the whole window`() {
        assertNull(resolveTabletopHinge(emptyList()))
        assertNull(resolveTabletopHinge(listOf(Cutout)))
        assertNull(resolveTabletopHinge(listOf(Fold(Rect(0, 884, 2208, 884), state = FoldingFeature.State.FLAT))))
        assertNull(
            resolveTabletopHinge(
                listOf(Fold(Rect(884, 0, 884, 2208), orientation = FoldingFeature.Orientation.VERTICAL))
            )
        )
    }

    private object Cutout : DisplayFeature {
        override val bounds = Rect(0, 0, 100, 100)
    }

    private class Fold(
        override val bounds: Rect,
        override val state: FoldingFeature.State = FoldingFeature.State.HALF_OPENED,
        override val orientation: FoldingFeature.Orientation = FoldingFeature.Orientation.HORIZONTAL
    ) : FoldingFeature {
        override val isSeparating = true
        override val occlusionType = FoldingFeature.OcclusionType.NONE
    }
}
