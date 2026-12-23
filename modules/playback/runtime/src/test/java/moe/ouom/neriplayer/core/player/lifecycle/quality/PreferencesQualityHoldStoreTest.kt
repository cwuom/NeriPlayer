package moe.ouom.neriplayer.core.player.lifecycle.quality

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PreferencesQualityHoldStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `a record older than the installation does not count`() {
        val hold = QualityHold(setOf("exhigh", "standard"), sinceMs = 5_000L)
        store(installedAt = 1_000L).save(PlaybackAudioSource.NETEASE, hold)

        assertEquals(hold, store(installedAt = 5_000L).load(PlaybackAudioSource.NETEASE))
        assertNull(store(installedAt = 5_001L).load(PlaybackAudioSource.NETEASE))
        assertNull(store(installedAt = 0L).load(PlaybackAudioSource.BILIBILI))
    }

    private fun store(installedAt: Long): QualityHoldStore {
        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).firstInstallTime = installedAt
        return PreferencesQualityHoldStore(context)
    }
}
