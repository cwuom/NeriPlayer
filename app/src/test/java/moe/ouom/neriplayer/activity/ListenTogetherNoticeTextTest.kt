package moe.ouom.neriplayer.activity

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.api.ltw.http.LISTEN_TOGETHER_SERVER_UNCONFIRMED_REASON
import moe.ouom.neriplayer.api.ltw.reconnect.LISTEN_TOGETHER_RECONNECT_EXHAUSTED_REASON
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.R as AppR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ListenTogetherNoticeTextTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `room notices with arguments keep the raw payload after the code`() {
        assertEquals(
            context.resources.getQuantityString(
                AppR.plurals.listen_together_notice_controller_offline,
                3,
                3
            ),
            context.listenTogetherDisplayMessage("controller_offline:3")
        )
        assertEquals(
            context.resources.getQuantityString(
                AppR.plurals.listen_together_notice_controller_offline,
                10,
                10
            ),
            context.listenTogetherDisplayMessage("controller_offline:soon")
        )
        assertEquals(
            context.getString(CoreCommonR.string.listen_together_notice_member_joined, " Alice"),
            context.listenTogetherDisplayMessage("member_joined: Alice")
        )
        assertEquals(
            context.getString(CoreCommonR.string.listen_together_notice_member_left, "Bob"),
            context.listenTogetherDisplayMessage("member_left:Bob")
        )
    }

    @Test
    fun `server reasons and transport errors map to localized messages`() {
        assertEquals(
            context.getString(CoreCommonR.string.listen_together_error_reconnect_exhausted),
            context.listenTogetherDisplayMessage(LISTEN_TOGETHER_RECONNECT_EXHAUSTED_REASON)
        )
        assertEquals(
            context.getString(CoreCommonR.string.listen_together_error_server_unconfirmed),
            context.listenTogetherDisplayMessage(LISTEN_TOGETHER_SERVER_UNCONFIRMED_REASON)
        )
        assertEquals(
            context.getString(CoreCommonR.string.listen_together_notice_controller_left),
            context.listenTogetherDisplayMessage(" Controller_Left ")
        )
        assertEquals(
            context.getString(CoreCommonR.string.listen_together_notice_room_closed),
            context.listenTogetherDisplayMessage("controller_timeout")
        )
        assertEquals(
            context.getString(CoreCommonR.string.listen_together_error_unauthorized),
            context.listenTogetherDisplayMessage("join failed (HTTP=401)")
        )
        assertEquals(
            context.getString(CoreCommonR.string.listen_together_error_room_not_found),
            context.listenTogetherDisplayMessage("Room not initialized")
        )
        assertEquals(
            context.getString(CoreCommonR.string.listen_together_error_reconnecting),
            context.listenTogetherDisplayMessage("Listen Together reconnect pending")
        )
        assertEquals("plain text", context.listenTogetherDisplayMessage("  plain text  "))
    }

    @Test
    fun `leave action is offered only for room loss messages`() {
        assertTrue(
            context.shouldOfferListenTogetherLeaveAction(
                context.getString(CoreCommonR.string.listen_together_notice_room_closed)
            )
        )
        assertTrue(
            context.shouldOfferListenTogetherLeaveAction(
                context.getString(CoreCommonR.string.listen_together_error_rejoining)
            )
        )
        assertFalse(context.shouldOfferListenTogetherLeaveAction("plain text"))
    }
}
