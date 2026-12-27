package moe.ouom.neriplayer.network.http

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import okhttp3.internal.http2.ErrorCode
import okhttp3.internal.http2.StreamResetException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkExceptionsTest {

    @Test
    fun `cancelled or refused stream resets are transient`() {
        assertTrue(StreamResetException(ErrorCode.REFUSED_STREAM).isTransientHttp2StreamReset())
        assertTrue(StreamResetException(ErrorCode.CANCEL).isTransientHttp2StreamReset())
        assertTrue(IOException("Stream Was Reset: refused_stream").isTransientHttp2StreamReset())
    }

    @Test
    fun `other resets and plain failures are not transient`() {
        assertFalse(StreamResetException(ErrorCode.PROTOCOL_ERROR).isTransientHttp2StreamReset())
        assertFalse(IOException("stream was reset: INTERNAL_ERROR").isTransientHttp2StreamReset())
        assertFalse(IOException("CANCEL").isTransientHttp2StreamReset())
        assertFalse(IOException().isTransientHttp2StreamReset())
    }

    @Test
    fun `causes and suppressed failures are searched`() {
        val wrapped = IllegalStateException("wrapper", IOException("stream was reset: CANCEL"))
        val suppressed = IOException("outer").apply {
            addSuppressed(IOException("unrelated"))
            addSuppressed(StreamResetException(ErrorCode.REFUSED_STREAM))
        }

        assertTrue(wrapped.isTransientHttp2StreamReset())
        assertTrue(suppressed.isTransientHttp2StreamReset())
    }

    @Test
    fun `a request is known to be unsent only when no attempt ever connected`() {
        val everyAddressRefused = ConnectException("second address").apply { addSuppressed(ConnectException("first address")) }
        val reconnectRefused = ConnectException("refused").apply { addSuppressed(IOException("unexpected end of stream")) }

        for (unsent in listOf(UnknownHostException("host"), ConnectException("refused"), everyAddressRefused)) {
            assertTrue("$unsent", unsent.isConnectionNeverMade())
        }
        for (maybeSent in listOf(SocketTimeoutException("timeout"), IOException("reset"), reconnectRefused)) {
            assertFalse("$maybeSent", maybeSent.isConnectionNeverMade())
        }
    }

    @Test
    fun `cause cycles terminate without a match`() {
        val first = IOException("first")
        val second = IOException("second", first)
        first.initCause(second)
        first.addSuppressed(second)

        assertFalse(first.isTransientHttp2StreamReset())
    }
}
