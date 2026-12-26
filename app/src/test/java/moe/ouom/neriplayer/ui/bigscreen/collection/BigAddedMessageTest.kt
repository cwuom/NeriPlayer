package moe.ouom.neriplayer.ui.bigscreen.collection

import java.io.IOException
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.Assert.assertEquals
import org.junit.Test

class BigAddedMessageTest {
    @Test
    fun saysWhetherTheSongWasReallyAdded() {
        assertEquals(AppR.string.playlist_import_done_appended, bigAddedMessage(Result.success(1)))
        assertEquals(CoreCommonR.string.server_playlist_already_added, bigAddedMessage(Result.success(0)))
        assertEquals(CoreCommonR.string.server_action_failed, bigAddedMessage(Result.failure(IOException())))
    }
}
