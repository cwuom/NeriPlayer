package moe.ouom.neriplayer.activity.auth

import android.app.Application
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w800dp-h1280dp-mdpi")
class QrLoginSizesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val card = view()
    private val image = view()
    private val action = view()
    private val sizes = QrLoginSizes(card, image, listOf(action))

    @Test
    fun `the code and buttons follow the window when the page is not rebuilt`() {
        sizes.fitWindow()
        assertEquals(listOf(240, 216, 420), widths())

        RuntimeEnvironment.setQualifiers("w320dp-h640dp-mdpi")
        sizes.fitWindow()
        assertEquals(listOf(224, 200, 272), widths())
        assertEquals(224, card.layoutParams.height)
        assertEquals(200, image.layoutParams.height)

        // 系统允许的最窄小窗
        RuntimeEnvironment.setQualifiers("w220dp-h640dp-mdpi")
        sizes.fitWindow()
        assertEquals(listOf(172, 172, 172), widths())

        RuntimeEnvironment.setQualifiers("w800dp-h1280dp-mdpi")
        sizes.fitWindow()
        assertEquals(listOf(240, 216, 420), widths())
    }

    private fun widths() = listOf(card, image, action).map { it.layoutParams.width }

    private fun view() = View(context).apply { layoutParams = FrameLayout.LayoutParams(0, 0) }
}
