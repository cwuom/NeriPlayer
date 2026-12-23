package moe.ouom.neriplayer.core.player.service.lyrics

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ShizukuXmsfNetworkHelperTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val rules = mutableListOf<Boolean>()

    @Test
    fun `xiaomi push stays online when the recovery marker cannot be saved`() = runTest {
        assertFalse(change(FullDiskContext(context), enabled = false))

        assertTrue(rules.isEmpty())
    }

    @Test
    fun `the marker is saved before the block and removed after the restore`() = runTest {
        assertTrue(change(context, enabled = false))
        assertTrue(ShizukuXmsfNetworkHelper.isMarkedBlocked(context))

        assertTrue(change(context, enabled = true))
        assertFalse(ShizukuXmsfNetworkHelper.isMarkedBlocked(context))
        assertEquals(listOf(false, true), rules)
    }

    private suspend fun change(context: Context, enabled: Boolean): Boolean =
        ShizukuXmsfNetworkHelper.changeNetworking(context, uid = 1_000, enabled) { _, allowed -> rules += allowed }

    private class FullDiskContext(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val real = super.getSharedPreferences(name, mode)
            return object : SharedPreferences by real {
                override fun edit(): SharedPreferences.Editor = FullDiskEditor(real.edit())
            }
        }
    }

    private class FullDiskEditor(private val real: SharedPreferences.Editor) : SharedPreferences.Editor by real {
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = this

        override fun commit(): Boolean = false
    }
}
