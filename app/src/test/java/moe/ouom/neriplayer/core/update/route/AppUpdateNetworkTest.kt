package moe.ouom.neriplayer.core.update.route

import java.io.IOException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertPathValidatorException.BasicReason
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import javax.net.ssl.SSLHandshakeException
import moe.ouom.neriplayer.core.update.AppUpdateError
import org.junit.Assert.assertEquals
import org.junit.Test

class AppUpdateNetworkTest {
    @Test
    fun `no connection is not a GitHub problem`() {
        assertEquals(AppUpdateError.Offline, AppUpdateError.Network.refine(IOException(), isConnected = false))
        assertEquals(AppUpdateError.Offline, AppUpdateError.ProxyUnreachable.refine(IOException(), isConnected = false))
        assertEquals(AppUpdateError.Network, AppUpdateError.Network.refine(IOException(), isConnected = true))
    }

    @Test
    fun `a wrong clock is told apart from a blocked connection`() {
        listOf(
            CertificateExpiredException(),
            CertificateNotYetValidException(),
            CertPathValidatorException("timestamp", null, null, -1, BasicReason.NOT_YET_VALID)
        ).forEach { cause ->
            assertEquals(cause.toString(), AppUpdateError.Clock, AppUpdateError.Network.refine(handshake(cause), isConnected = true))
        }
        listOf(CertPathValidatorException("untrusted"), IOException("connection reset")).forEach { cause ->
            assertEquals(cause.toString(), AppUpdateError.Network, AppUpdateError.Network.refine(handshake(cause), isConnected = true))
        }
    }

    @Test
    fun `other failures keep their own reason`() {
        assertEquals(AppUpdateError.Storage, AppUpdateError.Storage.refine(IOException(), isConnected = false))
        assertEquals(AppUpdateError.RateLimited, AppUpdateError.RateLimited.refine(IOException(), isConnected = false))
    }

    private fun handshake(cause: Throwable) = IOException("wrapped", SSLHandshakeException("failed").apply { initCause(cause) })
}
