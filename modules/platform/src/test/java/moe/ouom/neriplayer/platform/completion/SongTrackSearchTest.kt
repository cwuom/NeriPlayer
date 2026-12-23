package moe.ouom.neriplayer.platform.completion

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence.HIGH
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence.LOW
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence.MEDIUM
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 曲库只认写对了的关键词：多一个无关的词就什么都搜不到，逼着它换读法 */
class SongTrackSearchTest {
    private val searches = ArrayList<String>()

    private fun song(name: String, singer: String, duration: String, source: MusicPlatform = MusicPlatform.QQ_MUSIC) =
        SongSearchInfo("$name-$singer-$duration", name, singer, duration, source, null, null)

    private val catalog = listOf(
        song("晴天", "周杰伦", "4:29"),
        song("光年之外", "G.E.M.邓紫棋", "3:55"),
        song("光年之外 (G.E.M.重生版)", "G.E.M.邓紫棋", "3:54"),
        song("泡沫", "G.E.M.邓紫棋", "4:18"),
        song("遇见", "孙燕姿", "3:30"),
        song("向云端", "小霞/海洋Bo", "4:12"),
        song("向云端 (现场)", "王OK", "3:57"),
        song("千千阙歌", "陈慧娴", "4:58"),
        song("海阔天空", "Beyond", "5:26"),
        song("海阔天空 (现场)", "Beyond", "5:50"),
        song("成都", "赵雷", "5:28"),
        song("成都 (伴奏)", "赵雷", "5:28"),
        song("周杰伦", "Jay", "4:29"),
        song("01", "女王蜂", "3:12"),
        song("火炎", "女王蜂", "3:40")
    )

    private fun engine(keyword: String): List<SongSearchInfo> {
        val words = keyword.split(' ').filter { it.isNotBlank() }
        return catalog.filter { info -> words.all { "${info.songName} ${info.singer}".contains(it, ignoreCase = true) } }
    }

    private fun find(title: String, seconds: Int, uploader: String = "搬运工", engine: (String) -> List<SongSearchInfo> = ::engine): List<CompletedTrack> {
        searches.clear()
        val sources = object : SongCompletionSources {
            override suspend fun search(keyword: String): List<SongSearchInfo> = engine(keyword).also { searches += keyword }

            override suspend fun matchLyrics(request: EditableLyricMatchRequest): List<RankedEditableLyricMatch> = emptyList()
        }
        return runBlocking { SongTrackSearch(sources, SongCompletionQuery(title, uploader, seconds * 1_000L, isVideo = true)).run() }
    }

    private fun CompletedTrack.label() = "$title/$artist/$confidence"

    @Test
    fun `a singer written in another way is still the same singer`() {
        assertEquals("光年之外/G.E.M.邓紫棋/$HIGH", find("【无损】邓紫棋《光年之外》", 236).first().label())
        assertEquals(1, searches.size)
    }

    @Test
    fun `a messy title is read again in other ways until something is found`() {
        val found = find("天气真好 晴天 今天也要开心 周杰伦", 269)

        assertEquals("晴天/周杰伦/$HIGH", found.first().label())
        assertTrue(searches.size > 1)
    }

    @Test
    fun `the singer found on the way narrows down the next search`() {
        val popular = song("开始懂了", "孙燕姿", "4:32")
        val found = find("孙燕姿 遇见 向左走向右走 我好喜欢", 210) { if (it == "遇见 孙燕姿") engine(it) else listOf(popular) }

        assertEquals("遇见/孙燕姿/$HIGH", found.first().label())
        assertTrue(searches.indexOf("遇见 孙燕姿") in 1..5)
    }

    @Test
    fun `a number in front can be the name of the song`() {
        assertEquals("01/女王蜂/$HIGH", find("01 - 女王蜂", 192).first().label())
        assertEquals("01/女王蜂/$HIGH", find("【MV】01 女王蜂", 192).first().label())
        assertEquals("晴天/周杰伦/$HIGH", find("01 - 晴天 周杰伦", 269).first().label())
        assertEquals(1, searches.size)
    }

    @Test
    fun `it gives up after a few searches`() {
        assertTrue(find("甲乙丙丁 戊己庚辛 壬癸子丑 寅卯辰巳 午未申酉 戌亥甲子 乙丑丙寅", 200).isEmpty())
        assertEquals(6, searches.size)
        assertEquals(searches.distinct(), searches)
    }

    @Test
    fun `an instrumental or live video looks for that version once the song is known`() {
        assertEquals("成都 (伴奏)/赵雷/$HIGH", find("成都 - 赵雷 高品质伴奏", 328) { word -> engine(word).filter { "伴奏" in word || "伴奏" !in it.songName } }.first().label())
        assertEquals(listOf("成都 赵雷", "成都 赵雷 伴奏"), searches)
        assertEquals("海阔天空 (现场)/Beyond/$HIGH", find("【4K】Beyond《海阔天空》演唱会现场", 350) { word -> engine(word).filter { "现场" in word || "现场" !in it.songName } }.first().label())
    }

    @Test
    fun `a wrong version is offered but not trusted and the search goes on`() {
        val found = find("邓紫棋《光年之外》", 234) { word -> engine(word).filter { "重生版" in it.songName } }

        assertEquals("光年之外 (G.E.M.重生版)/G.E.M.邓紫棋/$MEDIUM", found.first().label())
        assertTrue(searches.size > 1)
    }

    @Test
    fun `a song named after the singer does not win over the song they sing`() {
        assertEquals("晴天", find("Jay 周杰伦 - 晴天", 462) { catalog }.first().title)
    }

    @Test
    fun `a name with a typo is offered when the singer or the length agrees`() {
        assertEquals("千千阙歌/陈慧娴/$MEDIUM", find("陈慧娴《千千阕歌》", 298) { catalog }.first().label())
        assertEquals("千千阙歌/陈慧娴/$LOW", find("陈慧娴《千千阕歌》", 200) { catalog }.first().label())
    }

    @Test
    fun `without a singer only the same length makes it likely`() {
        assertEquals(MEDIUM, find("千千阙歌", 299) { catalog }.first().confidence)
        assertEquals(LOW, find("千千阙歌", 200) { catalog }.first().confidence)
        assertEquals(LOW, find("《千千阙歌》大家一起听", 298) { catalog }.first().confidence)
    }

    @Test
    fun `words that happen to be song names are not offered`() {
        assertTrue(find("今天晴天出门遇见了一只小猫咪", 60) { listOf(song("遇见", "孙燕姿", "3:30")) }.isEmpty())
    }

    @Test
    fun `nameless results and stray characters are left out`() {
        val stray = song("瞳", "周深", "3:21")
        val title = "【sky光遇-瞳】光遇琴谱 化身孤岛的鲸 周深"

        assertEquals(listOf(LOW), find(title, 201) { listOf(song("...", "周深", "3:21"), stray) }.map { it.confidence })
    }

    @Test
    fun `lessons and medleys have to be confirmed`() {
        assertEquals(MEDIUM, find("歌曲教学：周杰伦《晴天》", 269) { catalog }.first().confidence)
        assertEquals(MEDIUM, find("周杰伦《晴天×遇见》", 269) { catalog }.first().confidence)
    }

    @Test
    fun `the person covering the song becomes the artist`() {
        assertEquals("晴天/小明/$MEDIUM", find("小明《晴天》（原唱：周杰伦）", 269) { catalog }.first().label())
        assertEquals("晴天/搬运工/$MEDIUM", find("【翻唱】晴天 - 周杰伦", 269) { catalog }.first().label())
    }

    @Test
    fun `a video title uploaded as a song name is the last choice`() {
        val copied = song("【无损】周杰伦《晴天》", "周杰伦", "4:29")

        assertEquals("晴天", find("【无损】周杰伦《晴天》", 269) { listOf(copied, catalog.first()) }.first().title)
        val reposted = song("《晴天》周杰伦 完整版", "搬运工", "4:29")
        assertEquals(LOW, find("《晴天》周杰伦 完整版", 269) { listOf(reposted) }.single().confidence)
    }

    @Test
    fun `an uploader who is the singer counts and generic singers do not`() {
        assertEquals("晴天/周杰伦/$HIGH", find("晴天", 269, uploader = "周杰伦官方") { catalog }.first().label())
        assertEquals(LOW, find("晴天 DJ版", 200) { listOf(song("晴天 (DJ版)", "DJ", "4:29")) }.first().confidence)
    }

    @Test
    fun `both catalogs agreeing beats a single upload and unknown lengths are fine`() {
        val alone = song("晴天", "路人", "")
        val shared = listOf(MusicPlatform.QQ_MUSIC, MusicPlatform.CLOUD_MUSIC).map { song("晴天", "周杰伦", "", it) }

        assertEquals("周杰伦", find("晴天", 0) { listOf(alone) + shared }.first().artist)
        assertEquals(HIGH, find("周杰伦 晴天", 0) { shared }.first().confidence)
    }
}
