package moe.ouom.neriplayer.platform.subsonic.repository

import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.lyrics.parser.toEditableLyricsText
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubsonicStructuredLyricsTest {
    // 取自 Navidrome 0.66.0 对逐字 LRC 的实际响应
    private val navidrome = """{"kind":"main","lang":"xxx","synced":true,
        "line":[{"start":1000,"value":"夜行 列車 が 走る"},{"start":5000,"value":"Hello night train"},{"start":9000,"value":"plain line"}],
        "cueLine":[
          {"index":0,"start":1000,"end":5000,"value":"夜行 列車 が 走る","cue":[
            {"start":1000,"end":1800,"byteStart":0,"byteEnd":6,"value":"夜行 "},
            {"start":1800,"end":2600,"byteStart":7,"byteEnd":13,"value":"列車 "},
            {"start":2600,"end":3200,"byteStart":14,"byteEnd":17,"value":"が "},
            {"start":3200,"end":5000,"byteStart":18,"byteEnd":23,"value":"走る"}]},
          {"index":1,"start":5000,"end":7000,"value":"Hello night train","cue":[
            {"start":5000,"end":5600,"byteStart":0,"byteEnd":5,"value":"Hello "},
            {"start":5600,"end":6200,"byteStart":6,"byteEnd":11,"value":"night "},
            {"start":6200,"end":7000,"byteStart":12,"byteEnd":16,"value":"train"}]}]}"""

    private fun parse(json: String, durationMs: Long = 12_000L) = parseStructuredLyrics(JSONObject(json), durationMs)

    private fun line(text: String, cues: String) = parse(
        """{"synced":true,"line":[{"start":0,"value":"$text"}],"cueLine":[{"index":0,"cue":[$cues]}]}""").single()

    @Test
    fun `word times cover the whole line and keep the spaces with the word before`() {
        val lines = parse(navidrome)
        assertEquals(
            listOf(WordTiming(1000, 1800, 3), WordTiming(1800, 2600, 3), WordTiming(2600, 3200, 2), WordTiming(3200, 5000, 2)),
            lines[0].words
        )
        assertEquals(listOf(6, 6, 5), lines[1].words?.map { it.charCount })
        lines.take(2).forEach { line -> assertEquals(line.text.length, line.words?.sumOf { it.charCount }) }
        assertNull(lines[2].words)
        assertEquals(listOf(5000L, 7000L, 12_000L), lines.map { it.endTimeMs })
    }

    @Test
    fun `the track offset moves words and lines together`() {
        val lines = parse(navidrome.replace("\"synced\":true", "\"synced\":true,\"offset\":400"))
        assertEquals(600L, lines[0].startTimeMs)
        assertEquals(WordTiming(600, 1400, 3), lines[0].words?.first())
    }

    @Test
    fun `characters outside the basic plane count as two`() {
        val words = line("🎵 é歌", """{"start":0,"end":100,"byteStart":0,"byteEnd":4},{"start":100,"byteStart":5,"byteEnd":6},
            {"start":300,"byteStart":7,"byteEnd":9}""").words
        assertEquals(listOf(WordTiming(0, 100, 3), WordTiming(100, 300, 1), WordTiming(300, 12_000, 1)), words)
    }

    @Test
    fun `text without its own time waits until the word before is over`() {
        val words = line("Oh love love me", """{"start":0,"end":100,"byteStart":0,"byteEnd":1},
            {"start":900,"end":1000,"byteStart":8,"byteEnd":11}""").words
        assertEquals(listOf(WordTiming(0, 100, 2), WordTiming(100, 900, 6), WordTiming(900, 1000, 4), WordTiming(1000, 12_000, 3)), words)
    }

    @Test
    fun `text before the first timed word lights up before it`() {
        val words = line("你好 世界", """{"start":2000,"end":3000,"byteStart":7,"byteEnd":12}""").words
        assertEquals(listOf(WordTiming(0, 2000, 3), WordTiming(2000, 3000, 2)), words)
    }

    @Test
    fun `the last word ends with its line and not with the next one`() {
        val lines = parse("""{"synced":true,"line":[{"start":0,"value":"a b"},{"start":15000,"value":"c"}],
            "cueLine":[{"index":0,"start":0,"end":6000,"cue":[{"start":0,"byteStart":0},{"start":5000,"byteStart":2}]}]}""", 20_000L)
        assertEquals(listOf(WordTiming(0, 5000, 2), WordTiming(5000, 6000, 1)), lines[0].words)
        assertEquals(listOf(6_000L, 20_000L), lines.map { it.endTimeMs })
    }

    @Test
    fun `the end the server gives is kept for lines without word times`() {
        val lines = parse("""{"synced":true,"line":[{"start":1000,"end":3000,"value":"a"},{"start":9000,"end":99000,"value":"b"},
            {"start":10000,"end":9000,"value":"c"}]}""")
        assertEquals(listOf(3_000L, 10_000L, 12_000L), lines.map { it.endTimeMs })
        // 不知道歌曲多长时，估计的长度不能截短服务器给的结束时间
        val last = """{"synced":true,"line":[{"start":10000,"end":18000,"value":"a"}]}"""
        assertEquals(18_000L, parse(last, durationMs = 0L).single().endTimeMs)
        assertEquals(12_000L, parse(last).single().endTimeMs)
    }

    @Test
    fun `an end that is only the start of the last word does not cut that word short`() {
        // Navidrome 0.66.0 对没有结束时间的最后一行这样回答
        val last = """{"synced":true,"line":[{"start":7000,"value":"夜 行"}],"cueLine":[{"index":0,"start":7000,"end":8000,"value":"夜 行","cue":[
            {"start":7000,"end":8000,"byteStart":0,"byteEnd":3},{"start":8000,"byteStart":4,"byteEnd":6}]}]}"""
        assertEquals(listOf(WordTiming(7000, 8000, 2), WordTiming(8000, 12_000, 1)), parse(last).single().words)
        assertEquals(WordTiming(8000, 13_000, 1), parse(last, durationMs = 0L).single().words?.last())
    }

    @Test
    fun `word positions that belong to another text are not used`() {
        val line = parse("""{"synced":true,"line":[{"start":0,"value":"(ooh) love"}],
            "cueLine":[{"index":0,"value":"love","cue":[{"start":0,"byteStart":0,"byteEnd":3}]}]}""").single()
        assertEquals("(ooh) love", line.text)
        assertNull(line.words)
    }

    @Test
    fun `a line that goes on without its own time is saved whole`() {
        val lines = parse(navidrome.replace("plain line", "plain line\\nand its translation"))
        assertEquals("plain line\nand its translation", lines.last().text)
        val saved = parseNeteaseLyricsAuto(lines.toEditableLyricsText())
        assertEquals("plain line and its translation", saved.last().text)
        assertEquals(lines.map { it.words }, saved.map { it.words })
    }

    @Test
    fun `lines without word times survive being saved with the others`() {
        val lines = parse(navidrome)
        val saved = parseNeteaseLyricsAuto(lines.toEditableLyricsText())
        assertEquals(lines.map { it.text }, saved.map { it.text })
        assertEquals(lines.map { it.words }, saved.map { it.words })
    }

    @Test
    fun `a word end that points behind the word gives the same result`() {
        val inclusive = line("夜行 走", """{"start":0,"end":100,"byteStart":0,"byteEnd":5},{"start":100,"end":200,"byteStart":7,"byteEnd":9}""")
        val exclusive = line("夜行 走", """{"start":0,"end":100,"byteStart":0,"byteEnd":6},{"start":100,"end":200,"byteStart":7,"byteEnd":10}""")
        assertEquals(listOf(WordTiming(0, 100, 3), WordTiming(100, 200, 1)), inclusive.words)
        assertEquals(inclusive.words, exclusive.words)
        val touching = line("ab", """{"start":0,"end":100,"byteStart":0,"byteEnd":1},{"start":100,"end":200,"byteStart":1,"byteEnd":2}""")
        assertEquals(listOf(WordTiming(0, 100, 1), WordTiming(100, 200, 1)), touching.words)
    }

    @Test
    fun `a line keeps its text when its word positions cannot be trusted`() {
        val broken = listOf(
            """{"start":0,"byteStart":1,"byteEnd":2},{"start":100,"byteStart":3,"byteEnd":5}""",
            """{"start":0,"byteStart":3,"byteEnd":5},{"start":100,"byteStart":0,"byteEnd":2}""",
            """{"start":0,"byteStart":0,"byteEnd":2},{"start":100,"byteStart":60,"byteEnd":62}""",
            """{"start":200,"byteStart":0,"byteEnd":2},{"start":100,"byteStart":3,"byteEnd":5}""",
            """{"start":0,"byteStart":0,"byteEnd":999}""",
            """{"start":0,"byteStart":0,"byteEnd":3},{"start":100,"byteStart":3,"byteEnd":1}""",
            """{"start":0,"byteStart":0,"byteEnd":5},{"start":100,"byteStart":3,"byteEnd":5}""",
            """{"start":0}"""
        )
        for (cues in broken) {
            val line = line("夜行", cues)
            assertEquals("夜行", line.text)
            assertNull(cues, line.words)
        }
    }

    @Test
    fun `lines sung by several voices at once stay without word times`() {
        val line = parse("""{"synced":true,"line":[{"start":0,"value":"ab"}],"cueLine":[
            {"index":0,"cue":[{"start":0,"byteStart":0,"byteEnd":1}]},{"index":0,"cue":[{"start":9,"byteStart":0,"byteEnd":1}]}]}""").single()
        assertNull(line.words)
    }

    @Test
    fun `the original comes before translations and timed before plain`() {
        val tracks = listOf("""{"kind":"translation","synced":true}""", """{"kind":"main","synced":false}""",
            """{"synced":true}""", """{"kind":"pronunciation"}""").map(::JSONObject)
        val sorted = tracks.originalLyricsFirst()
        assertEquals(listOf(tracks[2], tracks[1], tracks[0], tracks[3]), sorted)
        assertTrue(parse("""{"line":[{"value":" "}]}""").isEmpty())
    }
}
