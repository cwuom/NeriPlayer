package moe.ouom.neriplayer.platform.netease.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NeteaseAccountProfileTest {
    @Test
    fun parsesProfileAndNormalizesProtocolRelativeAvatar() {
        val profile = parseNeteaseAccountProfileJson(
            """{"code":200,"profile":{"userId":42,"nickname":" 小明 ","avatarUrl":"//p1.music.126.net/a.jpg"}}"""
        )

        assertEquals(42L, profile?.userId)
        assertEquals("小明", profile?.nickname)
        assertEquals("https://p1.music.126.net/a.jpg", profile?.avatarUrl)
    }

    @Test
    fun upgradesHttpAvatarAndDropsLiteralNullFields() {
        val profile = parseNeteaseAccountProfileJson(
            """{"code":200,"profile":{"userId":7,"nickname":"null","avatarUrl":"http://p1.music.126.net/a.jpg"}}"""
        )

        assertEquals(7L, profile?.userId)
        assertNull(profile?.nickname)
        assertEquals("https://p1.music.126.net/a.jpg", profile?.avatarUrl)
    }

    @Test
    fun rejectsIncompleteOrFailedResponses() {
        assertNull(parseNeteaseAccountProfileJson("""{"code":301,"profile":{"userId":1,"nickname":"a"}}"""))
        assertNull(parseNeteaseAccountProfileJson("""{"code":200,"profile":{"userId":0,"nickname":"a"}}"""))
        assertNull(parseNeteaseAccountProfileJson("""{"code":200,"profile":{"userId":1,"nickname":"null"}}"""))
        assertNull(parseNeteaseAccountProfileJson("not-json"))
    }
}
