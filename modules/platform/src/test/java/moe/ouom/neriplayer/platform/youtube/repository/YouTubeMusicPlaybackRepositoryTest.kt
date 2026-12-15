package moe.ouom.neriplayer.platform.youtube.repository

import java.io.IOException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.platform.youtube.api.challenge.NewPipeFallbackTracker
import moe.ouom.neriplayer.platform.youtube.api.challenge.YouTubeStreamingCipherResolver
import moe.ouom.neriplayer.data.model.youtube.auth.YOUTUBE_MUSIC_ORIGIN
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType
import moe.ouom.neriplayer.platform.youtube.api.playback.YouTubePoTokenUnavailableException
import moe.ouom.neriplayer.platform.youtube.api.playback.YouTubePoTokenUnavailableReason
import moe.ouom.neriplayer.platform.youtube.api.playback.YouTubeStreamRejections
import moe.ouom.neriplayer.platform.youtube.api.playback.satisfiesYouTubePlaybackQuality
import moe.ouom.neriplayer.platform.youtube.api.potoken.YouTubeGvsPoTokenSession
import moe.ouom.neriplayer.platform.youtube.api.potoken.YouTubePoTokenProvider
import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_PLAYER_TV_CLIENT_NAME
import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME
import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME
import moe.ouom.neriplayer.platform.youtube.api.transport.resolveAuthorizationHeader
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class YouTubeMusicPlaybackRepositoryTest {

    private val repository = YouTubeMusicPlaybackRepository(OkHttpClient())

    @Before
    fun resetNewPipeFallbackTracker() {
        NewPipeFallbackTracker.reset()
    }

    @Before
    fun resetStreamRejections() {
        // 进程级的被拒记录不能在用例之间串
        YouTubeStreamRejections.reset()
    }

    private class FakePoTokenProvider(
        private val queuedTokens: MutableList<String?> = mutableListOf(),
        private val delayMs: Long = 0L,
        private val warmSessionDelayMs: Long = 0L,
        private val gvsTokenResultGate: CompletableDeferred<String?>? = null
    ) : YouTubePoTokenProvider {
        val forceRefreshCalls = mutableListOf<Boolean>()
        val gvsTokenCalls = AtomicInteger(0)
        val gvsTokenCompletions = AtomicInteger(0)
        val gvsTokenCancellations = AtomicInteger(0)
        var warmSessionCount = 0

        override suspend fun warmSession(): Boolean? {
            warmSessionCount += 1
            if (warmSessionDelayMs > 0L) {
                delay(warmSessionDelayMs.milliseconds)
            }
            return true
        }

        val sessions = mutableListOf<YouTubeGvsPoTokenSession>()
        val invalidatedTokens = mutableListOf<String>()

        override suspend fun getWebRemixGvsPoToken(
            videoId: String,
            session: YouTubeGvsPoTokenSession,
            forceRefresh: Boolean
        ): String? {
            gvsTokenCalls.incrementAndGet()
            sessions += session
            forceRefreshCalls += forceRefresh
            return try {
                val token = gvsTokenResultGate?.await() ?: run {
                    if (delayMs > 0L) {
                        delay(delayMs.milliseconds)
                    }
                    if (queuedTokens.isEmpty()) {
                        null
                    } else {
                        queuedTokens.removeAt(0)
                    }
                }
                token.also {
                    gvsTokenCompletions.incrementAndGet()
                }
            } catch (error: CancellationException) {
                gvsTokenCancellations.incrementAndGet()
                throw error
            }
        }

        override fun invalidateGvsPoToken(token: String) {
            invalidatedTokens += token
        }
    }

    @Test
    fun getBestPlayableAudio_usesInjectedCipherResolverForPlayerApiDirectStream() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "appInstallData":"app-install-123",
              "coldConfigData":"cold-config-123",
              "SERIALIZED_COLD_HASH_DATA":"cold-hash-123",
              "SERIALIZED_HOT_HASH_DATA":"hot-hash-123",
              "deviceExperimentId":"device-exp-123",
              "rolloutToken":"rollout-token-123"
            });
            </script>
            </html>
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val webRemixPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "signatureCipher":"url=https%3A%2F%2Frr1---sn.googlevideo.com%2Fvideoplayback%3Fid%3Daudio-cipher%26n%3Dobfuscated-n&sp=sig&s=encrypted-signature",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            if (request.header("X-YouTube-Client-Name") == "67") {
                                webRemixPlayerResponse to "application/json; charset=utf-8"
                            } else {
                                blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val poTokenProvider = FakePoTokenProvider(mutableListOf("po-token-should-not-be-used"))
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider,
            streamingCipherResolverFactory = { _ ->
                object : YouTubeStreamingCipherResolver {
                    override fun resolveSignature(encryptedSignature: String): String? {
                        return if (encryptedSignature == "encrypted-signature") {
                            "resolved-signature"
                        } else {
                            null
                        }
                    }

                    override fun resolveStreamingUrl(url: String): String {
                        return url.replace("obfuscated-n", "resolved-n")
                    }
                }
            }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.DIRECT, playableAudio?.streamType)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=audio-cipher&n=resolved-n&sig=resolved-signature",
            playableAudio?.url
        )
        assertEquals(223_041L, playableAudio?.durationMs)
        assertTrue(
            requests.none { request ->
                request.url.host == "www.youtube.com" &&
                    request.url.encodedPath.contains("/watch")
            }
        )
    }

    @Test
    fun kickoffPlayableAudioPrefetch_reusesInflightResolutionForImmediatePlayback() = runBlocking {
        val bootstrapRequestCount = AtomicInteger(0)
        val playerRequestCount = AtomicInteger(0)
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29"
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/mp4; codecs=\"mp4a.40.2\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-prefetch",
                    "bitrate":128000,
                    "audioSampleRate":"44100",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapRequestCount.incrementAndGet()
                            Thread.sleep(120)
                            bootstrapHtml to "text/html; charset=utf-8"
                        }

                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            playerRequestCount.incrementAndGet()
                            Thread.sleep(200)
                            webRemixPlayerResponse to "application/json; charset=utf-8"
                        }

                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        playbackRepository.kickoffPlayableAudioPrefetch(
            videoId = "prefetch-video",
            preferredQualityOverride = "very_high",
            requireDirect = true,
            preferM4a = true
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "prefetch-video",
            preferredQualityOverride = "very_high",
            requireDirect = true,
            preferM4a = true
        )

        assertNotNull(playableAudio)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=audio-prefetch",
            playableAudio?.url
        )
        assertEquals(1, bootstrapRequestCount.get())
        assertEquals(1, playerRequestCount.get())
    }

    @Test
    fun getBestPlayableAudio_canBypassInflightResolutionForDownloadRefresh() = runBlocking {
        val playerRequestCount = AtomicInteger(0)
        val firstPlayerRequestEntered = CountDownLatch(1)
        val releaseFirstPlayerRequest = CountDownLatch(1)
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29"
            });
            </script>
            </html>
        """.trimIndent()

        fun playerResponse(index: Int): String = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/mp4; codecs=\"mp4a.40.2\"",
                    "url":"https://example.com/audio-$index.m4a",
                    "bitrate":128000,
                    "audioSampleRate":"44100",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }

                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            val requestIndex = playerRequestCount.incrementAndGet()
                            if (requestIndex == 1) {
                                firstPlayerRequestEntered.countDown()
                                assertTrue(releaseFirstPlayerRequest.await(2, TimeUnit.SECONDS))
                            }
                            playerResponse(requestIndex) to "application/json; charset=utf-8"
                        }

                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        try {
            playbackRepository.kickoffPlayableAudioPrefetch(
                videoId = "download-video",
                preferredQualityOverride = "very_high",
                requireDirect = true,
                preferM4a = true
            )

            assertTrue(firstPlayerRequestEntered.await(2, TimeUnit.SECONDS))

            val playableAudio = withTimeout(2_000.milliseconds) {
                playbackRepository.getBestPlayableAudio(
                    videoId = "download-video",
                    preferredQualityOverride = "very_high",
                    forceRefresh = true,
                    requireDirect = true,
                    preferM4a = true,
                    shareInFlight = false
                )
            }

            assertNotNull(playableAudio)
            assertEquals("https://example.com/audio-2.m4a", playableAudio?.url)
            assertEquals(2, playerRequestCount.get())
        } finally {
            releaseFirstPlayerRequest.countDown()
        }
    }

    @Test
    fun getBestPlayableAudio_sharesInflightBootstrapAcrossConcurrentVideos() = runBlocking {
        val bootstrapRequestCount = AtomicInteger(0)
        val playerRequestCount = AtomicInteger(0)
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val directResponseA = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/mp4; codecs=\"mp4a.40.2\"",
                    "url":"https://example.com/audio-a.m4a",
                    "bitrate":128000,
                    "audioSampleRate":"44100",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val directResponseB = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://example.com/audio-b.webm",
                    "bitrate":160000,
                    "audioSampleRate":"48000",
                    "approxDurationMs":"180000"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"180"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapRequestCount.incrementAndGet()
                            Thread.sleep(150)
                            bootstrapHtml to "text/html; charset=utf-8"
                        }

                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            playerRequestCount.incrementAndGet()
                            val requestBody = Buffer().apply {
                                request.body?.writeTo(this)
                            }.readUtf8()
                            if (requestBody.contains("\"videoId\":\"video-a\"")) {
                                directResponseA to "application/json; charset=utf-8"
                            } else {
                                directResponseB to "application/json; charset=utf-8"
                            }
                        }

                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        val first = async {
            playbackRepository.getBestPlayableAudio(videoId = "video-a")
        }
        val second = async {
            playbackRepository.getBestPlayableAudio(videoId = "video-b")
        }

        assertEquals("https://example.com/audio-a.m4a", first.await()?.url)
        assertEquals("https://example.com/audio-b.webm", second.await()?.url)
        assertEquals(1, bootstrapRequestCount.get())
        assertEquals(2, playerRequestCount.get())
    }

    @Test
    fun getBestPlayableAudio_doesNotWaitForPlayerJsWhenBootstrapHasNoSts() = runBlocking {
        val playerJsEntered = CountDownLatch(1)
        val releasePlayerJs = CountDownLatch(1)
        val playerJsRequestCount = AtomicInteger(0)
        val playerRequestCount = AtomicInteger(0)
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/deferred-sts-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29"
            });
            </script>
            </html>
        """.trimIndent()
        val playerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/mp4; codecs=\"mp4a.40.2\"",
                    "url":"https://example.com/audio-deferred.m4a",
                    "bitrate":128000,
                    "audioSampleRate":"44100",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath == "/s/player/deferred-sts-player/base.js" -> {
                            playerJsRequestCount.incrementAndGet()
                            playerJsEntered.countDown()
                            assertTrue(releasePlayerJs.await(2, TimeUnit.SECONDS))
                            "var playerConfig = {signatureTimestamp: 20529};" to
                                "application/javascript; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            playerRequestCount.incrementAndGet()
                            playerResponse to "application/json; charset=utf-8"
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        try {
            val playback = async(Dispatchers.Default) {
                playbackRepository.getBestPlayableAudio(videoId = "deferred-sts-video")
            }
            val playableAudio = withTimeout(1_500.milliseconds) { playback.await() }

            assertNotNull(playableAudio)
            assertEquals("https://example.com/audio-deferred.m4a", playableAudio?.url)
            assertEquals(1, playerRequestCount.get())
            assertTrue(playerJsEntered.await(1, TimeUnit.SECONDS))
            assertEquals(1, playerJsRequestCount.get())
        } finally {
            releasePlayerJs.countDown()
        }
    }

    @Test
    fun getBestPlayableAudio_tvRequestUsesYoutubeHostAndPlayerJsSignatureTimestampFallback() = runBlocking {
        val scriptRequest = CompletableDeferred<okhttp3.Request>()
        val tvRequest = CompletableDeferred<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "USER_SESSION_ID":"user-session-123",
              "LOGGED_IN":true
            });
            </script>
            </html>
        """.trimIndent()
        val playerJs = """
            var ytPlayerConfig = {
              signatureTimestamp: 20529
            };
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val tvPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/mp4; codecs=\"mp4a.40.2\"",
                    "signatureCipher":"url=https%3A%2F%2Frr1---sn.googlevideo.com%2Fvideoplayback%3Fid%3Dtv-audio%26n%3Dobfuscated-n&sp=sig&s=encrypted-signature",
                    "bitrate":130588,
                    "audioSampleRate":"44100",
                    "contentLength":"3611036",
                    "approxDurationMs":"223074"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath == "/s/player/test-player/base.js" -> {
                            scriptRequest.complete(request)
                            playerJs to "application/javascript; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            when (request.header("X-YouTube-Client-Name")) {
                                "67" -> blockedPlayerResponse to "application/json; charset=utf-8"
                                "7" -> {
                                    tvRequest.complete(request)
                                    tvPlayerResponse to "application/json; charset=utf-8"
                                }
                                else -> blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val poTokenProvider = FakePoTokenProvider(mutableListOf("po-token-should-not-be-used"))
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider,
            streamingCipherResolverFactory = { _ ->
                object : YouTubeStreamingCipherResolver {
                    override fun resolveSignature(encryptedSignature: String): String? {
                        return if (encryptedSignature == "encrypted-signature") {
                            "resolved-signature"
                        } else {
                            null
                        }
                    }

                    override fun resolveStreamingUrl(url: String): String {
                        return url.replace("obfuscated-n", "resolved-n")
                    }
                }
            }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.DIRECT, playableAudio?.streamType)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=tv-audio&n=resolved-n&sig=resolved-signature",
            playableAudio?.url
        )

        withTimeout(5_000.milliseconds) {
            assertEquals("music.youtube.com", scriptRequest.await().url.host)
            assertEquals("www.youtube.com", tvRequest.await().url.host)
        }
    }

    @Test
    fun getBestPlayableAudio_webRemixDirectStreamAppendsPoToken() = runBlocking {
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "appInstallData":"app-install-123",
              "coldConfigData":"cold-config-123",
              "coldHashData":"cold-hash-123",
              "hotHashData":"hot-hash-123",
              "deviceExperimentId":"device-exp-123",
              "rolloutToken":"rollout-token-123"
            });
            </script>
            </html>
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val webRemixPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-direct&source=youtube&n=resolved-n&sig=resolved-signature",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            if (request.header("X-YouTube-Client-Name") == "67") {
                                webRemixPlayerResponse to "application/json; charset=utf-8"
                            } else {
                                blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val poTokenProvider = FakePoTokenProvider(mutableListOf("po-token-123"))
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider,
            streamingCipherResolverFactory = { _ ->
                object : YouTubeStreamingCipherResolver {
                    override fun resolveSignature(encryptedSignature: String): String? = null

                    override fun resolveStreamingUrl(url: String): String = url
                }
            }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = false
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.DIRECT, playableAudio?.streamType)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=audio-direct&source=youtube&n=resolved-n&sig=resolved-signature&pot=po-token-123",
            playableAudio?.url
        )
        assertEquals(listOf(false), poTokenProvider.forceRefreshCalls)
    }

    @Test
    fun getBestPlayableAudio_forceRefreshRequestsFreshPoToken() = runBlocking {
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val webRemixPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-direct&source=youtube&n=resolved-n&sig=resolved-signature",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            if (request.header("X-YouTube-Client-Name") == "67") {
                                webRemixPlayerResponse to "application/json; charset=utf-8"
                            } else {
                                blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val poTokenProvider = FakePoTokenProvider(
            mutableListOf("po-token-1", "po-token-2")
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider,
            streamingCipherResolverFactory = { _ ->
                object : YouTubeStreamingCipherResolver {
                    override fun resolveSignature(encryptedSignature: String): String? = null

                    override fun resolveStreamingUrl(url: String): String = url
                }
            }
        )

        val firstPlayableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = false
        )
        val refreshedPlayableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )

        assertNotNull(firstPlayableAudio)
        assertNotNull(refreshedPlayableAudio)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=audio-direct&source=youtube&n=resolved-n&sig=resolved-signature&pot=po-token-1",
            firstPlayableAudio?.url
        )
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=audio-direct&source=youtube&n=resolved-n&sig=resolved-signature&pot=po-token-2",
            refreshedPlayableAudio?.url
        )
        assertEquals(listOf(false, true), poTokenProvider.forceRefreshCalls)
    }

    @Test
    fun getBestPlayableAudio_usesWebRemixPoTokenForAuthenticatedAutomaticMode() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "appInstallData":"app-install-123",
              "coldConfigData":"cold-config-123",
              "coldHashData":"cold-hash-123",
              "hotHashData":"hot-hash-123",
              "deviceExperimentId":"device-exp-123",
              "rolloutToken":"rollout-token-123"
            });
            </script>
            </html>
        """.trimIndent()
        val tvDirectPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-tv&source=youtube&c=TVHTML5&n=resolved-tv&sig=tv-signature",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val webRemixDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-web-remix&source=youtube&c=WEB_REMIX&n=resolved-web&sig=web-signature",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            when (request.header("X-YouTube-Client-Name")) {
                                "67" -> webRemixDirectResponse to "application/json; charset=utf-8"
                                "7" -> tvDirectPlayerResponse to "application/json; charset=utf-8"
                                else -> """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}""" to "application/json; charset=utf-8"
                            }
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val poTokenProvider = FakePoTokenProvider(mutableListOf("po-token-1"))
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider,
            streamingCipherResolverFactory = { _ ->
                object : YouTubeStreamingCipherResolver {
                    override fun resolveSignature(encryptedSignature: String): String? {
                        return if (encryptedSignature == "encrypted-signature") {
                            "resolved-signature"
                        } else {
                            null
                        }
                    }

                    override fun resolveStreamingUrl(url: String): String {
                        return url.replace("obfuscated-n", "resolved-n")
                    }
                }
            }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.DIRECT, playableAudio?.streamType)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=audio-web-remix&source=youtube&c=WEB_REMIX&n=resolved-web&sig=web-signature&pot=po-token-1",
            playableAudio?.url
        )
        val playerClientIds = requests
            .filter { it.url.encodedPath.contains("/youtubei/v1/player") }
            .map { it.header("X-YouTube-Client-Name") }
        assertEquals(
            listOf("67"),
            playerClientIds
        )
        assertFalse(
            playerClientIds.contains("62")
        )
        assertEquals(listOf(true), poTokenProvider.forceRefreshCalls)
    }

    @Test
    fun getBestPlayableAudio_skipsMissingPotWebRemixDirectAndFallsBackToTv() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-web-remix-missing-pot&source=youtube&c=WEB_REMIX&n=resolved-web&sig=web-signature",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val tvDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-tv-fallback&source=youtube&c=TVHTML5",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    when {
                        request.url.host == "rr1---sn.googlevideo.com" -> {
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(206)
                                .message("Partial Content")
                                .body("x".toResponseBody("application/octet-stream".toMediaType()))
                                .build()
                        }
                        else -> {
                            val body = when {
                                request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                                    bootstrapHtml to "text/html; charset=utf-8"
                                }
                                request.url.encodedPath.contains("/youtubei/v1/player") -> {
                                    when (request.header("X-YouTube-Client-Name")) {
                                        "67" -> webRemixDirectResponse to "application/json; charset=utf-8"
                                        "7" -> tvDirectResponse to "application/json; charset=utf-8"
                                        else -> """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}""" to "application/json; charset=utf-8"
                                    }
                                }
                                else -> "{}" to "application/json; charset=utf-8"
                            }
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(body.first.toResponseBody(body.second.toMediaType()))
                                .build()
                        }
                    }
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val gvsTokenResultGate = CompletableDeferred<String?>()
        val poTokenProvider = FakePoTokenProvider(
            gvsTokenResultGate = gvsTokenResultGate
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider,
            streamingCipherResolverFactory = { _ ->
                object : YouTubeStreamingCipherResolver {
                    override fun resolveSignature(encryptedSignature: String): String? = null

                    override fun resolveStreamingUrl(url: String): String = url
                }
            }
        )

        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        val playableAudio = try {
            withTimeout(1_000.milliseconds) {
                playbackRepository.getBestPlayableAudio(
                    videoId = "demo-video",
                    forceRefresh = true
                )
            }
        } finally {
            Locale.setDefault(previousLocale)
        }

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.DIRECT, playableAudio?.streamType)
        val selectedUrl = playableAudio?.url?.toHttpUrl()
        assertEquals("audio-tv-fallback", selectedUrl?.queryParameter("id"))
        assertEquals("TVHTML5", selectedUrl?.queryParameter("c"))
        assertFalse(requests.any { it.url.host == "rr1---sn.googlevideo.com" })
        val playerClientIds = requests
            .filter { it.url.encodedPath.contains("/youtubei/v1/player") }
            .map { it.header("X-YouTube-Client-Name") }
        assertEquals(
            listOf("67", "7"),
            playerClientIds
        )
        try {
            withTimeout(1_000.milliseconds) {
                while (poTokenProvider.gvsTokenCalls.get() == 0) {
                    delay(10.milliseconds)
                }
            }
            assertEquals(1, poTokenProvider.gvsTokenCalls.get())
            assertEquals(0, poTokenProvider.gvsTokenCancellations.get())
        } finally {
            gvsTokenResultGate.complete("late-po-token")
        }
        withTimeout(1_000.milliseconds) {
            while (poTokenProvider.gvsTokenCompletions.get() == 0) {
                delay(10.milliseconds)
            }
        }
        assertEquals(1, poTokenProvider.gvsTokenCompletions.get())
        assertEquals(0, poTokenProvider.gvsTokenCancellations.get())
    }

    @Test
    fun getBestPlayableAudio_strictSeekRecoveryAddsPoTokenToWebCreatorFallback() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-web-remix-forbidden&source=youtube&c=WEB_REMIX&n=resolved-web&sig=web-signature",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val webCreatorDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-web-creator-fallback&source=youtube&c=WEB_CREATOR",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    when {
                        request.url.host == "rr1---sn.googlevideo.com" &&
                            request.url.queryParameter("id") == "audio-web-remix-forbidden" -> {
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(403)
                                .message("Forbidden")
                                .body("forbidden".toResponseBody("text/plain".toMediaType()))
                                .build()
                        }
                        // 带 pot 的 WEB_CREATOR 流交出去之前会探一次末尾字节
                        request.url.host == "rr1---sn.googlevideo.com" -> {
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(206)
                                .message("Partial Content")
                                .body("x".toResponseBody("application/octet-stream".toMediaType()))
                                .build()
                        }
                        else -> {
                            val body = when {
                                request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                                    bootstrapHtml to "text/html; charset=utf-8"
                                }
                                request.url.encodedPath.contains("/youtubei/v1/player") -> {
                                    when (request.header("X-YouTube-Client-Name")) {
                                        "67" -> webRemixDirectResponse to "application/json; charset=utf-8"
                                        "62" -> webCreatorDirectResponse to "application/json; charset=utf-8"
                                        else -> """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}""" to "application/json; charset=utf-8"
                                    }
                                }
                                else -> "{}" to "application/json; charset=utf-8"
                            }
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(body.first.toResponseBody(body.second.toMediaType()))
                                .build()
                        }
                    }
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val poTokenProvider = FakePoTokenProvider(
            mutableListOf(null, null, "po-token-creator")
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider,
            streamingCipherResolverFactory = { _ ->
                object : YouTubeStreamingCipherResolver {
                    override fun resolveSignature(encryptedSignature: String): String? = null

                    override fun resolveStreamingUrl(url: String): String = url
                }
            }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true,
            requireDirect = true,
            allowUnverifiedDirectFallback = false
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.DIRECT, playableAudio?.streamType)
        val selectedUrl = playableAudio?.url?.toHttpUrl()
        assertEquals("audio-web-creator-fallback", selectedUrl?.queryParameter("id"))
        assertEquals("WEB_CREATOR", selectedUrl?.queryParameter("c"))
        assertEquals("po-token-creator", selectedUrl?.queryParameter("pot"))
        assertFalse(selectedUrl?.queryParameter("id") == "audio-web-remix-forbidden")
        assertFalse(
            requests.any {
                it.url.host == "rr1---sn.googlevideo.com" &&
                    it.header("Range") == "bytes=0-0"
            }
        )
        val webRemixPlayerRequestIndex = requests.indexOfFirst { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "67"
        }
        val tvPlayerRequestIndex = requests.indexOfFirst { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "7"
        }
        val webCreatorPlayerRequestIndex = requests.indexOfFirst { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "62"
        }
        assertTrue(webRemixPlayerRequestIndex in 0 until tvPlayerRequestIndex)
        assertTrue(tvPlayerRequestIndex in 0 until webCreatorPlayerRequestIndex)
    }

    @Test
    fun getBestPlayableAudio_strictDirectPathRejectsTokenlessWebRemixWithoutRangeProbe() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-web-remix-empty-range&source=youtube&c=WEB_REMIX&n=resolved-web&sig=web-signature",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val tvDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-tv-fallback&source=youtube&c=TVHTML5",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    when {
                        request.url.host == "rr1---sn.googlevideo.com" -> {
                            // 没有 pot 的流开头几个字节照样放行, 0-0 探测看不出后面会 403
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(206)
                                .message("Partial Content")
                                .body("x".toResponseBody("application/octet-stream".toMediaType()))
                                .build()
                        }
                        else -> {
                            val body = when {
                                request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                                    bootstrapHtml to "text/html; charset=utf-8"
                                }
                                request.url.encodedPath.contains("/youtubei/v1/player") -> {
                                    when (request.header("X-YouTube-Client-Name")) {
                                        "67" -> webRemixDirectResponse to "application/json; charset=utf-8"
                                        "7" -> tvDirectResponse to "application/json; charset=utf-8"
                                        else -> """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}""" to "application/json; charset=utf-8"
                                    }
                                }
                                else -> "{}" to "application/json; charset=utf-8"
                            }
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(body.first.toResponseBody(body.second.toMediaType()))
                                .build()
                        }
                    }
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val poTokenProvider = FakePoTokenProvider(mutableListOf())
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider,
            streamingCipherResolverFactory = { _ ->
                object : YouTubeStreamingCipherResolver {
                    override fun resolveSignature(encryptedSignature: String): String? = null

                    override fun resolveStreamingUrl(url: String): String = url
                }
            }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true,
            requireDirect = true
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.DIRECT, playableAudio?.streamType)
        val selectedUrl = playableAudio?.url?.toHttpUrl()
        assertEquals("audio-tv-fallback", selectedUrl?.queryParameter("id"))
        assertEquals("TVHTML5", selectedUrl?.queryParameter("c"))
        assertFalse(selectedUrl?.queryParameter("id") == "audio-web-remix-empty-range")
        assertFalse(requests.any { it.url.host == "rr1---sn.googlevideo.com" })
        val webRemixPlayerRequestIndex = requests.indexOfFirst { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "67"
        }
        val tvPlayerRequestIndex = requests.indexOfFirst { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "7"
        }
        assertTrue(webRemixPlayerRequestIndex in 0 until tvPlayerRequestIndex)
    }

    @Test
    fun getBestPlayableAudio_skipsWebRemixOnRetryAfterEjsCannotResolveDirectStream() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        var bootstrapRequestCount = 0
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixEjsFailureResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "signatureCipher":"url=https%3A%2F%2Frr1---sn.googlevideo.com%2Fvideoplayback%3Fid%3Dweb-remix-ejs-failed%26source%3Dyoutube%26n%3Dobfuscated-n%26sp%3Dsig",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val tvUndecipherableResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{"adaptiveFormats":[]},
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapRequestCount++
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            if (request.header("X-YouTube-Client-Name") == "67") {
                                webRemixEjsFailureResponse to "application/json; charset=utf-8"
                            } else {
                                tvUndecipherableResponse to "application/json; charset=utf-8"
                            }
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            streamingCipherResolverFactory = { _ ->
                object : YouTubeStreamingCipherResolver {
                    override fun resolveSignature(encryptedSignature: String): String? = null

                    override fun resolveStreamingUrl(url: String): String = ""
                }
            }
        )

        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("zh-JP"))
        try {
            playbackRepository.getBestPlayableAudio(
                videoId = "ejs-retry-video",
                forceRefresh = true
            )
        } finally {
            Locale.setDefault(previousLocale)
        }

        val playerRequests = requests.filter {
            it.url.encodedPath.contains("/youtubei/v1/player")
        }
        assertEquals(1, bootstrapRequestCount)
        assertEquals(1, playerRequests.count { it.header("X-YouTube-Client-Name") == "67" })
        assertTrue(playerRequests.count { it.header("X-YouTube-Client-Name") == "7" } >= 2)
    }

    @Test
    fun selectPreferredPlayableAudio_preferM4aPrefersM4aOverHigherBitrateWebmDirect() {
        // #Y3: 跨 client 合并时, 下载路径须把可打标的 m4a 直链硬性优先于更高码率 webm 直链
        val m4aDirect = YouTubePlayableAudio(
            url = "https://rr1---sn.googlevideo.com/videoplayback?id=aac-140",
            durationMs = 223_000L,
            mimeType = "audio/mp4",
            contentLength = 3_606_154L,
            streamType = YouTubePlayableStreamType.DIRECT,
            bitrateKbps = 128,
            sampleRateHz = 44_100
        )
        val webmDirect = YouTubePlayableAudio(
            url = "https://rr1---sn.googlevideo.com/videoplayback?id=opus-251",
            durationMs = 223_000L,
            mimeType = "audio/webm",
            contentLength = 3_830_033L,
            streamType = YouTubePlayableStreamType.DIRECT,
            bitrateKbps = 160,
            sampleRateHz = 48_000
        )

        // 普通播放: 更高码率 webm 胜出
        assertSame(
            webmDirect,
            repository.selectPreferredPlayableAudio(current = m4aDirect, incoming = webmDirect)
        )
        // 下载 preferM4a: m4a 硬性胜出, 与传入方向无关
        assertSame(
            m4aDirect,
            repository.selectPreferredPlayableAudio(
                current = webmDirect,
                incoming = m4aDirect,
                preferM4a = true,
                preferredQualityKey = "very_high"
            )
        )
        assertSame(
            m4aDirect,
            repository.selectPreferredPlayableAudio(
                current = m4aDirect,
                incoming = webmDirect,
                preferM4a = true,
                preferredQualityKey = "very_high"
            )
        )
    }

    @Test
    fun selectPreferredPlayableAudio_prefersDirectOverHls() {
        val directAudio = YouTubePlayableAudio(
            url = "https://rr1---sn.googlevideo.com/videoplayback?id=direct",
            durationMs = 223_000L,
            mimeType = "audio/webm",
            contentLength = 3_500_000L,
            streamType = YouTubePlayableStreamType.DIRECT
        )
        val hlsAudio = YouTubePlayableAudio(
            url = "https://manifest.googlevideo.com/api/manifest/hls_playlist/id/demo/playlist/index.m3u8",
            durationMs = 223_000L,
            mimeType = "application/x-mpegURL",
            contentLength = 3_611_036L,
            streamType = YouTubePlayableStreamType.HLS
        )

        val selected = repository.selectPreferredPlayableAudio(
            current = directAudio,
            incoming = hlsAudio
        )

        assertSame(directAudio, selected)
    }

    @Test
    fun selectPreferredPlayableAudio_prioritizesSelectedQualityBeforeDirect() {
        val lowDirectAudio = YouTubePlayableAudio(
            url = "https://rr1---sn.googlevideo.com/videoplayback?id=direct-low",
            durationMs = 223_000L,
            mimeType = "audio/webm",
            contentLength = 2_100_000L,
            streamType = YouTubePlayableStreamType.DIRECT,
            bitrateKbps = 96,
            sampleRateHz = 48_000
        )
        val highHlsAudio = YouTubePlayableAudio(
            url = "https://manifest.googlevideo.com/api/manifest/hls_playlist/id=high",
            durationMs = 223_000L,
            mimeType = "application/x-mpegURL",
            contentLength = 3_800_000L,
            streamType = YouTubePlayableStreamType.HLS,
            bitrateKbps = 160,
            sampleRateHz = 48_000
        )

        assertFalse(satisfiesYouTubePlaybackQuality(lowDirectAudio, "high"))
        assertTrue(satisfiesYouTubePlaybackQuality(highHlsAudio, "high"))
        assertSame(
            highHlsAudio,
            repository.selectPreferredPlayableAudio(
                current = lowDirectAudio,
                incoming = highHlsAudio,
                preferredQualityKey = "high"
            )
        )
    }

    @Test
    fun selectPreferredPlayableAudio_prefersHigherQualityTvDirectOverLowerQualityWebRemixDirect() {
        val webRemixDirectAudio = YouTubePlayableAudio(
            url = "https://rr1---sn.googlevideo.com/videoplayback?id=web-remix-direct&source=youtube&c=WEB_REMIX&n=resolved-n&sig=resolved-signature&pot=po-token-123",
            durationMs = 223_000L,
            mimeType = "audio/webm",
            contentLength = 3_586_688L,
            streamType = YouTubePlayableStreamType.DIRECT,
            bitrateKbps = 96,
            sampleRateHz = 44_100
        )
        val tvDirectAudio = YouTubePlayableAudio(
            url = "https://rr1---sn.googlevideo.com/videoplayback?id=tv-direct&source=youtube&c=TVHTML5&n=resolved-tv&sig=tv-signature",
            durationMs = 223_000L,
            mimeType = "audio/webm",
            contentLength = 3_611_036L,
            streamType = YouTubePlayableStreamType.DIRECT,
            bitrateKbps = 141,
            sampleRateHz = 48_000
        )

        val selected = repository.selectPreferredPlayableAudio(
            current = webRemixDirectAudio,
            incoming = tvDirectAudio,
            currentClientName = "WEB_REMIX",
            incomingClientName = "TVHTML5"
        )

        assertSame(tvDirectAudio, selected)
    }

    @Test
    fun selectPreferredPlayableAudio_prefersWebRemixDirectAsTieBreakerWhenQualityEquivalent() {
        val webRemixDirectAudio = YouTubePlayableAudio(
            url = "https://rr1---sn.googlevideo.com/videoplayback?id=web-remix-direct&source=youtube&c=WEB_REMIX&pot=po-token-123",
            durationMs = 223_000L,
            mimeType = "audio/webm",
            contentLength = 3_586_688L,
            streamType = YouTubePlayableStreamType.DIRECT,
            bitrateKbps = 141,
            sampleRateHz = 48_000
        )
        val tvDirectAudio = YouTubePlayableAudio(
            url = "https://rr1---sn.googlevideo.com/videoplayback?id=tv-direct&source=youtube&c=TVHTML5",
            durationMs = 223_000L,
            mimeType = "audio/webm",
            contentLength = 3_586_688L,
            streamType = YouTubePlayableStreamType.DIRECT,
            bitrateKbps = 141,
            sampleRateHz = 48_000
        )

        val selected = repository.selectPreferredPlayableAudio(
            current = webRemixDirectAudio,
            incoming = tvDirectAudio,
            currentClientName = "WEB_REMIX",
            incomingClientName = "TVHTML5"
        )

        assertSame(webRemixDirectAudio, selected)
    }

    @Test
    fun selectPreferredPlayableAudio_prefersDirectOverWebRemixHls() {
        val tvDirectAudio = YouTubePlayableAudio(
            url = "https://rr1---sn.googlevideo.com/videoplayback?id=tv-direct&source=youtube&c=TVHTML5",
            durationMs = 223_000L,
            mimeType = "audio/webm",
            contentLength = 3_611_036L,
            streamType = YouTubePlayableStreamType.DIRECT
        )
        val webRemixHlsAudio = YouTubePlayableAudio(
            url = "https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/index.m3u8/pot/po-token-123",
            durationMs = 223_000L,
            mimeType = "application/x-mpegURL",
            contentLength = 3_586_688L,
            streamType = YouTubePlayableStreamType.HLS
        )

        val selected = repository.selectPreferredPlayableAudio(
            current = webRemixHlsAudio,
            incoming = tvDirectAudio,
            currentClientName = "WEB_REMIX",
            incomingClientName = "TVHTML5"
        )

        assertSame(tvDirectAudio, selected)
    }

    @Test
    fun getBestPlayableAudio_fallsBackToWebRemixDirectWithoutFetchingLaterHlsManifest() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val hlsPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/master.m3u8"
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val webRemixDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=web-remix-direct&n=resolved-n&sig=resolved-signature",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val masterManifest = """
            #EXTM3U
            #EXT-X-MEDIA:URI="https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/audio/itag/234/playlist/index.m3u8",TYPE=AUDIO,GROUP-ID="234",NAME="Default"
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            when (request.header("X-YouTube-Client-Name")) {
                                "7" -> hlsPlayerResponse to "application/json; charset=utf-8"
                                "67" -> webRemixDirectResponse to "application/json; charset=utf-8"
                                else -> blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        request.url.host == "manifest.googlevideo.com" -> {
                            masterManifest to "application/x-mpegURL"
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            streamingCipherResolverFactory = { _ ->
                object : YouTubeStreamingCipherResolver {
                    override fun resolveSignature(encryptedSignature: String): String? = null

                    override fun resolveStreamingUrl(url: String): String = url
                }
            }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.DIRECT, playableAudio?.streamType)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=web-remix-direct&n=resolved-n&sig=resolved-signature",
            playableAudio?.url
        )
        val playerClientIds = requests
            .filter { it.url.encodedPath.contains("/youtubei/v1/player") }
            .map { it.header("X-YouTube-Client-Name") }
        assertEquals(
            listOf("67"),
            playerClientIds
        )
        assertTrue(
            requests.none { request -> request.url.host == "manifest.googlevideo.com" }
        )
    }

    @Test
    fun getBestPlayableAudio_prefersLaterTvDirectAndCarriesPoTokenOnBothStreams() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixHlsResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/master.m3u8"
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val tvDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=tv-direct&source=youtube&c=TVHTML5",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val masterManifest = """
            #EXTM3U
            #EXT-X-MEDIA:URI="https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/audio/itag/234/playlist/index.m3u8",TYPE=AUDIO,GROUP-ID="234",NAME="Default"
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            when (request.header("X-YouTube-Client-Name")) {
                                "67" -> webRemixHlsResponse to "application/json; charset=utf-8"
                                "7" -> tvDirectResponse to "application/json; charset=utf-8"
                                else -> blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        request.url.host == "manifest.googlevideo.com" -> {
                            masterManifest to "application/x-mpegURL"
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val poTokenProvider = FakePoTokenProvider(mutableListOf("po-token-123"))
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider,
            streamingCipherResolverFactory = { _ ->
                object : YouTubeStreamingCipherResolver {
                    override fun resolveSignature(encryptedSignature: String): String? = null

                    override fun resolveStreamingUrl(url: String): String = url
                }
            }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.DIRECT, playableAudio?.streamType)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=tv-direct&source=youtube&c=TVHTML5&pot=po-token-123",
            playableAudio?.url
        )
        assertTrue(
            requests.any { request ->
                request.url.host == "manifest.googlevideo.com" &&
                    request.url.toString().contains("po-token-123")
            }
        )
    }

    @Test
    fun getBestPlayableAudio_triesTvFallbackBeforeRefreshingBootstrapWhenWebRemixReturnsUnavailable() = runBlocking {
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("zh-CN"))
        try {
        val requests = mutableListOf<okhttp3.Request>()
        var bootstrapRequestCount = 0
        var webRemixRequestCount = 0
        var tvRequestCount = 0
        val initialBootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-initial",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "LOGGED_IN":true,
              "USER_SESSION_ID":"user-session-123"
            });
            </script>
            </html>
        """.trimIndent()
        val refreshedBootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-refreshed",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "LOGGED_IN":true,
              "USER_SESSION_ID":"user-session-456"
            });
            </script>
            </html>
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"ERROR","reason":"This video is unavailable."}}
        """.trimIndent()
        val tvDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-tv-fallback&source=youtube&c=TVHTML5",
                    "bitrate":140073,
                    "audioSampleRate":"48000",
                    "contentLength":"3830033",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapRequestCount += 1
                            if (bootstrapRequestCount == 1) {
                                initialBootstrapHtml to "text/html; charset=utf-8"
                            } else {
                                refreshedBootstrapHtml to "text/html; charset=utf-8"
                            }
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            if (request.header("X-YouTube-Client-Name") == "67") {
                                webRemixRequestCount += 1
                                blockedPlayerResponse to "application/json; charset=utf-8"
                            } else if (request.header("X-YouTube-Client-Name") == "7") {
                                tvRequestCount += 1
                                tvDirectResponse to "application/json; charset=utf-8"
                            } else {
                                blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = false
        )

        assertNotNull(playableAudio)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=audio-tv-fallback&source=youtube&c=TVHTML5",
            playableAudio?.url
        )
        assertEquals(1, bootstrapRequestCount)
        assertTrue(webRemixRequestCount >= 1)
        assertTrue(tvRequestCount >= 1)
        val firstWebRemixRequestIndex = requests.indexOfFirst { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "67"
        }
        val firstTvRequestIndex = requests.indexOfFirst { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "7"
        }
        assertTrue(firstWebRemixRequestIndex in 0 until firstTvRequestIndex)
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun getBestPlayableAudio_webRemixManifestWithExistingPoToken_skipsRedundantPoTokenFetch() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixHlsResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/master.m3u8?pot=embedded-pot"
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val masterManifest = """
            #EXTM3U
            #EXT-X-MEDIA:URI="https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/audio/itag/234/playlist/index.m3u8",TYPE=AUDIO,GROUP-ID="234",NAME="Default"
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            if (request.header("X-YouTube-Client-Name") == "67") {
                                webRemixHlsResponse to "application/json; charset=utf-8"
                            } else {
                                blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        request.url.host == "manifest.googlevideo.com" -> {
                            masterManifest to "application/x-mpegURL"
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val poTokenProvider = FakePoTokenProvider(mutableListOf("po-token-should-not-be-used"))
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.HLS, playableAudio?.streamType)
        assertEquals(
            "https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/audio/itag/234/playlist/index.m3u8?pot=embedded-pot",
            playableAudio?.url
        )
        assertTrue(poTokenProvider.forceRefreshCalls.isEmpty())
        assertTrue(
            requests.any { request ->
                request.url.host == "manifest.googlevideo.com" &&
                    request.url.toString().contains("pot=embedded-pot")
            }
        )
    }

    @Test
    fun getBestPlayableAudio_slowWebRemixPoTokenFallsBackToTvDirectWithoutRangeProbe() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-web-remix-direct&source=youtube&c=WEB_REMIX&n=resolved-web&sig=web-signature",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val tvDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-tv-fast&source=youtube&c=TVHTML5",
                    "bitrate":140073,
                    "audioSampleRate":"48000",
                    "contentLength":"3830033",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    when {
                        request.url.host == "rr1---sn.googlevideo.com" -> {
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(403)
                                .message("Forbidden")
                                .body("forbidden".toResponseBody("text/plain".toMediaType()))
                                .build()
                        }
                        else -> {
                            val body = when {
                                request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                                    bootstrapHtml to "text/html; charset=utf-8"
                                }
                                request.url.encodedPath.contains("/youtubei/v1/player") -> {
                                    when (request.header("X-YouTube-Client-Name")) {
                                        "67" -> webRemixDirectResponse to "application/json; charset=utf-8"
                                        "7" -> tvDirectResponse to "application/json; charset=utf-8"
                                        else -> """{"playabilityStatus":{"status":"ERROR"}}""" to "application/json; charset=utf-8"
                                    }
                                }
                                else -> "{}" to "application/json; charset=utf-8"
                            }
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(body.first.toResponseBody(body.second.toMediaType()))
                                .build()
                        }
                    }
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val poTokenProvider = FakePoTokenProvider(
            queuedTokens = mutableListOf("late-po-token"),
            delayMs = 1_500L
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider
        )

        val playableAudio = withTimeout(1_200.milliseconds) {
            playbackRepository.getBestPlayableAudio(
                videoId = "demo-video",
                forceRefresh = false
            )
        }

        assertNotNull(playableAudio)
        val selectedUrl = playableAudio?.url?.toHttpUrl()
        assertEquals("audio-tv-fast", selectedUrl?.queryParameter("id"))
        assertEquals("TVHTML5", selectedUrl?.queryParameter("c"))
        assertFalse(selectedUrl?.queryParameter("id") == "audio-web-remix-direct")
        assertFalse(requests.any { it.url.host == "rr1---sn.googlevideo.com" })
        assertFalse(poTokenProvider.forceRefreshCalls.any { it })
        val firstWebRemixRequestIndex = requests.indexOfFirst { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "67"
        }
        val firstTvRequestIndex = requests.indexOfFirst { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "7"
        }
        assertTrue(firstWebRemixRequestIndex in 0 until firstTvRequestIndex)
    }

    @Test
    fun getBestPlayableAudio_fallsBackWithoutRangeProbeWhenMissingPotWebRemixWouldThrowIOException() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-web-remix-io-failure&source=youtube&c=WEB_REMIX&n=resolved-web&sig=web-signature",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val tvDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-tv-fallback&source=youtube&c=TVHTML5",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    when {
                        request.url.host == "rr1---sn.googlevideo.com" -> {
                            throw IOException("range verifier failed")
                        }
                        else -> {
                            val body = when {
                                request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                                    bootstrapHtml to "text/html; charset=utf-8"
                                }
                                request.url.encodedPath.contains("/youtubei/v1/player") -> {
                                    when (request.header("X-YouTube-Client-Name")) {
                                        "67" -> webRemixDirectResponse to "application/json; charset=utf-8"
                                        "7" -> tvDirectResponse to "application/json; charset=utf-8"
                                        else -> """{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}""" to "application/json; charset=utf-8"
                                    }
                                }
                                else -> "{}" to "application/json; charset=utf-8"
                            }
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(body.first.toResponseBody(body.second.toMediaType()))
                                .build()
                        }
                    }
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val poTokenProvider = FakePoTokenProvider(mutableListOf())
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle },
            poTokenProvider = poTokenProvider
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.DIRECT, playableAudio?.streamType)
        val selectedUrl = playableAudio?.url?.toHttpUrl()
        assertEquals("audio-tv-fallback", selectedUrl?.queryParameter("id"))
        assertEquals("TVHTML5", selectedUrl?.queryParameter("c"))
        assertFalse(selectedUrl?.queryParameter("id") == "audio-web-remix-io-failure")
        assertFalse(requests.any { it.url.host == "rr1---sn.googlevideo.com" })
        val webRemixPlayerRequestIndex = requests.indexOfFirst { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "67"
        }
        val tvPlayerRequestIndex = requests.indexOfFirst { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "7"
        }
        assertTrue(webRemixPlayerRequestIndex in 0 until tvPlayerRequestIndex)
    }

    @Test
    fun getBestPlayableAudio_webRemixRequestCarriesVisitorDataAndStreamHeaders() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "appInstallData":"app-install-123",
              "coldConfigData":"cold-config-123",
              "coldHashData":"cold-hash-123",
              "hotHashData":"hot-hash-123",
              "deviceExperimentId":"device-exp-123",
              "rolloutToken":"rollout-token-123"
            });
            </script>
            </html>
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val webRemixPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/master.m3u8"
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val masterManifest = """
            #EXTM3U
            #EXT-X-MEDIA:URI="https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/audio/itag/234/playlist/index.m3u8",TYPE=AUDIO,GROUP-ID="234",NAME="Default"
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            if (request.header("X-YouTube-Client-Name") == "67") {
                                webRemixPlayerResponse to "application/json; charset=utf-8"
                            } else {
                                blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        request.url.host == "manifest.googlevideo.com" -> {
                            masterManifest to "application/x-mpegURL"
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.HLS, playableAudio?.streamType)
        assertEquals(
            "https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/audio/itag/234/playlist/index.m3u8",
            playableAudio?.url
        )

        val webRemixRequest = requests.first { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "67"
        }
        assertEquals("visitor-data-123", webRemixRequest.header("X-Goog-Visitor-Id"))
        assertEquals("https://music.youtube.com", webRemixRequest.header("Origin"))
        assertEquals("https://music.youtube.com", webRemixRequest.header("X-Origin"))
        assertEquals(
            "https://music.youtube.com/watch?v=demo-video&list=RDAMVMdemo-video",
            webRemixRequest.header("Referer")
        )
        assertEquals("1.20260321.00.00", webRemixRequest.header("X-YouTube-Client-Version"))
        assertEquals("true", webRemixRequest.header("X-YouTube-Bootstrap-Logged-In"))
        assertNull(webRemixRequest.header("X-Browser-Channel"))
        assertNull(webRemixRequest.header("X-Browser-Copyright"))
        assertNull(webRemixRequest.header("X-Browser-Year"))
        assertNull(webRemixRequest.header("X-Browser-Validation"))

        val requestBody = Buffer().apply {
            webRemixRequest.body?.writeTo(this)
        }.readUtf8()
        assertTrue(requestBody.contains("\"visitorData\":\"visitor-data-123\""))
        assertTrue(requestBody.contains("\"clientVersion\":\"1.20260321.00.00\""))
        assertTrue(requestBody.contains("\"clientScreen\":\"WATCH_FULL_SCREEN\""))
        assertTrue(requestBody.contains("\"remoteHost\":\"13.114.209.29\""))
        assertTrue(requestBody.contains("\"playlistId\":\"RDAMVMdemo-video\""))
        assertTrue(requestBody.contains("\"playbackContext\""))
        assertTrue(requestBody.contains("\"signatureTimestamp\":20529"))
        assertTrue(requestBody.contains("\"adSignalsInfo\""))
        assertTrue(requestBody.contains("\"referer\":\"https://music.youtube.com/\""))
        assertTrue(
            requestBody.contains(
                "\"originalUrl\":\"https://music.youtube.com/\""
            )
        )
        assertFalse(requestBody.contains("\"params\":\"igMDCNgE\""))
        assertTrue(requestBody.contains("\"connectionType\":\"CONN_CELLULAR_4G\""))
        assertTrue(requestBody.contains("\"screenWidthPoints\":771"))
        assertTrue(requestBody.contains("\"appInstallData\":\"app-install-123\""))
        assertTrue(requestBody.contains("\"coldConfigData\":\"cold-config-123\""))
        assertTrue(requestBody.contains("\"coldHashData\":\"cold-hash-123\""))
        assertTrue(requestBody.contains("\"hotHashData\":\"hot-hash-123\""))
        assertTrue(requestBody.contains("\"deviceExperimentId\":\"device-exp-123\""))
        assertTrue(requestBody.contains("\"rolloutToken\":\"rollout-token-123\""))
        assertTrue(Regex("\"cpn\":\"[A-Za-z0-9_-]{16}\"").containsMatchIn(requestBody))

        val manifestRequest = requests.first { request ->
            request.url.host == "manifest.googlevideo.com"
        }
        assertEquals("https://music.youtube.com", manifestRequest.header("Origin"))
        assertEquals("https://music.youtube.com/", manifestRequest.header("Referer"))
        assertEquals("RepoUserAgent/1.0", manifestRequest.header("User-Agent"))
        assertTrue(manifestRequest.header("X-Origin").isNullOrBlank())
        assertTrue(manifestRequest.header("X-Goog-AuthUser").isNullOrBlank())
        assertTrue(manifestRequest.header("Authorization").isNullOrBlank())
        assertTrue(manifestRequest.header("Cookie").isNullOrBlank())
    }

    @Test
    fun getBestPlayableAudio_triesTvFallbackBeforeRefreshingBootstrap() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        var bootstrapRequestCount = 0
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "LOGGED_IN":true,
              "USER_SESSION_ID":"user-session-123"
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixBlockedResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val tvPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/mp4; codecs=\"mp4a.40.2\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-tv",
                    "bitrate":130588,
                    "audioSampleRate":"44100",
                    "contentLength":"3611036",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapRequestCount += 1
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") &&
                            request.header("X-YouTube-Client-Name") == "67" -> {
                            webRemixBlockedResponse to "application/json; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") &&
                            request.header("X-YouTube-Client-Name") == "7" &&
                            request.header("User-Agent") ==
                            "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold (unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)" -> {
                            tvPlayerResponse to "application/json; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            blockedPlayerResponse to "application/json; charset=utf-8"
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )

        assertNotNull(playableAudio)
        assertEquals("https://rr1---sn.googlevideo.com/videoplayback?id=audio-tv", playableAudio?.url)
        assertEquals(1, bootstrapRequestCount)

        val tvRequest = requests.first { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "7"
        }
        val tvRequestBody = Buffer().apply {
            tvRequest.body?.writeTo(this)
        }.readUtf8()
        assertEquals("https://www.youtube.com/", tvRequest.header("Referer"))
        assertTrue(tvRequestBody.contains("\"signatureTimestamp\":20529"))
        assertFalse(tvRequestBody.contains("\"referer\":\"https://music.youtube.com/\""))
    }

    @Test
    fun clearAuthBoundCaches_rebuildsPlaybackBootstrapEvenWhenCookieHeaderIsStable() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        var bootstrapRequestCount = 0
        var webRemixPlayerRequestCount = 0
        val guestBootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-guest",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "LOGGED_IN":false
            });
            </script>
            </html>
        """.trimIndent()
        val memberBootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-member",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "USER_SESSION_ID":"user-session-123",
              "LOGGED_IN":true
            });
            </script>
            </html>
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val firstWebRemixPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/mp4; codecs=\"mp4a.40.2\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-guest",
                    "bitrate":128000,
                    "audioSampleRate":"44100",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val secondWebRemixPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/mp4; codecs=\"mp4a.40.2\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-member",
                    "bitrate":128000,
                    "audioSampleRate":"44100",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapRequestCount += 1
                            if (bootstrapRequestCount == 1) {
                                guestBootstrapHtml to "text/html; charset=utf-8"
                            } else {
                                memberBootstrapHtml to "text/html; charset=utf-8"
                            }
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            if (request.header("X-YouTube-Client-Name") == "67") {
                                webRemixPlayerRequestCount += 1
                                if (webRemixPlayerRequestCount == 1) {
                                    firstWebRemixPlayerResponse to "application/json; charset=utf-8"
                                } else {
                                    secondWebRemixPlayerResponse to "application/json; charset=utf-8"
                                }
                            } else {
                                blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        val firstPlayableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )
        playbackRepository.clearAuthBoundCaches()
        val secondPlayableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = false
        )

        assertNotNull(firstPlayableAudio)
        assertNotNull(secondPlayableAudio)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=audio-guest",
            firstPlayableAudio?.url
        )
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=audio-member",
            secondPlayableAudio?.url
        )
        assertEquals(2, bootstrapRequestCount)
        assertEquals(2, webRemixPlayerRequestCount)

        val webRemixRequests = requests.filter { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "67"
        }
        assertEquals(2, webRemixRequests.size)
        assertEquals("visitor-guest", webRemixRequests[0].header("X-Goog-Visitor-Id"))
        assertEquals("visitor-member", webRemixRequests[1].header("X-Goog-Visitor-Id"))
        assertFalse(webRemixRequests[0].header("Authorization").orEmpty().contains("_u"))
        assertTrue(webRemixRequests[1].header("Authorization").orEmpty().contains("_u"))

        val secondRequestBody = Buffer().apply {
            webRemixRequests[1].body?.writeTo(this)
        }.readUtf8()
        assertTrue(secondRequestBody.contains("\"visitorData\":\"visitor-member\""))
        assertTrue(secondRequestBody.contains("\"userInterfaceTheme\":\"USER_INTERFACE_THEME_LIGHT\""))
    }

    @Test
    fun warmBootstrapAsync_prefetchesBootstrapAndWarmsPoTokenSession() {
        val bootstrapRequests = AtomicInteger(0)
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"0",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "LOGGED_IN":true,
              "USER_SESSION_ID":"user-session-123"
            });
            </script>
            </html>
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapRequests.incrementAndGet()
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val poTokenProvider = FakePoTokenProvider()
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = {
                YouTubeAuthBundle(
                    cookieHeader = "SAPISID=sap-value; SID=sid-value",
                    xGoogAuthUser = "0",
                    userAgent = "RepoUserAgent/1.0"
                )
            },
            poTokenProvider = poTokenProvider
        )

        playbackRepository.warmBootstrapAsync()

        var warmed = false
        repeat(100) {
            if (bootstrapRequests.get() > 0) {
                warmed = true
                return@repeat
            }
            Thread.sleep(20)
        }

        assertTrue(warmed)
        assertEquals(1, bootstrapRequests.get())

        var poSessionWarmed = false
        repeat(100) {
            if (poTokenProvider.warmSessionCount > 0) {
                poSessionWarmed = true
                return@repeat
            }
            Thread.sleep(20)
        }

        assertTrue(poSessionWarmed)
        assertEquals(1, poTokenProvider.warmSessionCount)
    }

    @Test
    fun warmBootstrap_doesNotWaitForSlowPoTokenWarmSession() = runBlocking {
        val bootstrapRequests = AtomicInteger(0)
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"0",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "LOGGED_IN":true,
              "USER_SESSION_ID":"user-session-123"
            });
            </script>
            </html>
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapRequests.incrementAndGet()
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val poTokenProvider = FakePoTokenProvider(warmSessionDelayMs = 1_500L)
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = {
                YouTubeAuthBundle(
                    cookieHeader = "SAPISID=sap-value; SID=sid-value",
                    xGoogAuthUser = "0",
                    userAgent = "RepoUserAgent/1.0"
                )
            },
            poTokenProvider = poTokenProvider
        )

        val startedAtMs = System.currentTimeMillis()
        withTimeout(500.milliseconds) {
            playbackRepository.warmBootstrap()
        }

        assertTrue(System.currentTimeMillis() - startedAtMs < 500L)
        assertEquals(1, bootstrapRequests.get())

        var poSessionStarted = false
        repeat(100) {
            if (poTokenProvider.warmSessionCount > 0) {
                poSessionStarted = true
                return@repeat
            }
            Thread.sleep(20)
        }

        assertTrue(poSessionStarted)
        assertEquals(1, poTokenProvider.warmSessionCount)
    }

    @Test
    fun warmBootstrap_startsPoTokenWarmupWhileBootstrapIsInFlight() = runBlocking {
        val bootstrapEntered = CountDownLatch(1)
        val releaseBootstrap = CountDownLatch(1)
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"0",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    if (request.url.host == "music.youtube.com" && request.url.encodedPath == "/") {
                        bootstrapEntered.countDown()
                        assertTrue(releaseBootstrap.await(2, TimeUnit.SECONDS))
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            (if (request.url.host == "music.youtube.com") {
                                bootstrapHtml
                            } else {
                                "{}"
                            }).toResponseBody("text/html; charset=utf-8".toMediaType())
                        )
                        .build()
                }
            )
            .build()

        val poTokenProvider = FakePoTokenProvider()
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { YouTubeAuthBundle() },
            poTokenProvider = poTokenProvider
        )

        val warmTask = async(Dispatchers.IO) { playbackRepository.warmBootstrap() }
        assertTrue(bootstrapEntered.await(2, TimeUnit.SECONDS))
        withTimeout(1_000.milliseconds) {
            while (poTokenProvider.warmSessionCount == 0) {
                delay(10.milliseconds)
            }
        }
        releaseBootstrap.countDown()
        warmTask.await()
        assertEquals(1, poTokenProvider.warmSessionCount)
    }

    @Test
    fun shouldClearAuthBoundCachesForFingerprintChange_skipsInitialFingerprintSync() {
        assertFalse(
            repository.shouldClearAuthBoundCachesForFingerprintChange(
                previousFingerprint = null,
                nextFingerprint = "fingerprint-a"
            )
        )
        assertFalse(
            repository.shouldClearAuthBoundCachesForFingerprintChange(
                previousFingerprint = "fingerprint-a",
                nextFingerprint = "fingerprint-a"
            )
        )
        assertTrue(
            repository.shouldClearAuthBoundCachesForFingerprintChange(
                previousFingerprint = "fingerprint-a",
                nextFingerprint = "fingerprint-b"
            )
        )
    }

    @Test
    fun getBestPlayableAudio_bootstrapAuthRefresh_usesRefreshedAuthHeadersForPlayerRequest() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        val refreshedBootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-refreshed",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"3",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "LOGGED_IN":true,
              "USER_SESSION_ID":"user-session-123"
            });
            </script>
            </html>
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val webRemixPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/mp4; codecs=\"mp4a.40.2\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-refreshed",
                    "bitrate":128000,
                    "audioSampleRate":"44100",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val staleAuth = YouTubeAuthBundle(
            cookieHeader = "SAPISID=stale-sap-value; SID=stale-sid-value",
            xGoogAuthUser = "0",
            userAgent = "RepoUserAgent/1.0"
        )
        val refreshedAuth = YouTubeAuthBundle(
            cookieHeader = "SAPISID=refreshed-sap-value; SID=refreshed-sid-value",
            xGoogAuthUser = "3",
            userAgent = "RepoUserAgent/1.0"
        )
        var authBundle = staleAuth

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val response = when {
                        request.url.encodedPath == "/" &&
                            (request.url.host == "music.youtube.com" ||
                                request.url.host == "www.youtube.com") -> {
                            if (request.header("Cookie").orEmpty().contains("stale-sap-value")) {
                                authBundle = refreshedAuth
                                Response.Builder()
                                    .request(request)
                                    .protocol(Protocol.HTTP_1_1)
                                    .code(403)
                                    .message("Forbidden")
                                    .body("{}".toResponseBody("application/json; charset=utf-8".toMediaType()))
                                    .build()
                            } else {
                                Response.Builder()
                                    .request(request)
                                    .protocol(Protocol.HTTP_1_1)
                                    .code(200)
                                    .message("OK")
                                    .body(
                                        refreshedBootstrapHtml.toResponseBody(
                                            "text/html; charset=utf-8".toMediaType()
                                        )
                                    )
                                    .build()
                            }
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            val body = if (request.header("X-YouTube-Client-Name") == "67") {
                                webRemixPlayerResponse
                            } else {
                                blockedPlayerResponse
                            }
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
                                .build()
                        }
                        else -> {
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("{}".toResponseBody("application/json; charset=utf-8".toMediaType()))
                                .build()
                        }
                    }
                    response
                }
            )
            .build()

        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true
        )

        val webRemixRequest = requireNotNull(
            requests.firstOrNull { request ->
                request.url.encodedPath.contains("/youtubei/v1/player") &&
                    request.header("X-YouTube-Client-Name") == "67"
            }
        ) {
            requests.joinToString(
                prefix = "Missing WEB_REMIX player request. Seen requests: [",
                postfix = "]"
            ) { request ->
                "${request.method} ${request.url} client=${request.header("X-YouTube-Client-Name")}"
            }
        }

        assertNotNull(playableAudio)
        assertEquals("3", webRemixRequest.header("X-Goog-AuthUser"))
        assertTrue(webRemixRequest.header("Cookie").orEmpty().contains("refreshed-sap-value"))
        val authorization = requireNotNull(webRemixRequest.header("Authorization"))
        val authorizationEpochSeconds = Regex("^SAPISIDHASH (\\d+)_")
            .find(authorization)
            ?.groupValues
            ?.getOrNull(1)
            ?.toLongOrNull()
        assertNotNull(authorizationEpochSeconds)
        assertEquals(
            refreshedAuth.resolveAuthorizationHeader(
                origin = YOUTUBE_MUSIC_ORIGIN,
                nowEpochSeconds = authorizationEpochSeconds!!,
                userSessionId = "user-session-123"
            ),
            authorization
        )
    }

    @Test
    fun getBestPlayableAudio_rebuildsBootstrapWhenAuthUserChangesWithSameCookies() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        var bootstrapRequestCount = 0
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-shared",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"0",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "LOGGED_IN":true,
              "USER_SESSION_ID":"user-session-123"
            });
            </script>
            </html>
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val webRemixPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/mp4; codecs=\"mp4a.40.2\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-shared",
                    "bitrate":128000,
                    "audioSampleRate":"44100",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapRequestCount += 1
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            if (request.header("X-YouTube-Client-Name") == "67") {
                                webRemixPlayerResponse to "application/json; charset=utf-8"
                            } else {
                                blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        var authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        playbackRepository.getBestPlayableAudio(videoId = "demo-video-1", forceRefresh = false)
        authBundle = authBundle.copy(xGoogAuthUser = "3")
        playbackRepository.getBestPlayableAudio(videoId = "demo-video-2", forceRefresh = false)

        val webRemixRequests = requests.filter { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "67"
        }

        assertEquals(2, bootstrapRequestCount)
        assertEquals(2, webRemixRequests.size)
        assertEquals("0", webRemixRequests[0].header("X-Goog-AuthUser"))
        assertEquals("3", webRemixRequests[1].header("X-Goog-AuthUser"))
    }

    @Test
    fun getBestPlayableAudio_usesBootstrapSessionIndexWhenStoredAuthUserMissing() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        var bootstrapRequestCount = 0
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-shared",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "LOGGED_IN":true,
              "USER_SESSION_ID":"user-session-123"
            });
            </script>
            </html>
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val webRemixPlayerResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/mp4; codecs=\"mp4a.40.2\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-shared",
                    "bitrate":128000,
                    "audioSampleRate":"44100",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapRequestCount += 1
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            if (request.header("X-YouTube-Client-Name") == "67") {
                                webRemixPlayerResponse to "application/json; charset=utf-8"
                            } else {
                                blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = {
                YouTubeAuthBundle(
                    cookieHeader = "SAPISID=sap-value; SID=sid-value",
                    userAgent = "RepoUserAgent/1.0"
                )
            }
        )

        playbackRepository.getBestPlayableAudio(videoId = "demo-video-1", forceRefresh = false)

        val webRemixRequests = requests.filter { request ->
            request.url.encodedPath.contains("/youtubei/v1/player") &&
                request.header("X-YouTube-Client-Name") == "67"
        }

        assertEquals(1, bootstrapRequestCount)
        assertEquals(1, webRemixRequests.size)
        assertEquals("7", webRemixRequests[0].header("X-Goog-AuthUser"))
    }

    @Test
    fun getBestPlayableAudio_requireDirect_ignoresCachedHlsAndRefetchesDirect() = runBlocking {
        val requests = mutableListOf<okhttp3.Request>()
        var webRemixRequestCount = 0
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixHlsResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/master.m3u8"
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val webRemixDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=web-remix-direct",
                    "bitrate":128646,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()
        val masterManifest = """
            #EXTM3U
            #EXT-X-MEDIA:URI="https://manifest.googlevideo.com/api/manifest/hls_variant/id/demo/playlist/audio/itag/234/playlist/index.m3u8",TYPE=AUDIO,GROUP-ID="234",NAME="Default"
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            when (request.header("X-YouTube-Client-Name")) {
                                "67" -> {
                                    webRemixRequestCount += 1
                                    if (webRemixRequestCount == 1) {
                                        webRemixHlsResponse to "application/json; charset=utf-8"
                                    } else {
                                        webRemixDirectResponse to "application/json; charset=utf-8"
                                    }
                                }
                                else -> blockedPlayerResponse to "application/json; charset=utf-8"
                            }
                        }
                        request.url.host == "manifest.googlevideo.com" -> {
                            masterManifest to "application/x-mpegURL"
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        playbackRepository.prefetchPlayableAudioUrl(
            videoId = "demo-video",
            preferredQualityOverride = "very_high",
            requireDirect = false
        )
        val playableAudio = playbackRepository.getBestPlayableAudio(
            videoId = "demo-video",
            preferredQualityOverride = "very_high",
            requireDirect = true
        )

        assertNotNull(playableAudio)
        assertEquals(YouTubePlayableStreamType.DIRECT, playableAudio?.streamType)
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=web-remix-direct",
            playableAudio?.url
        )
        assertEquals(2, webRemixRequestCount)
        assertTrue(
            requests.any { request -> request.url.host == "manifest.googlevideo.com" }
        )
    }

    @Test
    fun getBestPlayableAudio_propagatesCancellationDuringPlayerProfileFallback() = runBlocking {
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529,
              "LOGGED_IN":true
            });
            </script>
            </html>
        """.trimIndent()
        val blockedPlayerResponse = """
            {"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"blocked"}}
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(bootstrapHtml.toResponseBody("text/html; charset=utf-8".toMediaType()))
                                .build()
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") &&
                            request.header("X-YouTube-Client-Name") == "67" -> {
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(
                                    blockedPlayerResponse.toResponseBody(
                                        "application/json; charset=utf-8".toMediaType()
                                    )
                                )
                                .build()
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") &&
                            request.header("X-YouTube-Client-Name") == "7" -> {
                            throw CancellationException("cancelled during tv player request")
                        }
                        else -> {
                            Response.Builder()
                                .request(request)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("{}".toResponseBody("application/json; charset=utf-8".toMediaType()))
                                .build()
                        }
                    }
                }
            )
            .build()

        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        val playbackRepository = YouTubeMusicPlaybackRepository(
            okHttpClient = client,
            authProvider = { authBundle }
        )

        try {
            playbackRepository.getBestPlayableAudio(
                videoId = "demo-video",
                forceRefresh = true,
                preferM4a = true
            )
            fail("Expected cancellation to be propagated")
        } catch (error: CancellationException) {
            assertEquals("cancelled during tv player request", error.message)
        }
    }

    private class MissingPotFallbackFixture(
        val repository: YouTubeMusicPlaybackRepository,
        val playerRequestClientIds: MutableList<String>,
        val probedStreamIds: List<String>
    )

    /**
     * 复现 #738: WEB_REMIX 回 OK 且 sig/n 已解开但缺 pot, TVHTML5 回 UNPLAYABLE
     *
     * @param playerResponses 以 X-YouTube-Client-Name 为键, 缺省的 client 一律 UNPLAYABLE
     * @param cipherSolved false 时不注入 resolver, n 解不开, 候选被丢弃 (真正的 sig/n 失败)
     * @param onPlayerRequest 每次 player 请求发出前回调, 参数是 client id
     */
    private fun missingPotFallbackFixture(
        poTokenProvider: FakePoTokenProvider,
        playerResponses: Map<String, String> = emptyMap(),
        cipherSolved: Boolean = true,
        tailProbeCode: Int = 206,
        embeddedWebRemixPot: String? = null,
        onPlayerRequest: (String) -> Unit = {}
    ): MissingPotFallbackFixture {
        val bootstrapHtml = """
            <html>
            <script>
            ytcfg.set({
              "INNERTUBE_API_KEY":"test-api-key",
              "INNERTUBE_CLIENT_VERSION":"1.20260321.00.00",
              "VISITOR_DATA":"visitor-data-123",
              "jsUrl":"/s/player/test-player/base.js",
              "SESSION_INDEX":"7",
              "remoteHost":"13.114.209.29",
              "STS":20529
            });
            </script>
            </html>
        """.trimIndent()
        val webRemixDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-web-remix-direct&source=youtube&c=WEB_REMIX&n=resolved-web&sig=web-signature${embeddedWebRemixPot?.let { "&pot=$it" }.orEmpty()}",
                    "bitrate":149000,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val unplayableResponse =
            """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"reload required"}}"""
        val playerRequestClientIds = mutableListOf<String>()
        val probedStreamIds = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    if (request.url.host == "rr1---sn.googlevideo.com") {
                        // 交出去之前只探一次末尾字节; 缺 pot 的 WEB_REMIX 直链直接丢弃, 不该探
                        val tokenlessWebRemix = request.url.queryParameter("pot").isNullOrBlank() &&
                            request.url.queryParameter("c") == YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME
                        if (tokenlessWebRemix || request.header("Range") != "bytes=3586687-3586687") {
                            fail("missing-pot fallback must not probe googlevideo: ${request.url}")
                        }
                        synchronized(probedStreamIds) { probedStreamIds += request.url.queryParameter("id").orEmpty() }
                        return@Interceptor Response.Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(tailProbeCode)
                            .message("Probe")
                            .body("x".toResponseBody("application/octet-stream".toMediaType()))
                            .build()
                    }
                    val body = when {
                        request.url.host == "music.youtube.com" && request.url.encodedPath == "/" -> {
                            bootstrapHtml to "text/html; charset=utf-8"
                        }
                        request.url.encodedPath.contains("/youtubei/v1/player") -> {
                            val clientId = request.header("X-YouTube-Client-Name").orEmpty()
                            synchronized(playerRequestClientIds) { playerRequestClientIds += clientId }
                            onPlayerRequest(clientId)
                            val json = when (clientId) {
                                "67" -> playerResponses["67"] ?: webRemixDirectResponse
                                else -> playerResponses[clientId] ?: unplayableResponse
                            }
                            json to "application/json; charset=utf-8"
                        }
                        else -> "{}" to "application/json; charset=utf-8"
                    }
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.first.toResponseBody(body.second.toMediaType()))
                        .build()
                }
            )
            .build()
        val authBundle = YouTubeAuthBundle(
            cookieHeader = "SAPISID=sap-value; SID=sid-value",
            xGoogAuthUser = "7",
            userAgent = "RepoUserAgent/1.0"
        )
        return MissingPotFallbackFixture(
            repository = YouTubeMusicPlaybackRepository(
                okHttpClient = client,
                authProvider = { authBundle },
                poTokenProvider = poTokenProvider,
                streamingCipherResolverFactory = if (cipherSolved) {
                    { _ ->
                        object : YouTubeStreamingCipherResolver {
                            override fun resolveSignature(encryptedSignature: String): String? =
                                encryptedSignature

                            override fun resolveStreamingUrl(url: String): String = url
                        }
                    }
                } else {
                    null
                }
            ),
            playerRequestClientIds = playerRequestClientIds,
            probedStreamIds = probedStreamIds
        )
    }

    @Test
    fun getBestPlayableAudio_missingPotWebRemixKeepsFallingBackPastTerminalTv() = runBlocking {
        val visionOsDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr2---sn.googlevideo.com/videoplayback?id=audio-visionos-direct&source=youtube&c=VISIONOS",
                    "bitrate":149000,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val fixture = missingPotFallbackFixture(
            poTokenProvider = FakePoTokenProvider(mutableListOf()),
            playerResponses = mapOf("101" to visionOsDirectResponse)
        )

        val playableAudio = fixture.repository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = false
        )

        assertNotNull("player requests=${fixture.playerRequestClientIds}", playableAudio)
        val selectedUrl = playableAudio?.url?.toHttpUrl()
        assertEquals("audio-visionos-direct", selectedUrl?.queryParameter("id"))
        // TV 被拒后只跳过另一个 TV 变体, WEB_CREATOR 与 VISIONOS 仍要问到
        assertEquals(listOf("67", "7", "62", "101"), fixture.playerRequestClientIds.distinct())
        assertEquals(1, fixture.playerRequestClientIds.count { it == "7" })
    }

    @Test
    fun getBestPlayableAudio_retriesWebRemixWithLatePoTokenAfterFallbacksFail() = runBlocking {
        // TV 请求发出时 WEB_REMIX 快路径必然已经放弃, 这时才放出 token, 不靠计时
        val lateToken = CompletableDeferred<String?>()
        val poTokenProvider = FakePoTokenProvider(gvsTokenResultGate = lateToken)
        val fixture = missingPotFallbackFixture(
            poTokenProvider = poTokenProvider,
            onPlayerRequest = { clientId ->
                if (clientId == "7") lateToken.complete("late-po-token")
            }
        )

        val playableAudio = withTimeout(5_000.milliseconds) {
            fixture.repository.getBestPlayableAudio(
                videoId = "demo-video",
                forceRefresh = false
            )
        }

        assertNotNull("player requests=${fixture.playerRequestClientIds}", playableAudio)
        val selectedUrl = playableAudio?.url?.toHttpUrl()
        assertEquals("audio-web-remix-direct", selectedUrl?.queryParameter("id"))
        assertEquals("late-po-token", selectedUrl?.queryParameter("pot"))
        // 复用第一轮已经铸好的 token, 不再强制重铸第二个
        assertEquals(1, poTokenProvider.gvsTokenCalls.get())
        assertFalse(poTokenProvider.forceRefreshCalls.any { it })
        assertEquals("67", fixture.playerRequestClientIds.last())
        assertEquals(2, fixture.playerRequestClientIds.count { it == "67" })
    }

    @Test
    fun getBestPlayableAudio_tailProbeRejectedWebRemixTokenFallsBackToVisionOs() = runBlocking {
        // #852: 只有开头 1MB 放行的 pot 交出去, 下载第一个分片就 403, 播放一分钟左右开始卡
        val poTokenProvider = FakePoTokenProvider(mutableListOf("rejected-token"))
        val fixture = missingPotFallbackFixture(
            poTokenProvider = poTokenProvider,
            playerResponses = mapOf("101" to visionOsDirectResponse()),
            tailProbeCode = 403
        )

        val playableAudio = fixture.repository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true,
            requireDirect = true
        )

        assertEquals(
            "player requests=${fixture.playerRequestClientIds}",
            "audio-visionos-direct",
            playableAudio?.url?.toHttpUrl()?.queryParameter("id")
        )
        assertEquals(listOf("rejected-token"), poTokenProvider.invalidatedTokens)
        assertTrue(
            YouTubeStreamRejections.deprioritizedClients("demo-video")
                .contains(YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME)
        )
    }

    @Test
    fun getBestPlayableAudio_tailProbeAlsoChecksPotAlreadyInPlayerUrl() = runBlocking {
        // 链接自带 pot 时不用新铸, 但一样可能只放行开头 1MB
        val poTokenProvider = FakePoTokenProvider()
        val fixture = missingPotFallbackFixture(
            poTokenProvider = poTokenProvider,
            playerResponses = mapOf("101" to visionOsDirectResponse()),
            tailProbeCode = 403,
            embeddedWebRemixPot = "embedded-token"
        )

        val playableAudio = fixture.repository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true,
            requireDirect = true
        )

        assertEquals(
            "player requests=${fixture.playerRequestClientIds}",
            "audio-visionos-direct",
            playableAudio?.url?.toHttpUrl()?.queryParameter("id")
        )
        assertEquals(listOf("embedded-token"), poTokenProvider.invalidatedTokens)
        // 换 locale 还是同一条带坏 pot 的直链, 不该再请求一次 /player 再探一次
        assertEquals(1, fixture.playerRequestClientIds.count { it == "67" })
    }

    @Test
    fun getBestPlayableAudio_rejectedWebCreatorTokenSkipsItsOtherLocalesAndCoolsDown() = runBlocking {
        // 登录态实测: WEB_CREATOR 也挂会话 GVS token, 被拒后换 locale 再问一遍只是多付一次探测
        val poTokenProvider = FakePoTokenProvider(mutableListOf("rejected-token", "rejected-again", "spare-token"))
        val fixture = missingPotFallbackFixture(
            poTokenProvider = poTokenProvider,
            playerResponses = mapOf("62" to webCreatorDirectResponse(), "101" to visionOsDirectResponse()),
            tailProbeCode = 403
        )

        val playableAudio = fixture.repository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true,
            requireDirect = true
        )

        assertEquals(
            "player requests=${fixture.playerRequestClientIds}",
            "audio-visionos-direct",
            playableAudio?.url?.toHttpUrl()?.queryParameter("id")
        )
        assertEquals("player requests=${fixture.playerRequestClientIds}", 1, fixture.playerRequestClientIds.count { it == "62" })
        // WEB_REMIX 与 WEB_CREATOR 各被拒一次, 已是同一会话 token 连续两次被拒
        assertTrue(YouTubeStreamRejections.isGvsCoolingDown())
    }

    @Test
    fun getBestPlayableAudio_tokenlessWebCreatorRejectedAtTheTailFallsBackToVisionOs() = runBlocking {
        // 登录态冷启动 token 还没铸好: 不带 pot 的 WEB_CREATOR 直链实测放到约 1MB 处 403, 不能不经校验交给播放器
        val fixture = missingPotFallbackFixture(
            poTokenProvider = FakePoTokenProvider(mutableListOf()),
            playerResponses = mapOf("62" to webCreatorDirectResponse(), "101" to visionOsDirectResponse()),
            tailProbeCode = 403
        )

        val playableAudio = withTimeout(5_000.milliseconds) {
            fixture.repository.getBestPlayableAudio(videoId = "demo-video", forceRefresh = false)
        }

        assertEquals(
            "player requests=${fixture.playerRequestClientIds}",
            "audio-visionos-direct",
            playableAudio?.url?.toHttpUrl()?.queryParameter("id")
        )
        assertEquals(listOf("audio-web-creator-direct"), fixture.probedStreamIds)
        // 会话拿不出可用 token 时, 后面的歌先问不需要 token 的 client, 省掉每首几秒的等待和探测
        assertEquals(
            setOf(
                YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME,
                YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME,
                YOUTUBE_PLAYER_TV_CLIENT_NAME
            ),
            YouTubeStreamRejections.deprioritizedClients("another-video")
        )
        // 没带 token 的流被拒说明不了会话 token 不好, 不计入带 token 被拒的冷却
        assertFalse(YouTubeStreamRejections.isGvsCoolingDown())
    }

    @Test
    fun getBestPlayableAudio_visionOsWithoutAudioAheadOfTvDoesNotSkipWebCreator() = runBlocking {
        suspend fun resolve(tokenlessFirst: Boolean): Pair<String?, List<String>> {
            YouTubeStreamRejections.reset()
            if (tokenlessFirst) YouTubeStreamRejections.recordGvsTokenUnavailable()
            val fixture = missingPotFallbackFixture(
                poTokenProvider = FakePoTokenProvider(mutableListOf()),
                playerResponses = mapOf(
                    "101" to """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[]}}""",
                    "67" to """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"reload required"}}""",
                    "62" to webCreatorDirectResponse()
                )
            )
            val audio = withTimeout(5_000.milliseconds) {
                fixture.repository.getBestPlayableAudio(videoId = "demo-video", forceRefresh = false)
            }
            return audio?.url?.toHttpUrl()?.queryParameter("id") to fixture.playerRequestClientIds.toList()
        }

        // 对照: 平时 TV 排在 VISIONOS 前面, TV 被拒时还没有谁 OK 却解不出流
        val (tvFirst, tvFirstRequests) = resolve(tokenlessFirst = false)
        assertEquals("player requests=$tvFirstRequests", "audio-web-creator-direct", tvFirst)
        // tokenless 优先时 VISIONOS 先回 OK 却没有音频, 它不解签名, 不能据此在 TV 被拒后跳过 WEB_CREATOR
        val (visionOsFirst, visionOsFirstRequests) = resolve(tokenlessFirst = true)
        assertEquals("101", visionOsFirstRequests.first())
        assertEquals("player requests=$visionOsFirstRequests", "audio-web-creator-direct", visionOsFirst)
    }

    @Test
    fun getBestPlayableAudio_tokenlessWebCreatorServingItsTailIsStillUsed() = runBlocking {
        val fixture = missingPotFallbackFixture(
            poTokenProvider = FakePoTokenProvider(mutableListOf()),
            playerResponses = mapOf("62" to webCreatorDirectResponse(), "101" to visionOsDirectResponse())
        )

        val playableAudio = withTimeout(5_000.milliseconds) {
            fixture.repository.getBestPlayableAudio(videoId = "demo-video", forceRefresh = false)
        }

        assertEquals(
            "player requests=${fixture.playerRequestClientIds}",
            "audio-web-creator-direct",
            playableAudio?.url?.toHttpUrl()?.queryParameter("id")
        )
        assertEquals(listOf("audio-web-creator-direct"), fixture.probedStreamIds)
    }

    @Test
    fun getBestPlayableAudio_tailProbeAcceptedKeepsTokenizedWebRemix() = runBlocking {
        val poTokenProvider = FakePoTokenProvider(mutableListOf("accepted-token"))
        val fixture = missingPotFallbackFixture(
            poTokenProvider = poTokenProvider,
            playerResponses = mapOf("101" to visionOsDirectResponse())
        )

        val playableAudio = fixture.repository.getBestPlayableAudio(
            videoId = "demo-video",
            forceRefresh = true,
            requireDirect = true
        )

        val selectedUrl = playableAudio?.url?.toHttpUrl()
        assertEquals("audio-web-remix-direct", selectedUrl?.queryParameter("id"))
        assertEquals("accepted-token", selectedUrl?.queryParameter("pot"))
        assertTrue(poTokenProvider.invalidatedTokens.isEmpty())
    }

    @Test
    fun reportRejectedStream_dropsTokenAndCacheAndAsksTokenlessClientFirst() = runBlocking {
        val poTokenProvider = FakePoTokenProvider(mutableListOf("first-token"))
        val fixture = missingPotFallbackFixture(
            poTokenProvider = poTokenProvider,
            playerResponses = mapOf("101" to visionOsDirectResponse())
        )
        val first = fixture.repository.getBestPlayableAudio(videoId = "demo-video", requireDirect = true)
        assertEquals("audio-web-remix-direct", first?.url?.toHttpUrl()?.queryParameter("id"))
        val requestsBeforeReport = fixture.playerRequestClientIds.size

        // 下载拿这条链接撞上 403 之后交回来
        fixture.repository.reportRejectedStream("demo-video", checkNotNull(first).url)
        val second = fixture.repository.getBestPlayableAudio(videoId = "demo-video", requireDirect = true)

        assertEquals(listOf("first-token"), poTokenProvider.invalidatedTokens)
        assertEquals("audio-visionos-direct", second?.url?.toHttpUrl()?.queryParameter("id"))
        // 缓存里的坏链接已经丢掉, 重新解析时先问不需要 token 的 VISIONOS
        assertEquals("101", fixture.playerRequestClientIds.getOrNull(requestsBeforeReport))
    }

    private fun webCreatorDirectResponse(): String = """
        {
          "playabilityStatus":{"status":"OK"},
          "streamingData":{
            "adaptiveFormats":[
              {
                "mimeType":"audio/webm; codecs=\"opus\"",
                "url":"https://rr1---sn.googlevideo.com/videoplayback?id=audio-web-creator-direct&source=youtube&c=WEB_CREATOR",
                "bitrate":149000,
                "audioSampleRate":"48000",
                "contentLength":"3586688",
                "approxDurationMs":"223041"
              }
            ]
          },
          "videoDetails":{"lengthSeconds":"223"}
        }
    """.trimIndent()

    private fun visionOsDirectResponse(): String = """
        {
          "playabilityStatus":{"status":"OK"},
          "streamingData":{
            "adaptiveFormats":[
              {
                "mimeType":"audio/webm; codecs=\"opus\"",
                "url":"https://rr2---sn.googlevideo.com/videoplayback?id=audio-visionos-direct&source=youtube&c=VISIONOS",
                "bitrate":149000,
                "audioSampleRate":"48000",
                "contentLength":"3586688",
                "approxDurationMs":"223041"
              }
            ]
          },
          "videoDetails":{"lengthSeconds":"223"}
        }
    """.trimIndent()

    @Test
    fun getBestPlayableAudio_emptyPoTokenStillStopsRetryAfterTerminalTv() = runBlocking {
        val poTokenProvider = FakePoTokenProvider(mutableListOf())
        val fixture = missingPotFallbackFixture(poTokenProvider = poTokenProvider)

        val error = awaitPoTokenUnavailable(fixture)

        assertEquals(YouTubePoTokenUnavailableReason.EMPTY, error.reason)
        // token 确定拿不到时保持原来的请求预算: 每个 client 只问一轮, 不再整轮重试
        assertEquals(1, fixture.playerRequestClientIds.count { it == "67" })
        assertEquals(1, fixture.playerRequestClientIds.count { it == "7" })
        assertEquals(1, poTokenProvider.gvsTokenCalls.get())
    }

    @Test
    fun getBestPlayableAudio_cipherFailureStillAsksTokenlessClientsAfterTerminalTv() = runBlocking {
        val visionOsDirectResponse = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {
                    "mimeType":"audio/webm; codecs=\"opus\"",
                    "url":"https://rr2---sn.googlevideo.com/videoplayback?id=audio-visionos-direct&source=youtube&c=VISIONOS",
                    "bitrate":149000,
                    "audioSampleRate":"48000",
                    "contentLength":"3586688",
                    "approxDurationMs":"223041"
                  }
                ]
              },
              "videoDetails":{"lengthSeconds":"223"}
            }
        """.trimIndent()
        val fixture = missingPotFallbackFixture(
            poTokenProvider = FakePoTokenProvider(mutableListOf()),
            playerResponses = mapOf("101" to visionOsDirectResponse),
            cipherSolved = false
        )

        val playableAudio = withTimeout(5_000.milliseconds) {
            fixture.repository.getBestPlayableAudio(
                videoId = "demo-video",
                forceRefresh = false
            )
        }

        assertEquals(
            "player requests=${fixture.playerRequestClientIds}",
            "audio-visionos-direct",
            playableAudio?.url?.toHttpUrl()?.queryParameter("id")
        )
        // 同样要解 sig/n 的 WEB_CREATOR 和另一个 TV 变体不再问; VISIONOS 的流不用解签名, TV 被拒说明不了它
        assertEquals(listOf("67", "7", "101"), fixture.playerRequestClientIds)
    }

    @Test
    fun getBestPlayableAudio_latePoTokenRecoveryWaitIsBounded() = runBlocking {
        // token 一直铸不出来时, 恢复等待必须在预算内放弃, 不能把解析拖到下载超时
        val poTokenProvider = FakePoTokenProvider(gvsTokenResultGate = CompletableDeferred())
        val fixture = missingPotFallbackFixture(poTokenProvider = poTokenProvider)
        val startedAtMs = System.currentTimeMillis()

        val error = awaitPoTokenUnavailable(fixture)

        assertEquals(YouTubePoTokenUnavailableReason.TIMEOUT, error.reason)
        assertTrue(System.currentTimeMillis() - startedAtMs < 4_000L)
        assertEquals(1, fixture.playerRequestClientIds.count { it == "67" })
    }

    @Test
    fun getBestPlayableAudio_poTokenUnavailableReasonCarriesNoSessionValues() = runBlocking {
        val fixture = missingPotFallbackFixture(poTokenProvider = FakePoTokenProvider(mutableListOf()))

        val message = awaitPoTokenUnavailable(fixture).message.orEmpty()

        // 原因会一路带到用户可见的提示里, 只能是固定短码
        assertEquals("YouTube GVS PO token unavailable: empty", message)
        listOf("visitor-data-123", "googlevideo", "SAPISID", "sid-value").forEach { secret ->
            assertFalse("leaked $secret: $message", message.contains(secret))
        }
    }

    @Test
    fun getBestPlayableAudio_strictDirectMissingPoTokenReportsReasonWithoutLateWait() = runBlocking {
        // 403 恢复已经阻塞等过 token, 不再走迟到等待; 重试轮跳过 WEB_REMIX 也不能抹掉缺 token 的结论
        val poTokenProvider = FakePoTokenProvider(mutableListOf())
        val fixture = missingPotFallbackFixture(poTokenProvider = poTokenProvider)

        val error = awaitPoTokenUnavailable(fixture, allowUnverifiedDirectFallback = false)

        assertEquals(YouTubePoTokenUnavailableReason.EMPTY, error.reason)
        assertEquals(
            "player requests=${fixture.playerRequestClientIds}",
            1,
            fixture.playerRequestClientIds.count { it == "67" }
        )
    }

    private suspend fun awaitPoTokenUnavailable(
        fixture: MissingPotFallbackFixture,
        allowUnverifiedDirectFallback: Boolean = true
    ): YouTubePoTokenUnavailableException {
        try {
            val playableAudio = withTimeout(5_000.milliseconds) {
                fixture.repository.getBestPlayableAudio(
                    videoId = "demo-video",
                    forceRefresh = false,
                    allowUnverifiedDirectFallback = allowUnverifiedDirectFallback
                )
            }
            fail("Expected PO token unavailable, got $playableAudio; player requests=${fixture.playerRequestClientIds}")
            throw AssertionError()
        } catch (error: YouTubePoTokenUnavailableException) {
            return error
        }
    }
}
