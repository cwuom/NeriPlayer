package moe.ouom.neriplayer.ui.theme

import android.app.Application
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class ContinuousRoundedCornerShapeTest {
    @Test
    @Config(sdk = [30, 31, 32])
    fun `systems that cannot clip a layer by path get an ordinary rounded outline`() {
        assertTrue(outline() is Outline.Rounded)
    }

    @Test
    @Config(sdk = [33, 35])
    fun `newer systems keep the continuous corner`() {
        assertTrue(outline() is Outline.Generic)
    }

    private fun outline(): Outline = ContinuousRoundedCornerShape(10.dp)
        .createOutline(Size(96f, 96f), LayoutDirection.Ltr, Density(2f))
}
