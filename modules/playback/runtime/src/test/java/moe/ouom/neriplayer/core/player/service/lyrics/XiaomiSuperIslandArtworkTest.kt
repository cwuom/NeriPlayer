package moe.ouom.neriplayer.core.player.service.lyrics

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class XiaomiSuperIslandArtworkTest {

    private fun solidCover(width: Int, height: Int, color: Int): Bitmap =
        createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Test
    fun `binder payload uses small square covers instead of the decoded original`() {
        val artwork = buildXiaomiSuperIslandArtwork(solidCover(480, 320, Color.BLUE), Color.BLACK)

        assertEquals(SUPER_ISLAND_AVATAR_SIZE_PX, artwork.avatarBitmap.width)
        assertEquals(SUPER_ISLAND_AVATAR_SIZE_PX, artwork.avatarBitmap.height)
        assertEquals(SUPER_ISLAND_ISLAND_SIZE_PX, artwork.islandBitmap.width)
        assertEquals(SUPER_ISLAND_SMALL_ISLAND_SIZE_PX, artwork.smallIslandBitmap.height)
        assertEquals(
            artwork.avatarBitmap.allocationByteCount +
                artwork.islandBitmap.allocationByteCount +
                artwork.smallIslandBitmap.allocationByteCount,
            artwork.byteCount
        )
    }

    @Test
    fun `a cover already at avatar size is reused without another copy`() {
        val cover = solidCover(SUPER_ISLAND_AVATAR_SIZE_PX, SUPER_ISLAND_AVATAR_SIZE_PX, Color.GREEN)

        assertSame(cover, buildXiaomiSuperIslandArtwork(cover, Color.BLACK).avatarBitmap)
    }

    @Test
    fun `the accent fallback is precomputed from the cover`() {
        val artwork = buildXiaomiSuperIslandArtwork(solidCover(300, 300, Color.rgb(200, 40, 10)), Color.BLACK)

        assertEquals(Color.rgb(200, 40, 10), artwork.averageColor)
    }
}
