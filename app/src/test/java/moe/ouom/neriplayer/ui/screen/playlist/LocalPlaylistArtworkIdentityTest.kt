package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.data.local.storage.LocalAssetInvalidationBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LocalPlaylistArtworkIdentityTest {
    @Test
    fun `only the song whose files changed gets a new artwork key`() {
        val changed = localPlaylistArtworkIdentityKey("artwork-identity-a", COVER)
        val untouched = localPlaylistArtworkIdentityKey("artwork-identity-b", COVER)

        LocalAssetInvalidationBus.bumpSong("artwork-identity-a")

        assertNotEquals(changed, localPlaylistArtworkIdentityKey("artwork-identity-a", COVER))
        assertEquals(untouched, localPlaylistArtworkIdentityKey("artwork-identity-b", COVER))
        assertNotEquals(untouched, localPlaylistArtworkIdentityKey("artwork-identity-b", null))
    }

    private companion object {
        const val COVER = "https://example.com/cover"
    }
}
