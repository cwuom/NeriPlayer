package moe.ouom.neriplayer.core.appicon

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.AdaptiveIconDrawable
import androidx.appcompat.content.res.AppCompatResources
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.activity.AppHostActivity
import moe.ouom.neriplayer.activity.splashThemeRes
import moe.ouom.neriplayer.common.appicon.AppIconPreset
import moe.ouom.neriplayer.common.appicon.AppIconSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class LauncherIconEntriesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val packageManager: PackageManager = context.packageManager

    @Test
    fun `every preset has a launcher entry with its own icon`() {
        val entries = launcherEntries(PackageManager.MATCH_DISABLED_COMPONENTS).associateBy { it.activityInfo.name }

        assertEquals(AppIconPreset.entries.map(LauncherIconEntries::componentClassName).toSet(), entries.keys)
        AppIconPreset.entries.forEach { preset ->
            val entry = entries.getValue(LauncherIconEntries.componentClassName(preset)).activityInfo
            assertEquals(AppHostActivity::class.java.name, entry.targetActivity)
            val expected = preset.launcherIconRes.takeIf { it != 0 } ?: context.applicationInfo.icon
            assertEquals(preset.id, expected, entry.iconResource)
        }
    }

    // 33 起一次提交全部改动，更早的系统逐个启停
    @Test
    @Config(sdk = [28, 35])
    fun `switching leaves exactly one launcher entry`() {
        assertEnabled(AppIconPreset.CLASSIC)
        (AppIconPreset.entries + AppIconPreset.CLASSIC).zipWithNext().forEach { (_, next) ->
            assertTrue(LauncherIconEntries.needsSwitch(context, next))
            assertTrue(LauncherIconEntries.apply(context, next))
            assertEnabled(next)
            assertFalse(LauncherIconEntries.needsSwitch(context, next))
        }
    }

    @Test
    fun `main screen stays reachable after the default entry is disabled`() {
        LauncherIconEntries.apply(context, AppIconPreset.INK)

        assertNotNull(packageManager.resolveActivity(Intent(context, AppHostActivity::class.java), 0))
    }

    @Test
    fun `every preset draws and has its own splash and notification icon`() {
        AppIconPreset.entries.forEach { preset ->
            val icon = preset.launcherIconRes.takeIf { it != 0 } ?: context.applicationInfo.icon
            assertTrue(preset.id, AppCompatResources.getDrawable(context, icon) is AdaptiveIconDrawable)
            assertNotNull(preset.id, AppCompatResources.getDrawable(context, preset.notificationIconRes))
        }
        val count = AppIconPreset.entries.size
        assertEquals(count, AppIconPreset.entries.map { splashThemeRes(AppIconSelection(it)) }.distinct().size)
        assertEquals(count, AppIconPreset.entries.map { it.notificationIconRes }.distinct().size)
    }

    private fun assertEnabled(preset: AppIconPreset) {
        assertEquals(
            listOf(LauncherIconEntries.componentClassName(preset)),
            launcherEntries(0).map { it.activityInfo.name }
        )
    }

    private fun launcherEntries(flags: Int): List<ResolveInfo> = packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName),
        flags
    )
}
