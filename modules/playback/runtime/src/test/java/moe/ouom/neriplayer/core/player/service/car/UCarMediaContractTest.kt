package moe.ouom.neriplayer.core.player.service.car

import android.os.BadParcelableException
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class UCarMediaContractTest {
    @Test
    fun `collect state is published only for songs that can be collected directly`() {
        assertNull(ucarCollectState(canToggleFavorite = false, favorite = false))
        assertNull(ucarCollectState(canToggleFavorite = false, favorite = true))
        assertEquals("0", ucarCollectState(canToggleFavorite = true, favorite = false))
        assertEquals("1", ucarCollectState(canToggleFavorite = true, favorite = true))
    }

    @Test
    fun `the host names a target state so a repeated request never flips the favorite back`() {
        // 已知的收藏状态可能还没跟上前一次请求，目标不能随它变化
        assertEquals(true, ucarCollectTarget("1", favorite = false))
        assertEquals(true, ucarCollectTarget("1", favorite = true))
        assertEquals(false, ucarCollectTarget("0", favorite = true))
        assertEquals(false, ucarCollectTarget("0", favorite = false))
    }

    @Test
    fun `a request without a target toggles once and an unknown target is ignored`() {
        assertEquals(true, ucarCollectTarget(null, favorite = false))
        assertEquals(false, ucarCollectTarget(null, favorite = true))
        assertNull(ucarCollectTarget("true", favorite = false))
        assertNull(ucarCollectTarget("", favorite = true))
    }

    @Test
    fun `the requested state is read from the host extras and unreadable extras carry no target`() {
        val extras = mock(Bundle::class.java)
        `when`(extras.getString(UCAR_EXTRA_COLLECT_STATE)).thenReturn("1")
        assertEquals("1", ucarRequestedCollectState(extras))

        val broken = mock(Bundle::class.java)
        `when`(broken.getString(UCAR_EXTRA_COLLECT_STATE)).thenThrow(BadParcelableException("foreign class"))
        assertNull(ucarRequestedCollectState(broken))
        assertNull(ucarRequestedCollectState(null))
    }

    @Test
    fun `keys match the ucar host contract`() {
        assertEquals("ucar.media.metadata.COLLECT_STATE", UCAR_METADATA_COLLECT_STATE)
        assertEquals("ucar.media.action.COLLECT", UCAR_ACTION_COLLECT)
        assertEquals("ucar.media.bundle.COLLECT_STATE", UCAR_EXTRA_COLLECT_STATE)
    }
}
