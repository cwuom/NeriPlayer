package moe.ouom.neriplayer.widget

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaybackWidgetArtworkCacheTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val background = StandardTestDispatcher()
    private val cache = PlaybackWidgetArtworkCache(CoroutineScope(background))

    @After
    fun removePictures() {
        files().forEach(File::delete)
    }

    @Test
    fun `a new cover is shown at once and reaches the disk in the background`() {
        val cover = cover(Color.RED)

        cache.save(context, cover)
        assertEquals("nothing is written while the song changes", emptyList<File>(), files())
        assertSame(cover, cache.read(context))

        finishWriting()
        val stored = afterRestart()
        assertEquals(listOf(8, 6, Color.RED), listOf(stored?.width, stored?.height, stored?.get(3, 3)))
        assertEquals(1, files().size)
    }

    @Test
    fun `skipping through songs writes only the last cover`() {
        val skipped = cover(Color.RED).apply { recycle() }
        cache.save(context, skipped)
        cache.save(context, cover(Color.BLUE))

        finishWriting()
        assertEquals(Color.BLUE, afterRestart()?.get(3, 3))
    }

    @Test
    fun `a new song never comes back with the cover of the one before`() {
        cache.save(context, cover(Color.GREEN))
        finishWriting()

        cache.save(context, cover(Color.RED))
        assertNull("the app was closed before the new cover was written", afterRestart())
        finishWriting()
        assertEquals(Color.RED, afterRestart()?.get(3, 3))

        cache.save(context, cover(Color.BLUE).apply { recycle() })
        finishWriting()
        assertNull("the new cover could not be written", afterRestart())
        assertFalse(files().any { it.extension == "tmp" })
    }

    @Test
    fun `a cover that is still being written when the song changes is not kept`() {
        val before = cover(Color.GREEN)
        val after = cover(Color.RED)
        val stored = mutableListOf<Bitmap?>()
        lateinit var cache: PlaybackWidgetArtworkCache
        cache = PlaybackWidgetArtworkCache(CoroutineScope(background)) { cover, output ->
            if (cover === before) cache.save(context, after) else stored += afterRestart()
            cover.compress(Bitmap.CompressFormat.PNG, 100, output)
        }

        cache.save(context, before)
        finishWriting()

        assertEquals("the old cover must not appear under the new song", listOf<Bitmap?>(null), stored)
        assertEquals(Color.RED, afterRestart()?.get(3, 3))
    }

    @Test
    fun `without a stored cover there is nothing to show`() {
        assertNull(cache.read(context))
    }

    private fun cover(color: Int): Bitmap = createBitmap(8, 6).apply { eraseColor(color) }

    private fun finishWriting() = background.scheduler.runCurrent()

    /** 新的进程只认得盘上的那张 */
    private fun afterRestart(): Bitmap? = PlaybackWidgetArtworkCache(CoroutineScope(background)).read(context)

    private fun files(): List<File> =
        context.filesDir.listFiles().orEmpty().filter { it.name.startsWith("playback_widget_artwork") }
}
