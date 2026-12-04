package moe.ouom.neriplayer.data.local.media

import moe.ouom.neriplayer.core.player.download.cover.AudioDownloadCoverCoordinator
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalMediaDownloadCoverNamingTest {
    @Test
    fun `local cover sidecar naming matches downloaded cover naming`() {
        val baseName = "Artist - Song - netease"
        val stableKey = "1|netease|"

        assertEquals(
            AudioDownloadCoverCoordinator.buildCoverSidecarFileName(baseName, stableKey),
            LocalMediaSupport.localCoverSidecarName(
                baseName = baseName,
                extension = "jpg",
                stableIdentityKey = stableKey
            )
        )
    }
}
