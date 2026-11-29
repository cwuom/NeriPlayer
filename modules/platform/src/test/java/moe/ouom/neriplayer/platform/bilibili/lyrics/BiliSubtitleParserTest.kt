package moe.ouom.neriplayer.platform.bilibili.lyrics

import moe.ouom.neriplayer.data.model.bilibili.subtitle.BiliSubtitleCue
import moe.ouom.neriplayer.data.model.bilibili.subtitle.BiliSubtitleTrack
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliSubtitleParserTest {
    @Test
    fun `tracks normalize the url and mark generated subtitles`() {
        val tracks = parseBiliSubtitleTracks(JSONObject(SUBTITLE_TRACKS))

        assertEquals(listOf("ai-zh", "zh-CN", "en-US"), tracks.map { it.lan })
        assertEquals(
            listOf(
                "https://aisubtitle.hdslb.com/bfs/ai_subtitle/prod/a.json?auth_key=1",
                "https://i0.hdslb.com/bfs/subtitle/zh.json",
                "https://i0.hdslb.com/x.json"
            ),
            tracks.map { it.url }
        )
        assertEquals(listOf(true, false, false), tracks.map { it.isAiGenerated })
        assertEquals("中文（自动生成）", tracks.first().lanDoc)
        assertEquals(1_497_922_385_058_359_296L, tracks.first().id)
    }

    @Test
    fun `tracks without a usable url or outside a subtitle payload are ignored`() {
        assertTrue(parseBiliSubtitleTracks(null).isEmpty())
        assertTrue(parseBiliSubtitleTracks(JSONObject("""{"subtitles":[]}""")).isEmpty())
        assertTrue(
            parseBiliSubtitleTracks(
                JSONObject("""{"subtitles":[{"id":1,"lan":"zh","subtitle_url":""}]}""")
            ).isEmpty()
        )
    }

    @Test
    fun `selection prefers chinese human subtitles then chinese then any`() {
        val aiChinese = track(lan = "ai-zh", isAi = true)
        val humanChinese = track(lan = "zh-CN")
        val english = track(lan = "en-US")

        assertEquals(humanChinese, selectBiliSubtitleTrack(listOf(aiChinese, humanChinese, english)))
        assertEquals(aiChinese, selectBiliSubtitleTrack(listOf(aiChinese, english)))
        assertEquals(english, selectBiliSubtitleTrack(listOf(english, track(lan = "ja"))))
        assertNull(selectBiliSubtitleTrack(emptyList()))
    }

    @Test
    fun `preferred language wins and falls back to the automatic order`() {
        val aiChinese = track(lan = "ai-zh", isAi = true)
        val humanChinese = track(lan = "zh-CN")
        val english = track(lan = "en-US")
        val tracks = listOf(humanChinese, aiChinese, english)

        assertEquals(aiChinese, selectBiliSubtitleTrack(tracks, preferredLanguage = "ai-zh"))
        assertEquals(english, selectBiliSubtitleTrack(tracks, preferredLanguage = "en-US"))
        assertEquals(
            humanChinese,
            selectBiliSubtitleTrack(tracks, preferredLanguage = "ja")
        )
        assertEquals(humanChinese, selectBiliSubtitleTrack(tracks, preferredLanguage = "  "))
    }

    @Test
    fun `translated track must use another base language`() {
        val primary = track(lan = "zh-CN")
        val sameLanguageAi = track(lan = "ai-zh", isAi = true)
        val english = track(lan = "en-US")
        val japanese = track(lan = "ja")

        assertEquals(
            english,
            selectBiliTranslatedSubtitleTrack(primary, listOf(sameLanguageAi, english, japanese))
        )
        assertNull(selectBiliTranslatedSubtitleTrack(primary, listOf(sameLanguageAi)))
        assertEquals(
            primary,
            selectBiliTranslatedSubtitleTrack(track(lan = "en-US"), listOf(primary))
        )
        assertEquals(
            japanese,
            selectBiliTranslatedSubtitleTrack(
                track(lan = "en-US"),
                listOf(track(lan = "en-GB"), japanese)
            )
        )
        assertNull(
            selectBiliTranslatedSubtitleTrack(
                track(lan = "en-US"),
                listOf(track(lan = "en-GB"), track(lan = "ai-en", isAi = true))
            )
        )
    }

    @Test
    fun `language detection covers generated and regional chinese tags`() {
        listOf("zh", "zh-CN", "zh-Hans", "ai-zh", "ZH-TW").forEach { lan ->
            assertTrue("$lan 应识别为中文", isChineseBiliSubtitleLanguage(lan))
        }
        listOf("", "en-US", "ja", "ai-en").forEach { lan ->
            assertTrue("$lan 不应识别为中文", !isChineseBiliSubtitleLanguage(lan))
        }
    }

    @Test
    fun `cues convert seconds to milliseconds and drop unusable rows`() {
        val cues = parseBiliSubtitleCues(JSONObject(SUBTITLE_BODY))

        assertEquals(
            listOf(
                BiliSubtitleCue(1_860L, 4_460L, "第一句"),
                BiliSubtitleCue(5_820L, 13_250L, "第二句"),
                BiliSubtitleCue(12_000L, 12_000L, "时间倒序")
            ),
            cues
        )
    }

    @Test
    fun `cue payload without a body parses to nothing`() {
        assertTrue(parseBiliSubtitleCues(JSONObject("""{"lang":"zh"}""")).isEmpty())
    }

    @Test
    fun `lyric entries keep one line per start time and guarantee a visible width`() {
        val entries = toBiliSubtitleLyricEntries(
            listOf(
                BiliSubtitleCue(2_000L, 2_000L, "副歌"),
                BiliSubtitleCue(1_000L, 1_800L, "  主歌  "),
                BiliSubtitleCue(2_000L, 2_000L, "副歌"),
                BiliSubtitleCue(3_000L, 3_400L, "   ")
            )
        )

        assertEquals(listOf("主歌", "副歌"), entries.map { it.text })
        assertEquals(listOf(1_000L, 2_000L), entries.map { it.startTimeMs })
        assertEquals(listOf(1_800L, 2_001L), entries.map { it.endTimeMs })
        assertTrue(toBiliSubtitleLyricEntries(emptyList()).isEmpty())
    }

    @Test
    fun `ai subtitle music notes around a line are dropped`() {
        val entries = toBiliSubtitleLyricEntries(
            listOf(
                BiliSubtitleCue(1_000L, 2_000L, "♪ 苍山的月亮又圆了 ♪"),
                BiliSubtitleCue(2_000L, 3_000L, "♪"),
                BiliSubtitleCue(3_000L, 4_000L, "♫♪ 啦啦♪啦 🎵"),
                BiliSubtitleCue(4_000L, 5_000L, "♪ 第一行 ♪\n♪ 第二行 ♪"),
                BiliSubtitleCue(5_000L, 6_000L, "🎵\uFE0F"),
                BiliSubtitleCue(6_000L, 7_000L, "🎵\uFE0F 副歌 🎵\uFE0F"),
                BiliSubtitleCue(7_000L, 8_000L, "♪ 我爱你❤\uFE0F ♪")
            )
        )

        assertEquals(
            listOf("苍山的月亮又圆了", "啦啦♪啦", "第一行\n第二行", "副歌", "我爱你❤\uFE0F"),
            entries.map { it.text }
        )
        assertEquals(listOf(1_000L, 3_000L, 4_000L, 6_000L, 7_000L), entries.map { it.startTimeMs })
    }

    @Test
    fun `human tracks match by primary language while ai tracks need an exact match`() {
        assertTrue(matchesBiliSubtitleLanguage("zh-Hans", "zh-CN"))
        assertTrue(matchesBiliSubtitleLanguage("zh-TW", "zh-Hant"))
        assertFalse(matchesBiliSubtitleLanguage("zh-Hant", "zh-Hans"))
        assertTrue(matchesBiliSubtitleLanguage("en-GB", "en-US"))
        assertTrue(matchesBiliSubtitleLanguage("ai-zh", "ai-zh"))
        assertFalse(matchesBiliSubtitleLanguage("ai-zh", "zh-CN"))
        assertFalse(matchesBiliSubtitleLanguage("zh-CN", "ai-zh"))
        assertFalse(matchesBiliSubtitleLanguage("ja", "zh-CN"))
    }

    @Test
    fun `ai subtitles stay out of the automatic order when disabled`() {
        val ai = track(lan = "ai-zh", isAi = true)
        val human = track(lan = "zh-CN")
        val tracks = listOf(ai, human)

        assertEquals(human, selectBiliSubtitleTrack(tracks, aiSubtitleAllowed = true))
        assertEquals(human, selectBiliSubtitleTrack(tracks, aiSubtitleAllowed = false))
        assertEquals(ai, selectBiliSubtitleTrack(tracks, preferredLanguage = "ai-zh", aiSubtitleAllowed = false))
        assertNull(selectBiliSubtitleTrack(listOf(ai), aiSubtitleAllowed = false))
        assertEquals(ai, selectBiliSubtitleTrack(listOf(ai), aiSubtitleAllowed = true))
    }

    @Test
    fun `candidates keep preferred tracks first and fall back to chinese human tracks`() {
        val english = track(lan = "en-US")
        val chinese = track(lan = "zh-CN")
        val aiChinese = track(lan = "ai-zh", isAi = true)

        val preferred = biliSubtitleTrackCandidates(
            tracks = listOf(english, chinese, aiChinese),
            preferredLanguage = "en-US"
        )
        assertEquals(english, preferred.first())

        val automatic = biliSubtitleTrackCandidates(tracks = listOf(english, aiChinese, chinese))
        assertEquals(listOf(chinese, aiChinese, english), automatic)
    }

    @Test
    fun `chinese script preference keeps simplified and traditional apart`() {
        assertTrue(matchesBiliSubtitleLanguage("zh-TW", "zh-Hant"))
        assertTrue(matchesBiliSubtitleLanguage("zh-CN", "zh-Hans"))
        assertTrue(matchesBiliSubtitleLanguage("zh-Hans", "zh"))
        assertFalse(matchesBiliSubtitleLanguage("zh-CN", "zh-Hant"))
        assertFalse(matchesBiliSubtitleLanguage("zh-TW", "zh-Hans"))
        assertEquals(
            "zh-TW",
            selectBiliSubtitleTrack(
                tracks = listOf(track("zh-CN"), track("zh-TW")),
                preferredLanguage = "zh-Hant"
            )?.lan
        )
    }

    @Test
    fun `ai translated track is skipped when ai subtitles are disabled`() {
        val human = track("zh-CN")
        val aiEnglish = track("en-US", isAi = true)
        val tracks = listOf(human, aiEnglish)

        assertEquals(aiEnglish, selectBiliTranslatedSubtitleTrack(human, tracks))
        assertNull(
            selectBiliTranslatedSubtitleTrack(
                primary = human,
                tracks = tracks,
                aiSubtitleAllowed = false
            )
        )
    }

    private fun track(lan: String, isAi: Boolean = false): BiliSubtitleTrack =
        BiliSubtitleTrack(
            id = lan.hashCode().toLong(),
            lan = lan,
            lanDoc = lan,
            url = "https://example.invalid/$lan.json",
            isAiGenerated = isAi
        )

    private companion object {
        const val SUBTITLE_TRACKS = """
            {"allow_submit":false,"lan":"","lan_doc":"","subtitles":[
              {"id":1497922385058359296,"lan":"ai-zh","lan_doc":"中文（自动生成）",
               "is_lock":false,"subtitle_url":"//aisubtitle.hdslb.com/bfs/ai_subtitle/prod/a.json?auth_key=1",
               "type":1,"id_str":"1497922385058359296","ai_type":0,"ai_status":2},
              {"id":2,"lan":"zh-CN","lan_doc":"中文（简体）","is_lock":false,
               "subtitle_url":"https://i0.hdslb.com/bfs/subtitle/zh.json","type":0},
              {"id":3,"lan":"en-US","lan_doc":"English","is_lock":false,
               "subtitle_url":"http://i0.hdslb.com/x.json","type":0},
              {"id":4,"lan":"ja","lan_doc":"","is_lock":false,"subtitle_url":"","type":0}
            ]}
        """

        const val SUBTITLE_BODY = """
            {"font_size":0.4,"font_color":"#FFFFFF","type":"AIsubtitle","lang":"zh","body":[
              {"from":1.86,"to":4.46,"sid":1,"location":2,"content":"第一句","music":0.0},
              {"from":5.82,"to":13.25,"sid":2,"location":2,"content":"  第二句  ","music":0.0},
              {"from":3.0,"to":3.5,"sid":3,"location":2,"content":"   ","music":0.0},
              {"from":12.0,"to":11.0,"sid":4,"location":2,"content":"时间倒序","music":0.0},
              {"sid":5,"location":2,"content":"缺少时间","music":0.0}
            ]}
        """
    }
}
