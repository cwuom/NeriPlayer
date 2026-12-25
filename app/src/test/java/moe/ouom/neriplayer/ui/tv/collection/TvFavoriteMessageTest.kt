package moe.ouom.neriplayer.ui.tv.collection

import java.io.IOException
import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.Assert.assertEquals
import org.junit.Test

class TvFavoriteMessageTest {
    @Test
    fun `the message follows what was written`() {
        assertEquals(CoreCommonR.string.favorite_added, tvFavoriteMessage(Result.success(true)))
        assertEquals(CoreCommonR.string.favorite_removed, tvFavoriteMessage(Result.success(false)))
        assertEquals(CoreCommonR.string.server_action_failed, tvFavoriteMessage(Result.failure(IOException("disk full"))))
    }
}
