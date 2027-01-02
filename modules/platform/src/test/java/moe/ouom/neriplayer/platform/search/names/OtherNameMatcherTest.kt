package moe.ouom.neriplayer.platform.search.names

import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtherNameMatcherTest {
    private val daytime = OtherNameCandidate("Illusionary Daytime", "Shirfine", listOf("幻昼"), neteaseId = 7L)

    @Test
    fun `a song is found by the translated title a platform gives`() {
        val matcher = OtherNameMatcher(listOf(daytime), "幻晝")

        val expected = OtherNameMatch("幻昼", sameSinger = true)
        assertEquals(expected, matcher.match(song("Illusionary Daytime", "Shirfine")))
        assertEquals("a file named after the song", expected, matcher.match(song("Shirfine - Illusionary Daytime", "")))
        assertEquals("renamed by the user", expected, matcher.match(song("改过的名字", ""), neteaseId = 7L))
        assertEquals("the translation belongs to the title", expected.copy(sameSinger = false), matcher.match(song("Illusionary Daytime", "翻弹的人")))
        assertNull(matcher.match(song("Daytime", "Shirfine")))
        assertEquals(setOf(7L) to setOf("Illusionary Daytime"), matcher.neteaseIds to matcher.titles)
    }

    @Test
    fun `being returned by the platform proves nothing`() {
        val answer = listOf(
            OtherNameCandidate("My Heart Will Go On", "Céline Dion"),
            OtherNameCandidate("Lemon", "米津玄師", listOf("日剧《非自然死亡》主题曲")),
            OtherNameCandidate("幻昼", "某人", listOf("幻昼", "忧郁版")),
            OtherNameCandidate("……", "某人", listOf("幻昼"))
        )
        val matcher = OtherNameMatcher(answer, "幻昼")

        assertTrue(matcher.isEmpty)
        listOf(song("My Heart Will Go On", "Céline Dion"), song("Lemon", "米津玄師"), song("幻昼", "某人")).forEach { assertNull(matcher.match(it)) }
    }

    @Test
    fun `an unfinished title counts from half of it, an exact one is preferred`() {
        fun nameOf(words: String, vararg names: String) = OtherNameMatcher(listOf(daytime.copy(otherNames = names.toList())), words)
            .match(song("Illusionary Daytime", "Shirfine"))?.name

        assertEquals("残酷天使的行动纲领", nameOf("残酷天使的", "残酷天使的行动纲领"))
        assertNull(nameOf("残酷", "残酷天使的行动纲领"))
        assertNull("only mentioned", nameOf("烟花", "《烟花》动画电影主题曲"))
        assertEquals("柠檬", nameOf("柠檬", "柠檬树", "柠檬"))
        assertEquals("a title with a version word in it", "钢琴人", nameOf("钢琴人", "钢琴人"))
    }

    @Test
    fun `a video that writes both titles and the artist proves the other title`() {
        val song = song("Illusionary Daytime", "Shirfine")
        val expected = OtherNameMatch("幻昼", sameSinger = true)

        assertEquals(expected, video("【幻昼】【Shirfine-Illusionary Daytime】").match(song))
        assertEquals(expected, video("Illusionary Daytime（幻昼）完整版", uploader = "Shirfine").match(song))
        assertEquals(expected, video("幻昼 | 風になる つじあやの").match(song("風になる", "つじあやの")))
        assertEquals("two singers, one song", expected, video("Shirfine × 某人『幻昼』Illusionary Daytime").match(song))
    }

    @Test
    fun `the titles written in a video are looked up in cached playlists`() {
        val titles = video("【幻昼】【Shirfine-Illusionary Daytime】").titles

        assertTrue("$titles", "Illusionary Daytime" in titles)
        assertFalse("that title was searched before", "幻昼" in titles)
        assertTrue(video("没有译名的视频 Illusionary Daytime").titles.isEmpty())
    }

    @Test
    fun `a video without the artist, with several songs or with a longer word is not enough`() {
        val song = song("Illusionary Daytime", "Shirfine")

        assertNull(video("Illusionary Daytime（幻昼）吉他谱").match(song))
        assertNull(video("《幻昼》《Illusionary Daytime》Shirfine").match(song))
        assertNull(video("幻昼 × River Flows In You | Shirfine / Yiruma").match(song("River Flows In You", "Yiruma")))
        assertNull(video("River Flows In You + 幻昼 | Yiruma / Shirfine").match(song("River Flows In You", "Yiruma")))
        assertNull(video("Shirfine 合集：幻昼 / Illusionary Daytime").match(song))
        assertTrue(video("幻昼娃娃 Illusionary Daytime Shirfine").isEmpty)
        assertNull("part of another word", video("幻昼 Shirfine Summertime").match(song("Summer", "Shirfine")))
        assertNull("two titles in the same script are two songs", video("某人 幻昼 晴天").match(song("晴天", "某人")))
        assertNull("one name cannot be both title and artist", video("幻昼 Ayasa").match(song("Ayasa", "Ayasa")))
        assertNull(video("幻昼 某人").match(song("……", "某人")))
    }

    private fun video(title: String, uploader: String = "上传的人") =
        OtherNameMatcher(listOf(OtherNameCandidate(title, uploader, isVideo = true)), "幻昼")

    private fun song(name: String, artist: String) =
        SongItem(id = 1L, name = name, artist = artist, album = "", albumId = 0L, durationMs = 0L, coverUrl = null)
}
