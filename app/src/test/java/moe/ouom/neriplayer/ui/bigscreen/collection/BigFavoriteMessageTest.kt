package moe.ouom.neriplayer.ui.bigscreen.collection

import java.io.IOException
import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.Assert.assertEquals
import org.junit.Test

class BigFavoriteMessageTest {
    @Test
    fun `the message follows what was written`() {
        assertEquals(CoreCommonR.string.favorite_added, bigFavoriteMessage(Result.success(true)))
        assertEquals(CoreCommonR.string.favorite_removed, bigFavoriteMessage(Result.success(false)))
        assertEquals(CoreCommonR.string.server_action_failed, bigFavoriteMessage(Result.failure(IOException("disk full"))))
    }
}
