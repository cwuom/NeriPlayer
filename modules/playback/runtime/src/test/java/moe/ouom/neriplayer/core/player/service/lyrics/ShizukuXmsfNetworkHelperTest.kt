package moe.ouom.neriplayer.core.player.service.lyrics

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.DeadSystemException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ShizukuXmsfNetworkHelperTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val rules = mutableListOf<Boolean>()
    private var denied: Boolean? = false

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

    @Test
    fun `a restriction set by another app is neither taken over nor lifted`() = runTest {
        denied = true

        assertTrue(change(context, enabled = false))
        assertFalse(ShizukuXmsfNetworkHelper.isMarkedBlocked(context))
        assertTrue(change(context, enabled = true))

        assertTrue(rules.isEmpty())
    }

    @Test
    fun `systems that cannot report the current rule are still isolated and restored`() = runTest {
        denied = null

        assertTrue(change(context, enabled = false))
        assertTrue(change(context, enabled = true))

        assertEquals(listOf(false, true), rules)
    }

    @Test
    fun `our own restriction left by a killed process is lifted`() = runTest {
        assertTrue(change(context, enabled = false))
        denied = true

        assertTrue(change(context, enabled = true))

        assertEquals(listOf(false, true), rules)
        assertFalse(ShizukuXmsfNetworkHelper.isMarkedBlocked(context))
    }

    @Test
    fun `only a missing push service clears the marker`() = runTest {
        assertTrue(change(context, enabled = false))

        assertFalse(ShizukuXmsfNetworkHelper.setXmsfNetworkingEnabled(PushLookupContext(context, DeadSystemException()), true))
        assertTrue(ShizukuXmsfNetworkHelper.isMarkedBlocked(context))

        val missing = PackageManager.NameNotFoundException()
        assertFalse(ShizukuXmsfNetworkHelper.setXmsfNetworkingEnabled(PushLookupContext(context, missing), true))
        assertFalse(ShizukuXmsfNetworkHelper.isMarkedBlocked(context))
    }

    @Test
    fun `safe mode restores push only when a previous process left it offline`() = runTest {
        val missing = PushLookupContext(context, PackageManager.NameNotFoundException())
        XiaomiPushRecovery.restore(missing)
        assertEquals(0, missing.lookups)

        assertTrue(change(context, enabled = false))
        XiaomiPushRecovery.restore(missing)

        assertEquals(1, missing.lookups)
        assertFalse(ShizukuXmsfNetworkHelper.isMarkedBlocked(context))
    }

    private suspend fun change(context: Context, enabled: Boolean): Boolean =
        ShizukuXmsfNetworkHelper.changeNetworking(context, uid = 1_000, enabled, isDenied = { denied }) { _, allowed ->
            rules += allowed
        }

    private class PushLookupContext(base: Context, failure: Exception) : ContextWrapper(base) {
        private val packages = mock(PackageManager::class.java) { throw failure }

        override fun getApplicationContext(): Context = this

        var lookups = 0
            private set

        override fun getPackageManager(): PackageManager = packages.also { lookups++ }
    }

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
