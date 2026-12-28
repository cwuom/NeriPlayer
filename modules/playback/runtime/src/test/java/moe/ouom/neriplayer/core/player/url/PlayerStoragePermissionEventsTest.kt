package moe.ouom.neriplayer.core.player.url

import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.StoragePermissionFallback
import moe.ouom.neriplayer.data.model.playback.StoragePermissionScope
import moe.ouom.neriplayer.data.model.playback.storage.PlayerLocalPlaybackResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerStoragePermissionEventsTest {

    @Test
    fun `local permission event keeps the lost reference and drops blank values`() {
        val reference = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2Fa.flac"
        assertEquals(
            PlayerEvent.StoragePermissionLost(StoragePermissionScope.LOCAL_MEDIA, StoragePermissionFallback.SKIPPED, reference),
            localStoragePermissionLostEvent(" $reference ", StoragePermissionFallback.SKIPPED)
        )
        assertEquals(null, localStoragePermissionLostEvent("  ", StoragePermissionFallback.STREAMING).reference)
    }

    @Test
    fun `download directory permission event always reports the streaming fallback`() {
        assertEquals(
            PlayerEvent.StoragePermissionLost(StoragePermissionScope.DOWNLOAD_DIRECTORY, StoragePermissionFallback.STREAMING),
            downloadDirectoryPermissionLostEvent()
        )
    }

    @Test
    fun `only lost grants are treated as permission failures`() {
        assertTrue(PlayerLocalPlaybackResolution.PermissionLost("denied").isPermissionLost())
        assertFalse(PlayerLocalPlaybackResolution.TemporarilyUnavailable("busy").isPermissionLost())
        assertFalse(PlayerLocalPlaybackResolution.Missing.isPermissionLost())
    }
}
