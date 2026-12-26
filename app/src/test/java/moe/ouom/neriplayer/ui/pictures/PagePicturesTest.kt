package moe.ouom.neriplayer.ui.pictures

import android.app.Application
import android.graphics.Canvas
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PagePicturesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val page = View(ApplicationProvider.getApplicationContext()).apply { layout(0, 0, 40, 40) }

    @Test
    fun `a page is saved as a picture`() {
        PagePictures.save("page", page, folder.root)

        assertEquals(listOf("page.png"), folder.root.list()?.toList())
    }

    @Test
    fun `a picture that cannot be written does not fail the test that draws it`() {
        val notAFolder = folder.newFile("taken")

        PagePictures.save("page", page, notAFolder)

        assertEquals(listOf("taken"), folder.root.list()?.toList())
    }

    @Test
    fun `a page that cannot be drawn still fails`() {
        val broken = object : View(ApplicationProvider.getApplicationContext()) {
            override fun onDraw(canvas: Canvas) = error("broken")
        }.apply { layout(0, 0, 40, 40) }

        assertThrows(IllegalStateException::class.java) { PagePictures.save("page", broken, folder.root) }
    }
}
