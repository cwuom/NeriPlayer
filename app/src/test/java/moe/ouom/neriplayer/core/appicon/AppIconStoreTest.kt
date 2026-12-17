package moe.ouom.neriplayer.core.appicon

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import moe.ouom.neriplayer.common.appicon.AppIconArtwork
import moe.ouom.neriplayer.common.appicon.AppIconPreset
import moe.ouom.neriplayer.common.appicon.AppIconSelection
import moe.ouom.neriplayer.common.appicon.AppIconStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
        context.cacheDir.resolve("app_icon").deleteRecursively()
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
        useImage("first")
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
        useImage("kept")
        val before = AppIconStore.current(context)

        assertThrows(IOException::class.java) {
            AppIconStore.stageCustomImage(context) {
                it.writeText("partial")
                throw IOException("broken")
            }
        }

        assertEquals(before, AppIconStore.current(context))
        assertEquals(listOf("kept"), storedImages())
        assertEquals(emptyList<File>(), context.cacheDir.resolve("app_icon").listFiles()?.toList())
    }

    @Test
    fun `cropped picture stays a draft until it is used`() {
        useImage("old")
        val before = AppIconStore.current(context)

        val staged = AppIconStore.stageCustomImage(context) { it.writeText("new") }
        assertEquals(before, AppIconStore.current(context))
        assertEquals("old", before.activeCustomImage?.readText())

        AppIconStore.useStagedImage(context, staged)
        assertEquals("new", AppIconStore.current(context).activeCustomImage?.readText())
        assertEquals(listOf("new"), storedImages())
        assertFalse(staged.exists())
    }

    @Test
    fun `overlapping imports never remove the picture in use`() {
        val workers = Executors.newFixedThreadPool(4)
        try {
            (1..40).map { index -> workers.submit { useImage("picture $index") } }.forEach { it.get() }
        } finally {
            workers.shutdown()
        }

        val used = AppIconStore.current(context).activeCustomImage?.readText()
        assertNotNull(used)
        assertEquals(listOf(used), storedImages())
        AppIconStore.resetForTesting()
        assertEquals(used, AppIconStore.current(context).activeCustomImage?.readText())
    }

    @Test
    fun `a selection that cannot be saved is not announced and can be retried`() {
        useImage("old")
        val before = AppIconStore.current(context)
        val staged = AppIconStore.stageCustomImage(context) { it.writeText("new") }

        assertThrows(IOException::class.java) { AppIconStore.useStagedImage(FullDiskContext(context), staged) }
        assertEquals(before, AppIconStore.current(context))
        assertEquals(listOf("old"), storedImages())
        assertEquals("new", staged.readText())

        AppIconStore.useStagedImage(context, staged)
        AppIconStore.resetForTesting()
        assertEquals("new", AppIconStore.current(context).activeCustomImage?.readText())
        assertEquals(listOf("new"), storedImages())
    }

    @Test
    fun `using the same draft twice keeps the picture`() {
        val staged = AppIconStore.stageCustomImage(context) { it.writeText("new") }
        AppIconStore.useStagedImage(context, staged)
        AppIconStore.useStagedImage(context, staged)

        assertEquals("new", AppIconStore.current(context).activeCustomImage?.readText())
    }

    @Test
    fun `a draft that is gone keeps the previous picture`() {
        useImage("kept")
        val staged = AppIconStore.stageCustomImage(context) { it.writeText("lost") }
        staged.delete()

        assertThrows(IOException::class.java) { AppIconStore.useStagedImage(context, staged) }
        assertEquals("kept", AppIconStore.current(context).activeCustomImage?.readText())
    }

    @Test
    fun `notifications show the preset instead of the custom picture`() {
        AppIconStore.selectPreset(context, AppIconPreset.INK)
        useImage("photo")

        assertEquals(AppIconPreset.INK.launcherIconRes, AppIconArtwork.notificationAppIcon(context).resId)
    }

    @Test
    fun `missing image file and unknown preset fall back to the package icon`() {
        useImage("gone")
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

    private fun useImage(content: String) =
        AppIconStore.useStagedImage(context, AppIconStore.stageCustomImage(context) { it.writeText(content) })

    private fun storedImages(): List<String>? =
        context.filesDir.resolve("app_icon").listFiles()?.map { it.readText() }
}

/** 偏好设置写不进磁盘的环境，其余行为不变 */
private class FullDiskContext(base: Context) : ContextWrapper(base) {
    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        val preferences = super.getSharedPreferences(name, mode)
        return object : SharedPreferences by preferences {
            override fun edit(): SharedPreferences.Editor =
                object : SharedPreferences.Editor by preferences.edit() {
                    override fun commit(): Boolean = false
                }
        }
    }
}
