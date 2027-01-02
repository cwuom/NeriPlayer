package moe.ouom.neriplayer.common.search

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextMatcherTest {
    private data class SearchEntry(
        val title: String,
        val artist: String
    )

    @Test
    fun `matches ignores latin case`() {
        assertTrue(SearchTextMatcher.matches("LoFi", "lofi playlist"))
    }

    @Test
    fun `tokensOf preserves camel case word boundaries`() {
        assertTrue(SearchTextMatcher.matches("np", "NeriPlayer"))
        assertEquals(
            listOf("neriplayer", "neri", "player", "np"),
            SearchTextMatcher.tokensOf("NeriPlayer")
        )
        assertEquals(
            listOf("youtubemusic", "you", "tube", "music", "ytm"),
            SearchTextMatcher.tokensOf("YouTubeMusic")
        )
        assertEquals(
            listOf("audiodownloadmanager", "audio", "download", "manager", "adm"),
            SearchTextMatcher.tokensOf("AudioDownloadManager")
        )
    }

    @Test
    fun `tokensOf adds pinyin per token and for the compact text`() {
        assertEquals(emptyList<String>(), SearchTextMatcher.tokensOf("   "))
        assertEquals(listOf("-"), SearchTextMatcher.tokensOf(" - "))
        assertEquals(listOf("ab"), SearchTextMatcher.tokensOf("Ab"))
        assertEquals(listOf("晴", "qing"), SearchTextMatcher.tokensOf("晴"))
        assertEquals(
            listOf(
                "晴天 - 周杰伦", "晴天", "qingtian", "qt", "周杰伦", "zhoujielun", "zjl",
                "晴天周杰伦", "qingtianzhoujielun", "qtzjl", "晴周"
            ),
            SearchTextMatcher.tokensOf("晴天 - 周杰伦")
        )
        assertEquals(listOf("abc 12", "abc", "12", "abc12", "a1"), SearchTextMatcher.tokensOf("abc 12"))
        assertEquals(listOf("周2", "zhou2", "z2"), SearchTextMatcher.tokensOf("周2"))
    }

    @Test
    fun `fuzzy subsequence needs ascii tokens to share the first letter`() {
        assertTrue(SearchTextMatcher.matches("dl9", "download_lane9"))
        assertFalse(SearchTextMatcher.matches("ol9", "downloadlane9"))
        assertTrue(SearchTextMatcher.matches("zx", "zax"))
        assertTrue(SearchTextMatcher.matches("a1", "a-b-1"))
        assertTrue(SearchTextMatcher.matches("xa", "x中a"))
    }

    @Test
    fun `matches Chinese title by full pinyin and initials`() {
        assertTrue(SearchTextMatcher.matches("qingtian", "晴天"))
        assertTrue(SearchTextMatcher.matches("qt", "晴天"))
        assertTrue(SearchTextMatcher.matches("yuyan", "语言"))
        assertTrue(SearchTextMatcher.matches("yy", "语言"))
        assertTrue(SearchTextMatcher.matches("ylzs", "月亮之矢"))
        assertTrue(SearchTextMatcher.matches("lunai", "鹿乃"))
    }

    @Test
    fun `matches fuzzy subsequence tokens`() {
        assertTrue(SearchTextMatcher.matches("bfzt", "播放状态"))
        assertTrue(SearchTextMatcher.matches("drc", "dynamic_reactive_canvas"))
        assertFalse(SearchTextMatcher.matches("github", "download_parallelism"))
    }

    @Test
    fun `requires all query tokens to match`() {
        assertTrue(SearchTextMatcher.matches("usb pcm", "USB exclusive PCM output"))
        assertFalse(SearchTextMatcher.matches("usb lyrics", "USB exclusive PCM output"))
    }

    @Test
    fun `filterAndRank keeps pinyin matches ahead for playlist style lists`() {
        val songs = listOf("夜曲 - 周杰伦", "晴天 - 周杰伦", "普通朋友 - David Tao")

        val ranked = SearchTextMatcher.filterAndRank("qt", songs) { listOf(it) }

        assertEquals(listOf("晴天 - 周杰伦"), ranked)
    }

    @Test
    fun `text query finds the original text full pinyin and initials`() {
        for (query in listOf("幻昼", "huanzhou", " Huan Zhou ", "huan'zhou", "huanz", "zhou", "hz", "ＨＺ")) {
            assertTrue(query, SearchTextQuery(query).matches("幻昼"))
        }
        assertTrue(SearchTextQuery("SUNNY").matches("Sunny Day"))
        assertTrue(SearchTextQuery("dianyingztq").matches("电影「ZTQ」主题曲"))
        assertTrue(SearchTextQuery("tvdonghua").matches("TV 动画《未闻花名》片头曲"))
        assertTrue(SearchTextQuery("wwhm").matches("TV 动画《未闻花名》片头曲"))
    }

    @Test
    fun `text query starts at a whole character and never matches loosely`() {
        for (query in listOf("a", "uan", "hou", "hzx", "huanzhu", "幻夜", "-")) {
            assertFalse(query, SearchTextQuery(query).matches("幻昼"))
        }
        assertFalse(SearchTextQuery("huanzhou").matches("Illusionary Daytime"))
        assertFalse(SearchTextQuery("yd").matches("Sunny Day"))
        assertFalse(SearchTextQuery("sh").matches("Yes 花"))
        assertFalse(SearchTextQuery("huanzhou").matches(null))
        assertFalse(SearchTextQuery("huanzhou").matches(" "))
    }

    @Test
    fun `filterAndRank prefers weighted title match over artist match`() {
        val entries = listOf(
            SearchEntry(title = "别的歌", artist = "鹿乃"),
            SearchEntry(title = "鹿乃", artist = "别的歌")
        )

        val ranked = SearchTextMatcher.filterAndRank("lunai", entries) { entry ->
            listOf(
                SearchTextMatcher.value(entry.title, bias = 0),
                SearchTextMatcher.value(entry.artist, bias = 24)
            )
        }

        assertEquals("鹿乃", ranked.first().title)
    }

    @Test
    fun `rankMatchesFirst keeps every item and the order of the ones that do not match`() {
        val page = listOf("Popular", "Lofi Girl", "Hit", "Lofi")
        fun ranked(query: String) = SearchTextMatcher.rankMatchesFirst(query, page) { listOf(it) }
        assertEquals(listOf("Lofi", "Lofi Girl", "Popular", "Hit"), ranked("lofi"))
        assertEquals(page, ranked("nothing here"))
        assertEquals(page, ranked("  "))
        assertEquals(page, ranked("!!"))
        assertEquals(listOf("same", "same"), SearchTextMatcher.rankMatchesFirst("same", listOf("same", "same")) { listOf(it) })
    }
}
