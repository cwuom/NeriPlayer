package moe.ouom.neriplayer.ui.screen.playlist

import moe.ouom.neriplayer.data.local.storage.LocalAssetInvalidationBus
import moe.ouom.neriplayer.core.player.cache.imageCacheKeyFallsBackToUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun `songs that share a cover share one decoded image until their own files change`() {
        val untouched = localPlaylistArtworkImageKey("artwork-image-a", COVER)
        assertEquals(untouched, localPlaylistArtworkImageKey("artwork-image-b", COVER))
        assertNotEquals(untouched, localPlaylistArtworkImageKey("artwork-image-a", "$COVER/other"))
        // 离线时要靠最后一段找回原图
        assertTrue(imageCacheKeyFallsBackToUrl(untouched, COVER))

        LocalAssetInvalidationBus.bumpSong("artwork-image-a")

        val changed = localPlaylistArtworkImageKey("artwork-image-a", COVER)
        assertNotEquals(untouched, changed)
        assertTrue(imageCacheKeyFallsBackToUrl(changed, COVER))
        assertEquals(untouched, localPlaylistArtworkImageKey("artwork-image-b", COVER))
    }

    private companion object {
        const val COVER = "https://example.com/cover"
    }
}
