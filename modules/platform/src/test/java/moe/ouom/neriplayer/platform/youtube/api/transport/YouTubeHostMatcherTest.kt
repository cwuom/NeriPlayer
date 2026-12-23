package moe.ouom.neriplayer.platform.youtube.api.transport

import moe.ouom.neriplayer.data.model.youtube.auth.YOUTUBE_MUSIC_ORIGIN
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeHostMatcherTest {

    @Test
    fun sharedRequestAuthLeavesTheAccountsHostToTheRotator() {
        assertTrue(shouldApplyYouTubeRequestAuth("https://music.youtube.com/".toHttpUrl()))
        assertTrue(shouldApplyYouTubeRequestAuth("https://rr1---sn.googlevideo.com/".toHttpUrl()))
        assertTrue(shouldApplyYouTubeRequestAuth("https://youtubei.googleapis.com/".toHttpUrl()))
        // 轮换请求自带精挑的 cookie, 改写成整份存档后响应会被拦截器抢先落盘
        assertFalse(shouldApplyYouTubeRequestAuth("https://accounts.youtube.com/".toHttpUrl()))
        assertFalse(shouldApplyYouTubeRequestAuth("https://Accounts.YouTube.com./".toHttpUrl()))
        assertFalse(shouldApplyYouTubeRequestAuth("https://accounts.google.com/".toHttpUrl()))
        // 电台的分段列表可以指向任何地址，登录信息不能明文发出去
        assertFalse(shouldApplyYouTubeRequestAuth("http://music.youtube.com/live.ts".toHttpUrl()))
    }

    @Test
    fun recognizesOnlyTheSessionRotationEndpoints() {
        assertTrue(isYouTubeSessionRotationRequest("accounts.youtube.com", "/RotateCookies"))
        assertTrue(isYouTubeSessionRotationRequest("accounts.youtube.com", "/RotateCookiesPage"))
        assertTrue(isYouTubeSessionRotationRequest("accounts.google.com", "/RotateCookies/"))
        assertFalse(isYouTubeSessionRotationRequest("accounts.youtube.com", "/accounts/SetSID"))
        assertFalse(isYouTubeSessionRotationRequest("music.youtube.com", "/RotateCookies"))
        assertFalse(isYouTubeSessionRotationRequest(null, null))
    }

    @Test
    fun isYouTubePageHost_acceptsExactAndSubdomainMatchesOnly() {
        assertTrue(isYouTubePageHost("youtube.com"))
        assertTrue(isYouTubePageHost("music.youtube.com"))
        assertTrue(isYouTubePageHost("www.youtube.com"))
        assertTrue(isYouTubePageHost("youtu.be"))
        assertFalse(isYouTubePageHost("notyoutube.com"))
        assertFalse(isYouTubePageHost("evilyoutube.com"))
    }

    @Test
    fun isYouTubeGoogleVideoHost_acceptsExactAndSubdomainMatchesOnly() {
        assertTrue(isYouTubeGoogleVideoHost("googlevideo.com"))
        assertTrue(isYouTubeGoogleVideoHost("rr1---sn.googlevideo.com"))
        assertFalse(isYouTubeGoogleVideoHost("fakegooglevideo.com"))
        assertFalse(isYouTubeGoogleVideoHost("googlevideo.com.evil.example"))
    }

    @Test
    fun normalizeYouTubeOriginValue_reducesPageRefererToOrigin() {
        assertEquals(
            YOUTUBE_MUSIC_ORIGIN,
            normalizeYouTubeOriginValue(
                candidate = "https://music.youtube.com/watch?v=fbvvS8e1KgI",
                fallbackOrigin = YOUTUBE_WEB_ORIGIN
            )
        )
    }

    @Test
    fun normalizeYouTubeOriginValue_usesFallbackWhenCandidateIsInvalid() {
        assertEquals(
            YOUTUBE_MUSIC_ORIGIN,
            normalizeYouTubeOriginValue(
                candidate = "not-a-valid-url",
                fallbackOrigin = YOUTUBE_MUSIC_ORIGIN
            )
        )
    }
}
