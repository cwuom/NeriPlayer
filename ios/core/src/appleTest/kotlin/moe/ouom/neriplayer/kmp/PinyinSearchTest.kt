package moe.ouom.neriplayer.kmp

import com.github.promeg.pinyinhelper.Pinyin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.measureTime
import kotlin.time.measureTimedValue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.SearchGroup
import moe.ouom.neriplayer.kmp.library.SongIndex
import moe.ouom.neriplayer.kmp.library.TextFilter
import moe.ouom.neriplayer.kmp.library.filterGroups
import moe.ouom.neriplayer.kmp.library.rankRows
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/** 汉字转拼音用的是系统自带的表，只有苹果平台能测 */
class PinyinSearchTest {
    private val songs = listOf(
        Song(Platform.NETEASE, "1", "夜曲", "周杰伦", "十一月的萧邦"), Song(Platform.NETEASE, "2", "晴天", "周杰伦", "叶惠美"),
        Song(Platform.NETEASE, "3", "Quiet", "某人"), Song(Platform.NETEASE, "4", "绿色", "陈雪凝"), Song(Platform.NETEASE, "5", "女孩", "韦礼安")
    )

    private suspend fun found(query: String) = SongIndex(songs) { it }.find(query).map { songs[it].id }

    @Test
    fun songsAreFoundByPinyinAndInitials() = runTest {
        assertEquals(listOf("2"), found("qingtian"))
        assertEquals("2", found("qt").first())
        assertEquals(listOf("1", "2"), found("zhoujielun"))
        assertEquals(listOf("1", "2"), found("zjl"))
        assertEquals(listOf("2"), found("zjl qt"))
        assertEquals(listOf("2"), found("yehui"))
        assertEquals(listOf("2"), found("qngtian"), "漏一个字母也找得到")
    }

    /** 和输入法一样用 v 打 ü */
    @Test
    fun umlautsAreTypedAsV() = runTest {
        assertEquals(listOf("nv", "lv", "lv", "lve", "nve", "nu", "lu"), "女绿旅略虐怒路".map(Pinyin::toPinyin))
        assertEquals("4", found("lvse").first())
        assertEquals("5", found("nvhai").first())
    }

    @Test
    fun commonWordsHaveTheirEverydayReading() {
        val words = mapOf(
            "佛系" to "foxi", "古刹" to "gucha", "勒索" to "lesuo", "咳嗽" to "kesou", "天地" to "tiandi", "开拓" to "kaituo", "晟" to "sheng", "漂泊" to "piaobo",
            "爪子" to "zhuazi", "雕琢" to "diaozhuo", "茄子" to "qiezi", "慰藉" to "weijie", "这" to "zhe", "那" to "na", "给" to "gei", "呢" to "ne", "吓" to "xia"
        )
        for ((word, spelling) in words) assertEquals(spelling, word.map(Pinyin::toPinyin).joinToString(""), word)
        // 〇 也算汉字，别的符号不算
        assertEquals("ling", Pinyin.toPinyin('〇'))
        assertFalse(Pinyin.isChinese('é'))
    }

    @Test
    fun smallListsUnderstandPinyinToo() = runTest {
        assertTrue(TextFilter("zjl").matches(listOf("周杰伦")))
        assertTrue(TextFilter("jay zhou").matches(listOf("Jay Chou", "周杰伦")))
        assertFalse(TextFilter("jielun").matches(listOf("介绍")))
        assertEquals(listOf(1), rankRows("junhengqi", listOf(listOf("耳机校正"), listOf("均衡器"))))
        assertEquals(listOf(1, 0), filterGroups("qt", listOf(SearchGroup(listOf("叶惠美"), "以父之名\n晴天"), SearchGroup(listOf("晴天合集"), ""))))
        // 两首歌的首尾不能连起来算
        assertEquals(emptyList(), filterGroups("qt", listOf(SearchGroup(listOf("甲"), "放晴\n天空"))))
    }

    @Test
    fun aLongListAnswersQuickly() = runTest {
        val many = List(5_000) { at -> Song(Platform.NETEASE, "$at", CharArray(6) { '\u4e00' + (at * 31 + it * 977) % 6_000 }.concatToString(), "歌手 ${at % 300}", "专辑 ${at % 700}") }
        val (index, built) = measureTimedValue { SongIndex(many) { it } }
        val asked = measureTime { index.find("qingtian") }
        println("indexed 5000 songs in $built, searched in $asked")
        assertTrue(built.inWholeMilliseconds < 5_000 && asked.inWholeMilliseconds < 1_000, "$built, $asked")
    }
}
