package moe.ouom.neriplayer.activity

import moe.ouom.neriplayer.data.model.extension.ModAction
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.StoragePermissionFallback
import moe.ouom.neriplayer.data.model.playback.StoragePermissionScope
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerEventPresentationTest {

    @Test
    fun `login prompts and errors stay modal while notices auto dismiss`() {
        assertEquals(
            PlayerEventPresentation.Dialog("login"),
            playerEventPresentation(PlayerEvent.ShowLoginPrompt("login"))
        )
        assertEquals(
            PlayerEventPresentation.Dialog("failed"),
            playerEventPresentation(PlayerEvent.ShowError("failed"))
        )
        assertEquals(
            PlayerEventPresentation.Notice("preview only"),
            playerEventPresentation(PlayerEvent.ShowNotice("preview only"))
        )
    }

    @Test
    fun `a button of a mod stays next to its message`() {
        val action = ModAction("a.b", login = true)
        assertEquals(PlayerEventPresentation.ModDialog("failed", action), playerEventPresentation(PlayerEvent.ShowError("failed", action)))
        assertEquals(PlayerEventPresentation.Notice("preview only", action), playerEventPresentation(PlayerEvent.ShowNotice("preview only", action)))
    }

    @Test
    fun `playback blocked by USB exclusive offers a way to continue`() {
        assertEquals(
            PlayerEventPresentation.UsbExclusiveBlocked("no device"),
            playerEventPresentation(PlayerEvent.UsbExclusivePlaybackBlocked("no device"))
        )
    }

    @Test
    fun `lost storage grants use the dedicated reauthorization prompt`() {
        val event = PlayerEvent.StoragePermissionLost(
            StoragePermissionScope.LOCAL_MEDIA,
            StoragePermissionFallback.SKIPPED,
            "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        )
        assertEquals(PlayerEventPresentation.StoragePermission(event), playerEventPresentation(event))
    }
}
