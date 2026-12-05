package moe.ouom.neriplayer.platform.youtube.api.potoken

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeWebPoTokenCacheTest {

    private val nowMs = 1_700_000_000_000L

    @Test
    fun sessionKeySeparatesIdentitiesAndExitNodes() {
        val base = buildYouTubePoTokenSessionKey("host-a", "fingerprint-a", "visitor-a")

        assertEquals(base, buildYouTubePoTokenSessionKey("host-a", "fingerprint-a", "visitor-a"))
        // 换出口或换账号都必须重铸, 复用会直接被服务端拒
        assertNotEquals(base, buildYouTubePoTokenSessionKey("host-b", "fingerprint-a", "visitor-a"))
        assertNotEquals(base, buildYouTubePoTokenSessionKey("host-a", "fingerprint-b", "visitor-a"))
        // cookie 没变但 bootstrap 换了 visitorData, 旧 token 绑的是旧身份
        assertNotEquals(base, buildYouTubePoTokenSessionKey("host-a", "fingerprint-a", "visitor-b"))
    }

    @Test
    fun contentBindingFollowsTheVideoOrThePlayerSession() {
        val session = YouTubeGvsPoTokenSession(visitorData = "visitor", dataSyncId = "account||session")

        assertEquals("video", resolveYouTubeGvsContentBinding("video", bindsToVideoId = true, session = session))
        assertEquals(
            "account||session",
            resolveYouTubeGvsContentBinding("video", bindsToVideoId = false, session = session)
        )
        assertEquals(
            "visitor",
            resolveYouTubeGvsContentBinding("video", false, YouTubeGvsPoTokenSession(visitorData = "visitor"))
        )
        // 没有身份可绑时不铸, 铸出来也只会 403
        assertNull(resolveYouTubeGvsContentBinding("video", false, YouTubeGvsPoTokenSession(visitorData = "")))
    }

    @Test
    fun rejectedTokenIsDroppedTogetherWithEveryIndexPointingAtIt() {
        val tokens = mutableMapOf(
            "bad-key" to CachedWebPoToken(token = "bad", expiresAtMs = nowMs + 60_000L),
            "good-key" to CachedWebPoToken(token = "good", expiresAtMs = nowMs + 60_000L)
        )
        val videoIndex = mutableMapOf("video-a" to "bad-key", "video-b" to "good-key")
        val sessionIndex = mutableMapOf("session" to "bad-key")

        assertTrue(removeRejectedYouTubePoToken("bad", tokens, listOf(videoIndex, sessionIndex)))

        assertEquals(setOf("good-key"), tokens.keys)
        assertEquals(mapOf("video-b" to "good-key"), videoIndex)
        assertTrue(sessionIndex.isEmpty())
        assertFalse(removeRejectedYouTubePoToken("", tokens, listOf(videoIndex)))
    }

    @Test
    fun returnsTheEntryWhileItIsStillValid() {
        val tokens = mapOf("key" to CachedWebPoToken(token = "tok", expiresAtMs = nowMs + 1L))

        val selected = selectUsableYouTubePoToken("key", tokens, nowMs)

        assertEquals("key", selected?.first)
        assertEquals("tok", selected?.second?.token)
    }

    @Test
    fun refusesAnEntryThatHasExpired() {
        val tokens = mapOf("key" to CachedWebPoToken(token = "tok", expiresAtMs = nowMs))

        assertNull(selectUsableYouTubePoToken("key", tokens, nowMs))
    }

    @Test
    fun refusesAnEntryWhoseTokenIsEmpty() {
        val tokens = mapOf("key" to CachedWebPoToken(token = "", expiresAtMs = nowMs + 60_000L))

        // 空 token 拿去请求只会 403, 不如当没缓存去重铸
        assertNull(selectUsableYouTubePoToken("key", tokens, nowMs))
    }

    @Test
    fun refusesLookupsWithNothingToLookUp() {
        val tokens = mapOf("key" to CachedWebPoToken(token = "tok", expiresAtMs = nowMs + 60_000L))

        assertNull(selectUsableYouTubePoToken(null, tokens, nowMs))
        assertNull(selectUsableYouTubePoToken("", tokens, nowMs))
        assertNull(selectUsableYouTubePoToken("missing", tokens, nowMs))
    }

    @Test
    fun refusesAnIndexPointingAtAnEvictedEntry() {
        // 索引还在但 token 已经被淘汰时, 必须回落到正常铸造路径
        assertNull(selectUsableYouTubePoToken("evicted", emptyMap(), nowMs))
    }
}
