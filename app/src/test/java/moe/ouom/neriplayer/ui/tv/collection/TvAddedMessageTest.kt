package moe.ouom.neriplayer.ui.tv.collection

import java.io.IOException
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.Assert.assertEquals
import org.junit.Test

class TvAddedMessageTest {
    @Test
    fun saysWhetherTheSongWasReallyAdded() {
        assertEquals(AppR.string.playlist_import_done_appended, tvAddedMessage(Result.success(TvAdded("Songs", 1))))
        assertEquals(CoreCommonR.string.server_playlist_already_added, tvAddedMessage(Result.success(TvAdded("Songs", 0))))
        assertEquals(CoreCommonR.string.server_action_failed, tvAddedMessage(Result.failure(IOException())))
    }
}
