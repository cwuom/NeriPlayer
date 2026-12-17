package moe.ouom.neriplayer.core.appicon

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import moe.ouom.neriplayer.common.appicon.AppIconPreset
import moe.ouom.neriplayer.common.appicon.AppIconSelection
import moe.ouom.neriplayer.common.appicon.AppIconStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppIconStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    @After
    fun clear() {
        context.getSharedPreferences("app_icon", Context.MODE_PRIVATE).edit().clear().commit()
        context.filesDir.resolve("app_icon").deleteRecursively()
        AppIconStore.resetForTesting()
    }

    @Test
    fun `nothing chosen keeps the icon from the package`() {
        assertEquals(AppIconSelection(), AppIconStore.current(context))
        assertTrue(AppIconStore.current(context).isClassic)
    }

    @Test
    fun `preset survives a process restart`() {
        AppIconStore.selectPreset(context, AppIconPreset.VINYL)
        AppIconStore.resetForTesting()

        assertEquals(AppIconPreset.VINYL, AppIconStore.current(context).preset)
        assertEquals(AppIconPreset.VINYL.notificationIconRes, AppIconStore.notificationIconRes(context))
    }

    @Test
    fun `custom image keeps the launcher preset and can be reselected`() {
        AppIconStore.selectPreset(context, AppIconPreset.INK)
        AppIconStore.importCustomImage(context) { it.writeText("first") }
        AppIconStore.resetForTesting()

        val custom = AppIconStore.current(context)
        assertEquals("first", custom.activeCustomImage?.readText())
        assertEquals(AppIconPreset.INK, custom.preset)

        AppIconStore.selectPreset(context, AppIconPreset.GOLD)
        assertNull(AppIconStore.current(context).activeCustomImage)
        AppIconStore.selectCustomImage(context)
        assertEquals("first", AppIconStore.current(context).activeCustomImage?.readText())
    }

    @Test
    fun `failed import keeps the previous image and leaves no file behind`() {
        AppIconStore.importCustomImage(context) { it.writeText("kept") }
        val before = AppIconStore.current(context)

        assertThrows(IOException::class.java) {
            AppIconStore.importCustomImage(context) {
                it.writeText("partial")
                throw IOException("broken")
            }
        }

        assertEquals(before, AppIconStore.current(context))
        assertEquals(listOf("kept"), context.filesDir.resolve("app_icon").listFiles()?.map { it.readText() })
    }

    @Test
    fun `missing image file and unknown preset fall back to the package icon`() {
        AppIconStore.importCustomImage(context) { it.writeText("gone") }
        context.filesDir.resolve("app_icon").deleteRecursively()
        context.getSharedPreferences("app_icon", Context.MODE_PRIVATE).edit().putString("preset", "removed").commit()
        AppIconStore.resetForTesting()

        assertTrue(AppIconStore.current(context).isClassic)
    }

    @Test
    fun `custom image cannot be selected before one is imported`() {
        AppIconStore.selectCustomImage(context)

        assertFalse(AppIconStore.current(context).useCustomImage)
    }
}
