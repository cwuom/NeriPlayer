package moe.ouom.neriplayer.platform.subsonic.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicClient
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicFailureKind
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicCredentials
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class SubsonicScrobbleTest {
    private val profile = SubsonicProfile(
        "9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "Server", "https://example.test/music/", "user"
    )
    private val ref = ServerSongRef(profile.id, "track-42")
    private val capturedUrls = mutableListOf<HttpUrl>()

    private fun accounts(available: Boolean = true): SubsonicAccounts = mock(SubsonicAccounts::class.java).also {
        `when`(it.profiles).thenReturn(MutableStateFlow(if (available) listOf(profile) else emptyList()))
        `when`(it.profile(profile.id)).thenReturn(if (available) profile else null)
        if (available) {
            `when`(it.credentials(profile.id)).thenReturn(SubsonicCredentials(profile, "test-password"))
        }
    }

    private fun repository(
        available: Boolean = true,
        responseBody: JSONObject = JSONObject().put("subsonic-response", JSONObject().put("status", "ok"))
    ): SubsonicRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            capturedUrls += chain.request().url
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseBody.toString().toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        return SubsonicRepository(accounts(available), SubsonicClient(client))
    }

    @Test
    fun `scrobble submits id timestamp and submission flag to scrobble endpoint`() = runTest {
        val repo = repository()
        repo.scrobble(ref, timeMs = 1_765_000_000_000L, submission = true)

        assertEquals(1, capturedUrls.size)
        val url = capturedUrls.single()
        assertEquals("/music/rest/scrobble.view", url.encodedPath)
        assertEquals("track-42", url.queryParameter("id"))
        assertEquals("true", url.queryParameter("submission"))
        assertEquals("1765000000000", url.queryParameter("time"))
        assertEquals("user", url.queryParameter("u"))
        assertEquals("json", url.queryParameter("f"))
    }

    @Test
    fun `scrobble omits non positive timestamp`() = runTest {
        val repo = repository()
        repo.scrobble(ref, timeMs = 0L, submission = false)

        val url = capturedUrls.single()
        assertEquals("false", url.queryParameter("submission"))
        assertNull(url.queryParameter("time"))
    }

    @Test
    fun `scrobble skips unavailable account without network traffic`() = runTest {
        val repo = repository(available = false)
        repo.scrobble(ref, timeMs = 1_765_000_000_000L)

        assertTrue(capturedUrls.isEmpty())
    }

    @Test
    fun `scrobble surfaces protocol failure for best effort caller handling`() = runTest {
        val failed = JSONObject().put(
            "subsonic-response",
            JSONObject().put("status", "failed").put("error", JSONObject().put("code", 50))
        )
        val repo = repository(responseBody = failed)
        try {
            repo.scrobble(ref, timeMs = 1_765_000_000_000L)
            fail("Protocol error must throw SubsonicException")
        } catch (error: SubsonicException) {
            assertEquals(SubsonicFailureKind.FORBIDDEN, error.kind)
        }
    }
}
