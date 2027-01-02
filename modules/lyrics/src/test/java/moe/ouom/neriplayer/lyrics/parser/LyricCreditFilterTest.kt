package moe.ouom.neriplayer.lyrics.parser

import kotlin.random.Random
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricCreditFilterTest {

    @Test
    fun `netease lrc drops leading and trailing credits and keeps lyrics`() {
        val lrc = """
            [00:00.00] 作词 : 林夕
            [00:01.00] 作曲 : 陈小霞
            [00:02.00] 编曲 Arranger：某某
            [00:03.00] 制作人 Producer：某某
            [00:04.00] 混音/母带工程师 Mixing&Mastering Engineer：某某
            [00:05.00] 出品公司：某某文化
            [00:06.00] OP/SP：某某音乐
            [00:07.00]【未经著作权人许可，不得翻唱、翻录或使用】
            [00:15.00]第一句歌词
            [00:20.00]第二句歌词
            [03:30.00]
            [03:31.00]特别鸣谢：某某
            [03:32.00]Produced by 某某
        """.trimIndent()

        val texts = parseNeteaseLrc(lrc).map { it.text }

        assertEquals(listOf("第一句歌词", "第二句歌词"), texts)
    }

    @Test
    fun `a text is only credits when nothing is left without them`() {
        val lines = listOf("", "晴天 - 周杰伦", "作词：某某", "人声监修：某某", "他说：再见", "未经许可，不得翻唱", "纯音乐，请欣赏", "故事的小黄花", "la la la")
        val random = Random(7)
        repeat(5_000) {
            val text = List(random.nextInt(9)) { lines.random(random) }
            val kinds = classifyLyricCreditLines(text)
            val removed = lyricCreditRemovalMask(kinds)
            val left = text.filterIndexed { index, _ -> !removed[index] && kinds[index] != LyricCreditLineKind.BLANK }
            assertEquals("$text", left.isEmpty(), text.isOnlyLyricCredits())
        }
    }

    @Test
    fun `title line and credits sharing the first lyric timestamp are removed`() {
        val lyrics = listOf(
            entry("晴天 - 周杰伦 (Jay Chou)", 0L),
            entry("词：周杰伦", 0L),
            entry("曲：周杰伦", 0L),
            entry("故事的小黄花", 15_638L),
            entry("从出生那年就飘着", 18_891L)
        )

        val texts = lyrics.withoutLyricCredits().map { it.text }

        assertEquals(listOf("故事的小黄花", "从出生那年就飘着"), texts)
    }

    @Test
    fun `unknown role sandwiched between known credits is removed`() {
        val lyrics = listOf(
            entry("作词：某某", 0L),
            entry("人声监修：某某", 1_000L),
            entry("作曲：某某", 2_000L),
            entry("正文", 10_000L)
        )

        assertEquals(listOf("正文"), lyrics.withoutLyricCredits().map { it.text })
    }

    @Test
    fun `engineering credits are removed from the block and from the words`() {
        val lrc = """
            [00:00.00]作词：方文山
            [00:01.00]录音工程：杨瑞代（Alfa Studio）
            [00:02.00]混音工程：杨大纬（杨大纬录音工作室）
            [00:10.00]第一句
            [03:00.00]錄音工程：某某
        """.trimIndent()
        val yrc = """
            [0,1000](0,500,0)录音工程(500,500,0)：杨瑞代
            [1000,1000](1000,500,0)混音工程(1500,500,0)：杨大纬
            [10000,1000](10000,500,0)第一(10500,500,0)句
        """.trimIndent()

        assertEquals(listOf("第一句"), parseNeteaseLyricsAuto(lrc).map { it.text })
        assertEquals(listOf("第一句"), parseNeteaseLyricsAuto(yrc).map { it.text })
    }

    @Test
    fun `a new name for a role is removed when it touches known credits`() {
        val lyrics = listOf(
            entry("作词：某某", 0L), entry("电吉他：某某", 1_000L), entry("和声设计：某某", 2_000L),
            entry("正文", 10_000L),
            entry("人声监修：某某", 200_000L), entry("编曲：某某", 201_000L)
        )
        assertEquals(listOf("正文"), lyrics.withoutLyricCredits().map { it.text })

        // 旁边没有已知的制作信息时，可能就是一句歌词
        val sung = listOf(entry("音乐响起：我们跳舞", 0L), entry("第二句", 1_000L), entry("吉他轻弹：晚安", 2_000L))
        assertSame(sung, sung.withoutLyricCredits())
        val afterCredits = listOf(entry("作词：某某", 0L), entry("他说：你好吗", 10_000L), entry("再见", 12_000L))
        assertEquals(listOf("他说：你好吗", "再见"), afterCredits.withoutLyricCredits().map { it.text })
    }

    @Test
    fun `duet part markers after the credit block are kept`() {
        val lyrics = listOf(
            entry("作词：某某", 0L),
            entry("男：我爱你", 10_000L),
            entry("女：我也爱你", 12_000L),
            entry("合：在一起", 14_000L)
        )

        assertEquals(
            listOf("男：我爱你", "女：我也爱你", "合：在一起"),
            lyrics.withoutLyricCredits().map { it.text }
        )
    }

    @Test
    fun `credit looking lines in the middle of lyrics are kept`() {
        val lyrics = listOf(
            entry("第一句", 1_000L),
            entry("音乐：是我们唯一的语言", 2_000L),
            entry("第三句", 3_000L)
        )

        assertSame(lyrics, lyrics.withoutLyricCredits())
    }

    @Test
    fun `notice lines are removed anywhere`() {
        val lyrics = listOf(
            entry("第一句", 1_000L),
            entry("TME享有本翻译作品的著作权", 2_000L),
            entry("第三句", 3_000L)
        )

        assertEquals(listOf("第一句", "第三句"), lyrics.withoutLyricCredits().map { it.text })
    }

    @Test
    fun `lyrics made only of credits stay unchanged`() {
        val lyrics = listOf(entry("作曲：某某", 0L), entry("编曲：某某", 1_000L), entry("", 2_000L))

        assertSame(lyrics, lyrics.withoutLyricCredits())
    }

    @Test
    fun `empty and clean lyrics are returned as is`() {
        val empty = emptyList<LyricEntry>()
        val clean = listOf(entry("第一句", 1_000L), entry("第二句", 2_000L))

        assertSame(empty, empty.withoutLyricCredits())
        assertSame(clean, clean.withoutLyricCredits())
    }

    @Test
    fun `first real lyric line is kept when no credit follows`() {
        val lyrics = listOf(entry("Hello - it's me", 1_000L), entry("I was wondering", 2_000L))

        assertSame(lyrics, lyrics.withoutLyricCredits())
    }

    @Test
    fun `yrc and ttml parsers drop credit lines`() {
        val yrc = """
            {"t":0,"c":[{"tx":"作词: "},{"tx":"某某"}]}
            [0,1000](0,1000,0)作词：某某
            [1000,1000](1000,1000,0)作曲：某某
            [12580,3470](12580,250,0)难(12830,300,0)以
        """.trimIndent()
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml"><body><div>
            <p begin="00:00.000" end="00:01.000"><span begin="00:00.000" end="00:01.000">作词：某某</span></p>
            <p begin="00:05.000" end="00:07.000"><span begin="00:05.000" end="00:07.000">真正的歌词</span></p>
            </div></body></tt>
        """.trimIndent()

        assertEquals(listOf("难以"), parseNeteaseYrc(yrc).map { it.text })
        assertEquals(listOf("真正的歌词"), parseTtmlLyrics(ttml).map { it.text })
    }

    @Test
    fun `enhanced lrc drops credit prelude`() {
        val lrc = """
            [00:00.00]<00:00.00>作词：<00:00.50>某某
            [00:05.00]<00:05.00>真<00:05.50>的
        """.trimIndent()

        assertEquals(listOf("真的"), parseNeteaseLyricsAuto(lrc).map { it.text })
        assertEquals(listOf("真的"), parseNeteaseLrc(lrc).map { it.text })
    }

    @Test
    fun `role prefixes accept compound chinese english and korean roles`() {
        listOf(
            "配唱制作人 Vocal Producer", "词 Lyricist", "OP/SP", "B站", "录音棚 Recording Studio",
            "Lyrics by", "작사", "總監製", "QQ群"
        ).forEach { assertTrue(it, isCreditRolePrefix(it)) }
        listOf("男", "爱情", "Love", "by", "12", "曲终人散", "Rap", "制作人🎵").forEach {
            assertFalse(it, isCreditRolePrefix(it))
        }
    }

    @Test
    fun `line classification covers every kind`() {
        assertEquals(LyricCreditLineKind.BLANK, classifyLyricCreditLine("   "))
        assertEquals(LyricCreditLineKind.NOTICE, classifyLyricCreditLine("© 2024 Some Records"))
        assertEquals(LyricCreditLineKind.NOTICE, classifyLyricCreditLine("All Rights Reserved"))
        assertEquals(LyricCreditLineKind.CREDIT, classifyLyricCreditLine("（作词：某某）"))
        assertEquals(LyricCreditLineKind.CREDIT, classifyLyricCreditLine("Mixed by Someone"))
        assertEquals(LyricCreditLineKind.WEAK_CREDIT, classifyLyricCreditLine("Written by the stars"))
        assertEquals(LyricCreditLineKind.LIKELY_CREDIT, classifyLyricCreditLine("人声监修：某某"))
        assertEquals(LyricCreditLineKind.LYRIC, classifyLyricCreditLine("Stand by me"))
        assertEquals(LyricCreditLineKind.LYRIC, classifyLyricCreditLine("男：我爱你"))
        assertEquals(LyricCreditLineKind.LYRIC, classifyLyricCreditLine("作词："))
        assertEquals(LyricCreditLineKind.LYRIC, classifyLyricCreditLine("12:30 的钟声"))
        assertEquals(LyricCreditLineKind.LYRIC, classifyLyricCreditLine("【副歌】"))
        assertEquals(LyricCreditLineKind.LYRIC, classifyLyricCreditLine("【"))
        assertEquals(LyricCreditLineKind.LYRIC, classifyLyricCreditLine("[作词：某某"))
        assertEquals(LyricCreditLineKind.LYRIC, classifyLyricCreditLine("：作词某某"))
        assertEquals(LyricCreditLineKind.LYRIC, classifyLyricCreditLine("作词".repeat(21) + "：某某"))
        assertEquals(LyricCreditLineKind.CREDIT, classifyLyricCreditLine("Lyricist: Someone"))
    }

    @Test
    fun `first line is a title candidate only for title artist form or before two credits`() {
        val weak = LyricCreditLineKind.WEAK_CREDIT
        val credit = LyricCreditLineKind.CREDIT
        val lyric = LyricCreditLineKind.LYRIC

        assertEquals(listOf(weak, lyric), classifyLyricCreditLines(listOf("晴天 - 周杰伦", "正文")))
        assertEquals(
            listOf(weak, credit, credit, lyric),
            classifyLyricCreditLines(listOf("晴天", "作词：某某", "作曲：某某", "正文"))
        )
        assertEquals(listOf(lyric, credit, lyric), classifyLyricCreditLines(listOf("第一句", "作词：某某", "正文")))
        assertEquals(
            listOf(lyric, credit, credit),
            classifyLyricCreditLines(listOf("很长的真实歌词 - ".repeat(5), "作词：某某", "作曲：某某"))
        )
        assertEquals(listOf(credit, lyric), classifyLyricCreditLines(listOf("作词：某某", "标题")))
        assertEquals(emptyList<LyricCreditLineKind>(), classifyLyricCreditLines(emptyList()))
    }

    @Test
    fun `strong credit helper reports credits and notices only`() {
        assertTrue(isLyricCreditOrNoticeLine("作曲 Composer：某某"))
        assertTrue(isLyricCreditOrNoticeLine("以下歌词翻译由文曲大模型提供"))
        assertFalse(isLyricCreditOrNoticeLine("人声监修：某某"))
        assertFalse(isLyricCreditOrNoticeLine("故事的小黄花"))
    }

    @Test
    fun `platform promotion and licensing notices are removed anywhere`() {
        val lrc = """
            [00:00.00]晴天 - 周杰伦
            [00:01.00]词：周杰伦
            [00:02.00]曲：周杰伦
            [00:03.00]酷狗音乐 就是歌多
            [00:04.00]本作品已获得独家授权
            [00:15.00]故事的小黄花
            [00:20.00]酷狗音乐『万物皆可DJ』企划
            [00:25.00]从出生那年就飘着
            [03:30.00]未经许可 请勿翻唱
            [03:31.00]想听的歌在评 论区
        """.trimIndent()

        assertEquals(listOf("故事的小黄花", "从出生那年就飘着"), parseNeteaseLrc(lrc).map { it.text })
    }

    @Test
    fun `promotion notice rules cover the reported phrases`() {
        listOf(
            "未经著作权人书面许可，不得以任何方式使用",
            "未经许可，禁止翻唱",
            "本作品声明：著作权权利保留，不得擅自使用",
            "本字幕由TME AI技术生成",
            "部分素材源自网络",
            "酷我音乐 特别出品",
            "酷狗星曜计划",
            "星曜计划 原创企划",
            "听国潮，上酷狗",
            "【黑胶复刻】",
            "已获得独家授权",
            "酷狗黑胶复刻版",
            "此歌曲为没有填词的纯音乐，请您欣赏",
            "纯音乐，请欣赏",
            "此歌曲由Vemus未音APP.制作 音乐创作如此简单！",
            "『听DJ, 到中国酷狗』",
            "本歌曲来自〖飓风计划〗",
            "10亿现金激励，千亿流量扶持！",
            "版权所有 未经 许可 请勿 使用"
        ).forEach { assertTrue(it, isLyricCreditOrNoticeLine(it)) }
        listOf(
            "未经风雨 不得不长大",
            "我们已获得了自由 在没有授权的世界",
            "酷狗在叫",
            "纯音乐里的你",
            "我们已获得自由；不需要谁的授权",
            "我们已获得自由却不需要谁的授权",
            "黑胶复刻着我们的回忆"
        ).forEach { assertFalse(it, isLyricCreditOrNoticeLine(it)) }
    }

    @Test
    fun `promotion lines right after the first sung line do not turn it into a title`() {
        val lyrics = listOf(
            entry("故事的小黄花", 1_000L),
            entry("酷狗音乐 就是歌多", 2_000L),
            entry("酷狗星曜计划", 3_000L),
            entry("从出生那年就飘着", 4_000L)
        )

        assertEquals(listOf("故事的小黄花", "从出生那年就飘着"), lyrics.withoutLyricCredits().map { it.text })
    }

    @Test
    fun `promotion line cannot anchor removal of a dashed first lyric`() {
        val lyrics = listOf(
            entry("Hello - it's me", 1_000L),
            entry("酷狗音乐 就是歌多", 2_000L),
            entry("酷狗星曜计划", 2_500L),
            entry("I was wondering", 3_000L)
        )

        assertEquals(listOf("Hello - it's me", "I was wondering"), lyrics.withoutLyricCredits().map { it.text })
    }

    @Test
    fun `promotion line inside the leading credit block is removed with it`() {
        val lyrics = listOf(
            entry("晴天 - 周杰伦", 0L),
            entry("酷狗音乐 就是歌多", 0L),
            entry("词：周杰伦", 0L),
            entry("故事的小黄花", 15_638L)
        )

        assertEquals(listOf("故事的小黄花"), lyrics.withoutLyricCredits().map { it.text })
        assertEquals(LyricCreditLineKind.PROMOTION, classifyLyricCreditLine("酷狗星曜计划"))
    }

    @Test
    fun `pure music notice alone is kept so the lyric view is not emptied`() {
        val lyrics = listOf(entry("纯音乐，请欣赏", 0L))

        assertSame(lyrics, lyrics.withoutLyricCredits())
    }

    @Test
    fun `titles, credits and notices alone leave nothing to sing`() {
        fun sung(vararg texts: String) = texts.mapIndexed { index, text -> entry(text, index * 1_000L) }.hasSungLines()

        assertFalse(sung())
        assertFalse(sung("纯音乐，请欣赏"))
        assertFalse(sung("作曲 : AniFace", "", "此歌曲为没有填词的纯音乐，请您欣赏"))
        assertFalse(sung("海边 - 某某", "作曲：某某", "电吉他：某某", "编曲：某某"))
        assertTrue(sung("作词 : 井迪", "我们啊 爱得沉重"))
        assertTrue(sung("hello goodbye"))
        // 整首都是角色对白时，制作名单不会写到这么后面
        assertTrue(listOf(entry("作词：某某", 0L), entry("他说：你好吗", 30_000L), entry("她说：还不错", 75_000L)).hasSungLines())
    }

    @Test
    fun `generic list overload filters arbitrary line types`() {
        val lines = listOf("作词：某某", "正文一", "正文二", "版权所有")

        assertEquals(listOf("正文一", "正文二"), lines.withoutLyricCredits { it })
    }

    private fun entry(text: String, startMs: Long): LyricEntry {
        return LyricEntry(text = text, startTimeMs = startMs, endTimeMs = startMs + 1_000L)
    }
}
