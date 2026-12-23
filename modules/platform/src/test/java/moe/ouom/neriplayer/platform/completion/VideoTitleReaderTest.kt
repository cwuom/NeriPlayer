package moe.ouom.neriplayer.platform.completion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTitleReaderTest {
    private fun read(title: String, uploader: String = "搬运工") = readVideoTitle(title, uploader)

    private fun firstQuery(title: String) = read(title).precise.first()

    @Test
    fun `the first guess is right for the ways titles are really written`() {
        val expected = mapOf(
            "周杰伦《晴天》MV 官方完整版 4K" to "晴天 周杰伦",
            "【4K修复】周杰伦 - 晴天MV 2160P修复版" to "周杰伦 晴天",
            "YOASOBI「アイドル」 Official Music Video" to "アイドル YOASOBI",
            "Taylor Swift - Shake It Off (Official Video)" to "Taylor Swift Shake It Off",
            "Taylor Swift-Shake It Off (原版无和声伴奏)" to "Taylor Swift Shake It Off",
            "在百万豪装录音棚大声听邓紫棋《光年之外》【Hi-res】" to "光年之外 邓紫棋",
            "【𝐇𝐢-𝐑𝐞𝐬无损音质】｜《晴天》- 周杰伦 -‘故事的小黄花’" to "晴天 周杰伦",
            "【无损Hi-Res】邓紫棋《光年之外》“也许未来遥远在光年之外，我愿守候未知里为你等待”-4K" to "光年之外 邓紫棋",
            "【Hi-Res无损】邓紫棋-泡沫「美丽的泡沫 虽然一刹花火 你所有承诺 虽然都太脆弱」动态歌词" to "邓紫棋 泡沫",
            "“超治愈，好像所有的委屈都找到了出口。”《向云端》— 小霞 / 海洋Bo" to "向云端 小霞",
            "太治愈了！陈粒一首《光》，不知打动了多少人的内心？！" to "光 陈粒",
            "毛不易《雄狮少年》主题曲&片尾曲《无名的人》" to "无名的人 毛不易",
            "【sky光遇】光遇琴谱 江南 林俊杰 完整版sky studio 语瞳原创" to "江南 林俊杰",
            "突然好想你 五月天 动态鼓谱" to "突然好想你 五月天",
            "赵雷-成都_C调原唱_简谱_4K" to "赵雷 成都",
            "[ 可可托海的牧羊人 ]  演唱 ： 王琪" to "演唱 王琪",
            "“程 艾 影”" to "程艾影",
            "P3 晴天 - 周杰伦.flac" to "晴天 周杰伦",
            "03. 晴天" to "晴天",
            "【牵丝戏】【银临/Aki阿杰】没想到能在电视上看到合唱！有生之年系列！" to "牵丝戏 银临"
        )

        val actual = expected.keys.associateWith(::firstQuery)

        assertEquals(expected.entries.joinToString("\n"), actual.entries.joinToString("\n"))
    }

    @Test
    fun `numbers that belong to the name are not taken for a track number`() {
        assertEquals("7 rings Ariana Grande", firstQuery("7 rings - Ariana Grande"))
        assertEquals("1874 陈奕迅", firstQuery("1874 陈奕迅"))
        assertEquals("22 Taylor Swift", firstQuery("22 - Taylor Swift"))
    }

    @Test
    fun `other readings follow from strict to loose`() {
        val reading = read("舞台 王OK 向云端 炒鸡好听 就是找不到音源")

        assertEquals("王OK 向云端 炒鸡 就是找不到", reading.precise.first())
        assertTrue("向云端" in reading.loose)
        assertEquals(listOf("晴天", "晴天 周杰伦"), read("【周杰伦】晴天").precise)
        assertEquals("晴天 搬运工", read("【周杰伦】晴天").loose.first())
    }

    @Test
    fun `long remarks around the name are not searched as the singer`() {
        val reading = read("也许未来遥远在光年之外我愿守候《光年之外》The Greatest Song Of The Whole Year【邓紫棋】")

        assertEquals(listOf("光年之外 邓紫棋", "光年之外"), reading.precise)
    }

    @Test
    fun `once the singer is known every other piece is tried with them`() {
        val queries = read("孙燕姿 遇见 向左走向右走").withSinger("孙燕姿")

        assertTrue("遇见 孙燕姿" in queries)
        assertTrue("向左走向右走 孙燕姿" in queries)
        assertFalse(queries.any { it.trim() == "孙燕姿" })
    }

    @Test
    fun `a film or album in book marks does not hide the song`() {
        assertEquals("无名的人", read("毛不易《雄狮少年》主题曲&片尾曲《无名的人》").titles.first())
        assertEquals("永不想您", read("《永不想您》-谭咏麟-1986年-专辑:《第一滴泪》【无损音质】").titles.first())
        assertEquals("愿戴荣光坠入天渊", read("愿戴荣光坠入天渊｜《鸣潮》卡提希娅主题曲").titles.first())
    }

    @Test
    fun `a title with nothing but quality words gives nothing to search for except the uploader`() {
        val reading = read("【4K】官方MV")

        assertTrue(reading.titles.isEmpty())
        assertTrue(reading.precise.isEmpty())
        assertTrue(reading.loose.isEmpty())
    }

    @Test
    fun `a name counts only where it stands on its own`() {
        val reading = read("【周杰伦】晴天MV")

        assertTrue(reading.names("晴天"))
        assertTrue(reading.names("晴天 (Live)"))
        assertFalse(reading.names("天"))
        assertFalse(reading.names(" "))
        assertTrue(read("偶像アイドル YOASOBI").names("アイドル"))
    }

    @Test
    fun `a word from a long sentence is not a song name`() {
        val sentence = read("千万不要低估情歌王子的含金量")

        assertFalse(sentence.mostlyIs("情歌王子"))
        assertTrue(read("猫咪恋爱循环").mostlyIs("恋爱循环"))
        assertTrue(read("平凡之路+生如夏花").mostlyIs("平凡之路"))
        assertFalse(read("听说《晴天》很好听").mostlyIs("听说"))
    }

    @Test
    fun `one character in a side note is not the name`() {
        assertTrue(read("【sky光遇-瞳】光遇琴谱 化身孤岛的鲸 周深").isStray("瞳"))
        assertFalse(read("陈粒《光》").isStray("光"))
        assertFalse(read("【光】").isStray("光"))
        assertFalse(read("【晴天】周杰伦").isStray("晴天"))
    }

    @Test
    fun `two songs joined together are noticed but two singers are not`() {
        assertTrue(read("告五人《爱人错过×背对背拥抱》").joinsAnother("爱人错过", listOf("告五人")))
        assertTrue(read("告五人《爱人错过×背对背拥抱》").joinsAnother("背对背拥抱", listOf("林俊杰")))
        assertFalse(read("DAOKO × 米津玄師『打上花火』").joinsAnother("打上花火", listOf("daoko")))
        assertFalse(read("打上花火 × 米津玄師").joinsAnother("打上花火", listOf("米津玄师", "米津玄師")))
        assertFalse(read("晴天").joinsAnother("晴天", emptyList()))
    }

    @Test
    fun `singers are recognised in chinese text but short foreign names need room`() {
        val reading = read("陕北女歌手吴采乐翻唱刀郎《罗刹海市》 by Joey")

        assertTrue(reading.mentionsSinger("刀郎"))
        assertFalse(reading.mentionsSinger("Joe"))
        assertFalse(reading.mentionsSinger("郎"))
    }

    @Test
    fun `the person covering a song is the name next to it`() {
        assertEquals("MC张天赋", read("【澳门站】MC张天赋《夜曲》(原唱：周杰伦)").performer)
        assertEquals("Forestella", read("【Forestella】《Bohemian Rhapsody》（原唱：QUEEN）").performer)
        assertNull(read("周杰伦《夜曲》(原唱：周杰伦)").performer)
        assertNull(read("【翻唱】晴天 - 周杰伦").performer)
        assertNull(read("晴天 (原唱：周杰伦)").performer)
        assertNull(read("《晴天》(原唱：周杰伦)").performer)
        assertNull(read("${"很".repeat(30)}《晴天》(原唱：周杰伦)").performer)
    }
}
