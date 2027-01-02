package moe.ouom.neriplayer.ui.pictures

import android.app.Application
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import androidx.compose.ui.geometry.Rect
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertArrayEquals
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
        PagePictures.save("page", page, into = folder.root)

        assertEquals(listOf("page.png"), folder.root.list()?.toList())
    }

    @Test
    fun `a part that is different every day looks the same in every picture`() {
        val days = listOf(Color.RED, Color.BLUE).mapIndexed { day, color ->
            page.background = GradientDrawable().apply { setColor(Color.WHITE); setStroke(1, Color.BLACK) }
            page.foreground = InsetDrawable(ColorDrawable(color), 10, 10, 20, 20)
            PagePictures.save("$day", page, listOf(Rect(10f, 10f, 20f, 20f)), folder.root)
            File(folder.root, "$day.png").readBytes()
        }

        assertArrayEquals(days[0], days[1])
    }

    @Test
    fun `a picture that cannot be written does not fail the test that draws it`() {
        val notAFolder = folder.newFile("taken")

        PagePictures.save("page", page, into = notAFolder)

        assertEquals(listOf("taken"), folder.root.list()?.toList())
    }

    @Test
    fun `a page that cannot be drawn still fails`() {
        val broken = object : View(ApplicationProvider.getApplicationContext()) {
            override fun onDraw(canvas: Canvas) = error("broken")
        }.apply { layout(0, 0, 40, 40) }

        assertThrows(IllegalStateException::class.java) { PagePictures.save("page", broken, into = folder.root) }
    }
}
