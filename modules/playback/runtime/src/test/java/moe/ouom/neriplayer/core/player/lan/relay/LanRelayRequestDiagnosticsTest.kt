package moe.ouom.neriplayer.core.player.lan.relay

import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LanRelayRequestDiagnosticsTest {
    @Test fun youtubeFailuresDescribeAccessAndRangeWithoutLoggingCredentials() {
        val request = Request.Builder()
            .url("https://rr1---sn-example.googlevideo.com/videoplayback?c=WEB_REMIX&pot=private-value&sig=private-signature")
            .header("Range", "bytes=0-").header("Cookie", "SID=private-cookie").build()
        val context = relayRequestContext(request)
        assertEquals("provider=youtube client=WEB_REMIX hasPoToken=true range=open", context)
        assertFalse(context.contains("private"))
        assertFalse(context.contains("https"))
    }

    @Test fun boundedProbesAndMissingTokensRemainDistinguishable() {
        val request = Request.Builder()
            .url("https://rr1---sn-example.googlevideo.com/videoplayback?c=WEB_REMIX")
            .header("Range", "bytes=0-1048575").build()
        assertEquals("provider=youtube client=WEB_REMIX hasPoToken=false range=bounded", relayRequestContext(request))
    }

    @Test fun arbitraryClientParametersAndOtherProvidersDoNotEnterTheLog() {
        val request = Request.Builder()
            .url("https://rr1---sn-example.googlevideo.com/videoplayback?c=private-value").build()
        assertEquals("provider=youtube client=OTHER hasPoToken=false range=none", relayRequestContext(request))
        val other = request.newBuilder().url("https://cdn.example/audio?token=private-value").build()
        assertEquals("provider=other range=none", relayRequestContext(other))
    }
}
