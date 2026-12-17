package moe.ouom.neriplayer.core.appicon

import android.content.Context
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.appicon.AppIconPreset
import moe.ouom.neriplayer.common.appicon.AppIconSelection
import moe.ouom.neriplayer.common.appicon.AppIconStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CustomIconShortcutTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val shortcuts = context.getSystemService(ShortcutManager::class.java)

    @Before
    @After
    fun clear() {
        context.getSharedPreferences("app_icon", Context.MODE_PRIVATE).edit().clear().commit()
        AppIconStore.resetForTesting()
    }

    @Test
    fun `pinned shortcut catches up with the picture in use`() {
        val first = useImage(Color.GREEN)
        assertTrue(CustomIconShortcut.requestPin(context, first))
        assertEquals(first.activeCustomImage?.name, pinnedImage())

        // 上个进程启用新图片后没来得及更新快捷方式，启动时补上
        val second = useImage(Color.BLUE)
        assertEquals(first.activeCustomImage?.name, pinnedImage())
        CustomIconShortcut.update(context, second)
        assertEquals(second.activeCustomImage?.name, pinnedImage())
    }

    @Test
    fun `nothing is added when the user never pinned a picture`() {
        CustomIconShortcut.update(context, useImage(Color.GREEN))
        CustomIconShortcut.update(context, AppIconSelection(AppIconPreset.INK))

        assertTrue(shortcuts.pinnedShortcuts.isEmpty())
        assertTrue(shortcuts.dynamicShortcuts.isEmpty())
    }

    private fun pinnedImage(): String? = shortcuts.pinnedShortcuts.single().extras?.getString("image")

    private fun useImage(color: Int): AppIconSelection {
        val staged = AppIconStore.stageCustomImage(context) { file ->
            val bitmap = createBitmap(32, 32).apply { eraseColor(color) }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        AppIconStore.useStagedImage(context, staged)
        return AppIconStore.current(context)
    }
}
