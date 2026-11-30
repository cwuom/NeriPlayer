package moe.ouom.neriplayer.common.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PinyinSortTextTest {
    @Test
    fun `chinese characters become spaced pinyin and other text is kept`() {
        assertEquals("jiu jie jiao de chang pian dian", pinyinSortText("旧街角的唱片店"))
        assertEquals("Live in shang hai 2024", pinyinSortText("Live in 上海 2024"))
        val latin = "Blue Hour"
        assertSame(latin, pinyinSortText(latin))
    }
}
