package moe.ouom.neriplayer.ui.viewmodel.tab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseDailyRecommendParsingTest {

    @Test
    fun `reasons come from the reason list and fall back to the song itself`() {
        val raw = """
            {"code":200,"data":{
              "dailySongs":[
                {"id":1,"name":"A","reason":"歌曲上的理由"},
                {"id":2,"name":"B","recommendReason":"根据你喜欢的单曲推荐"},
                {"id":3,"name":"C","reason":null},
                {"id":4,"name":"D"}
              ],
              "recommendReasons":[
                {"songId":1,"reason":"超 80% 人播放"},
                {"songId":4,"reason":"  "}
              ]
            }}
        """.trimIndent()

        assertEquals(
            mapOf(1L to "超 80% 人播放", 2L to "根据你喜欢的单曲推荐"),
            parseNeteaseDailyRecommendReasons(raw)
        )
    }

    @Test
    fun `history songs carry reasons the same way`() {
        val raw = """{"code":200,"data":{"songs":[{"id":7,"name":"A","recommendReason":"小众佳作"}]}}"""

        assertEquals(mapOf(7L to "小众佳作"), parseNeteaseDailyRecommendReasons(raw))
    }

    @Test
    fun `a payload without data has no reasons`() {
        assertTrue(parseNeteaseDailyRecommendReasons("""{"code":200}""").isEmpty())
    }

    @Test
    fun `history dates are deduplicated and listed newest first`() {
        val raw = """{"code":200,"data":{"dates":["2026-12-13","2026-12-15","2026-12-14","2026-12-15","oops"]}}"""

        assertEquals(
            listOf("2026-12-15", "2026-12-14", "2026-12-13"),
            parseNeteaseDailyHistoryDates(raw)
        )
    }

    @Test
    fun `accounts without history access simply have no dates`() {
        assertTrue(parseNeteaseDailyHistoryDates("""{"code":400,"message":"仅限会员"}""").isEmpty())
        assertTrue(parseNeteaseDailyHistoryDates("""{"code":200,"data":{}}""").isEmpty())
    }
}
