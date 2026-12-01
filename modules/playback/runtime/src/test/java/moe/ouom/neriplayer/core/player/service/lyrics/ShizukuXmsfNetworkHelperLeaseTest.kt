package moe.ouom.neriplayer.core.player.service.lyrics

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Robolectric 里没有安装 XMSF，恢复路径会走"未安装即视为已恢复"的分支 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ShizukuXmsfNetworkHelperLeaseTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun markBlockedByEarlierProcess() {
        context.getSharedPreferences("xiaomi_super_island_xmsf", Context.MODE_PRIVATE)
            .edit(commit = true) { putBoolean("xmsf_networking_blocked", true) }
    }

    @After
    fun releaseLease() = runBlocking {
        ShizukuXmsfNetworkHelper.setXmsfNetworkingEnabled(context, true)
        Unit
    }

    @Test
    fun `an alarm after process death restores a cut nobody renews`() = runBlocking {
        markBlockedByEarlierProcess()

        ShizukuXmsfNetworkHelper.restoreAfterLeaseExpiry(context, nowElapsedMs = 5_000L)

        assertFalse(ShizukuXmsfNetworkHelper.isMarkedBlocked(context))
    }

    @Test
    fun `a lease that is still renewed keeps the cut until it expires`() = runBlocking {
        val now = 1_000_000L
        ShizukuXmsfNetworkHelper.renewLease(context, now)
        markBlockedByEarlierProcess()

        ShizukuXmsfNetworkHelper.restoreAfterLeaseExpiry(context, now + 1_000L)
        assertTrue(ShizukuXmsfNetworkHelper.isMarkedBlocked(context))

        ShizukuXmsfNetworkHelper.restoreAfterLeaseExpiry(context, now + XmsfNetworkLease.DEFAULT_DURATION_MS)
        assertFalse(ShizukuXmsfNetworkHelper.isMarkedBlocked(context))
    }
}
