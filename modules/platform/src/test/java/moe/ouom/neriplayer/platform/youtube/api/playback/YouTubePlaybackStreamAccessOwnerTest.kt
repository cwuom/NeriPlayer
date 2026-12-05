package moe.ouom.neriplayer.platform.youtube.api.playback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlaybackBootstrap
import moe.ouom.neriplayer.platform.youtube.api.potoken.YouTubeGvsPoTokenSession
import moe.ouom.neriplayer.platform.youtube.api.potoken.YouTubePoTokenProvider
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubePlaybackStreamAccessOwnerTest {
    private val owner = YouTubePlaybackStreamAccessOwner(
        okHttpClient = OkHttpClient(),
        poTokenProvider = null,
        scope = CoroutineScope(Dispatchers.Unconfined)
    )

    @Test
    fun `diagnostic itag retains only numeric stream identifiers`() {
        val stream = "https://rr1---sn.googlevideo.com/videoplayback?source=youtube"
        assertEquals("234", diagnosticItag("$stream&itag=234"))
        assertEquals("<unknown>", diagnosticItag("$stream&itag=234bad"))
        assertEquals("<unknown>", diagnosticItag(stream))
    }

    @Test
    fun `prefetch is needed for tokenless manifest but not for embedded token`() {
        assertFalse(owner.shouldPrefetchWebRemixPoToken(JSONObject("{}")))
        assertTrue(owner.shouldPrefetchWebRemixPoToken(streaming("""
            {"hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo"}
        """)))
        assertFalse(owner.shouldPrefetchWebRemixPoToken(streaming("""
            {"hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/pot/token"}
        """)))
    }

    @Test
    fun `prefetch scans audio formats and ignores non audio or already tokenized streams`() {
        assertFalse(owner.shouldPrefetchWebRemixPoToken(streaming("""
            {"adaptiveFormats":[
              {"mimeType":"video/mp4","url":"https://rr1---sn.googlevideo.com/videoplayback?source=youtube"},
              {"mimeType":"audio/mp4","url":"https://rr1---sn.googlevideo.com/videoplayback?source=youtube&pot=existing"}
            ]}
        """)))
        assertTrue(owner.shouldPrefetchWebRemixPoToken(streaming("""
            {"adaptiveFormats":[{"mimeType":"audio/mp4; codecs=aac","url":"https://rr1---sn.googlevideo.com/videoplayback?source=youtube"}]}
        """)))
        assertTrue(owner.shouldPrefetchWebRemixPoToken(streaming("""
            {"formats":[{"mimeType":"audio/webm","signatureCipher":"url=encoded"}]}
        """)))
        assertFalse(owner.shouldPrefetchWebRemixPoToken(streaming("""
            {"formats":[{"mimeType":"audio/webm","url":"https://example.org/audio.webm"}]}
        """)))
    }

    @Test
    fun `missing po token without a prefetch is reported as empty`() = runBlocking {
        val result = owner.resolveMissingWebRemixPoToken("demo", prefetchedPoToken = null, awaitLateToken = true)

        assertNull(result.token)
        assertEquals(YouTubePoTokenUnavailableReason.EMPTY, result.unavailableReason)
    }

    @Test
    fun `provider that already returned blank is reported as empty`() = runBlocking {
        listOf(true, false).forEach { awaitLateToken ->
            val result = owner.resolveMissingWebRemixPoToken(
                "demo",
                prefetchedPoToken = CompletableDeferred(" "),
                awaitLateToken = awaitLateToken
            )

            assertNull("awaitLateToken=$awaitLateToken", result.token)
            assertEquals(
                "awaitLateToken=$awaitLateToken",
                YouTubePoTokenUnavailableReason.EMPTY,
                result.unavailableReason
            )
        }
    }

    @Test
    fun `late token is recovered only while a retry can still use it`() = runBlocking {
        val recovered = owner.resolveMissingWebRemixPoToken(
            "demo",
            prefetchedPoToken = CompletableDeferred("late-token"),
            awaitLateToken = true
        )
        val tooLate = owner.resolveMissingWebRemixPoToken(
            "demo",
            prefetchedPoToken = CompletableDeferred("late-token"),
            awaitLateToken = false
        )

        assertEquals("late-token", recovered.token)
        assertNull(recovered.unavailableReason)
        assertNull(tooLate.token)
        assertEquals(YouTubePoTokenUnavailableReason.TIMEOUT, tooLate.unavailableReason)
    }

    @Test
    fun `pending token without a retry left is a timeout and does not wait`() = runBlocking {
        val startedAtMs = System.currentTimeMillis()

        val result = owner.resolveMissingWebRemixPoToken(
            "demo",
            prefetchedPoToken = CompletableDeferred(),
            awaitLateToken = false
        )

        assertNull(result.token)
        assertEquals(YouTubePoTokenUnavailableReason.TIMEOUT, result.unavailableReason)
        assertTrue(System.currentTimeMillis() - startedAtMs < 500L)
    }

    @Test
    fun `gvs token binds to the bootstrap session and ignores a logged-out DATASYNC_ID`() {
        val loggedIn = bootstrap(loggedIn = true, dataSyncId = "account||session").gvsPoTokenSession()
        // 游客态页面也带 "V…||" 形式的 DATASYNC_ID, 拿它当身份 googlevideo 不认
        val loggedOut = bootstrap(loggedIn = false, dataSyncId = "Vvisitor||").gvsPoTokenSession()

        assertEquals("account||session", loggedIn.identity)
        assertEquals("", loggedOut.dataSyncId)
        assertEquals("visitor", loggedOut.identity)
        assertEquals("203.0.113.7", loggedOut.remoteHost)
    }

    @Test
    fun `tail probe targets the last byte only when the length is known`() {
        assertEquals(3_586_687L, streamTailProbeOffset(3_586_688L))
        assertNull(streamTailProbeOffset(null))
        assertNull(streamTailProbeOffset(1L))
    }

    @Test
    fun `reporting a rejected stream drops the token it carried`() {
        val invalidated = mutableListOf<String>()
        val reportingOwner = YouTubePlaybackStreamAccessOwner(
            okHttpClient = OkHttpClient(),
            poTokenProvider = object : YouTubePoTokenProvider {
                override suspend fun warmSession() = Unit
                override suspend fun getWebRemixGvsPoToken(
                    videoId: String,
                    session: YouTubeGvsPoTokenSession,
                    forceRefresh: Boolean
                ): String? = null
                // 和真实 provider 一样, 空 token 不算作废
                override fun invalidateGvsPoToken(token: String) {
                    if (token.isNotBlank()) invalidated += token
                }
            },
            scope = CoroutineScope(Dispatchers.Unconfined)
        )
        val stream = "https://rr1---sn.googlevideo.com/videoplayback?id=demo&c=WEB_REMIX"
        YouTubeStreamRejections.reset()

        reportingOwner.reportRejectedStream("demo", "$stream&pot=bad-token")
        reportingOwner.reportRejectedStream("demo", stream)

        assertEquals(listOf("bad-token"), invalidated)
        assertEquals(setOf("WEB_REMIX"), YouTubeStreamRejections.deprioritizedClients("demo"))
        YouTubeStreamRejections.reset()
    }

    private fun bootstrap(loggedIn: Boolean, dataSyncId: String) = YouTubePlaybackBootstrap(
        apiKey = "api-key",
        webRemixClientVersion = "1.0",
        visitorData = "visitor",
        playerJsUrl = "https://player/base.js",
        authFingerprint = "fingerprint",
        sessionIndex = "0",
        userAgent = "ua",
        remoteHost = "203.0.113.7",
        signatureTimestamp = 20655,
        appInstallData = "",
        coldConfigData = "",
        coldHashData = "",
        hotHashData = "",
        deviceExperimentId = "",
        rolloutToken = "",
        dataSyncId = dataSyncId,
        delegatedSessionId = "",
        userSessionId = "",
        loggedIn = loggedIn,
        fetchedAtMs = 0L
    )

    private fun streaming(data: String): JSONObject = JSONObject("""{"streamingData":$data}""")
}
