package moe.ouom.neriplayer.platform.playlistimport.text

import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportFormat
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportOrder
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading
import moe.ouom.neriplayer.platform.playlistimport.link.PlaylistImportLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistTextParserTest {
    @Test
    fun `blank text gives an empty draft`() {
        assertTrue(parsePlaylistImportText("  \n\t ").isEmpty)
        assertEquals(PlaylistImportFormat.EMPTY, parsePlaylistImportText("").format)
    }

    @Test
    fun `title and artist split on a spaced dash`() {
        val draft = parsePlaylistImportText("晴天 - 周杰伦\n七里香 - 周杰伦\n稻香 - 周杰伦")

        assertEquals(PlaylistImportFormat.PLAIN_TEXT, draft.format)
        assertEquals(PlaylistImportOrder.TITLE_FIRST, draft.resolvedOrder)
        assertEquals(listOf("晴天", "七里香", "稻香"), draft.entries.map { it.title })
        assertTrue(draft.entries.all { it.artist == "周杰伦" })
        // 歌手重复出现已经足够确定顺序，不必再保留对调读法
        assertTrue(draft.entries.all { it.alternatives.isEmpty() })
    }

    @Test
    fun `repeated left side is recognised as the artist`() {
        val draft = parsePlaylistImportText("周杰伦 - 晴天\n周杰伦 - 七里香\n林俊杰 - 江南")

        assertEquals(PlaylistImportOrder.ARTIST_FIRST, draft.resolvedOrder)
        assertEquals(listOf("晴天", "七里香", "江南"), draft.entries.map { it.title })
        assertEquals(listOf("周杰伦", "周杰伦", "林俊杰"), draft.entries.map { it.artist })
    }

    @Test
    fun `ambiguous order keeps the swapped reading`() {
        val entry = parsePlaylistImportText("Yellow - Coldplay").entries.single()

        assertEquals("Yellow", entry.title)
        assertEquals("Coldplay", entry.artist)
        assertEquals(listOf(PlaylistImportReading("Coldplay", "Yellow")), entry.alternatives)
    }

    @Test
    fun `explicit order overrides detection`() {
        val draft = parsePlaylistImportText("Coldplay - Yellow", PlaylistImportOrder.ARTIST_FIRST)

        assertEquals("Yellow", draft.entries.single().title)
        assertEquals("Coldplay", draft.entries.single().artist)
        assertTrue(draft.entries.single().alternatives.isEmpty())
    }

    @Test
    fun `list markers durations and file extensions are stripped`() {
        val draft = parsePlaylistImportText(
            """
            1. 晴天 - 周杰伦 04:29
            2、七里香 - 周杰伦 [04:59]
            (3) 稻香 - 周杰伦.mp3
            - 夜曲 - 周杰伦
            """.trimIndent()
        )

        assertEquals(listOf("晴天", "七里香", "稻香", "夜曲"), draft.entries.map { it.title })
        assertEquals(269_000L, draft.entries[0].durationMs)
        assertEquals(299_000L, draft.entries[1].durationMs)
        assertEquals(0L, draft.entries[2].durationMs)
    }

    @Test
    fun `bare numbers are only stripped when the whole list is numbered`() {
        val numbered = parsePlaylistImportText("1 晴天 周杰伦\n2 七里香 周杰伦\n3 稻香 周杰伦")
        assertEquals(listOf("晴天 周杰伦", "七里香 周杰伦", "稻香 周杰伦"), numbered.entries.map { it.title })

        val songTitle = parsePlaylistImportText("7 rings - Ariana Grande")
        assertEquals("7 rings", songTitle.entries.single().title)
    }

    @Test
    fun `book title marks always hold the song name`() {
        val draft = parsePlaylistImportText("周杰伦《晴天》\n《起风了》买辣椒也用券")

        assertEquals(listOf("晴天", "起风了"), draft.entries.map { it.title })
        assertEquals(listOf("周杰伦", "买辣椒也用券"), draft.entries.map { it.artist })
    }

    @Test
    fun `labelled lines and by separator are understood`() {
        val draft = parsePlaylistImportText("歌名：晴天 歌手：周杰伦\nYellow by Coldplay")

        assertEquals("晴天", draft.entries[0].title)
        assertEquals("周杰伦", draft.entries[0].artist)
        assertEquals("Yellow", draft.entries[1].title)
        assertEquals("Coldplay", draft.entries[1].artist)
        // 「Stand by Me」这类歌名本身带 by，整行也要试一次
        assertEquals(listOf(PlaylistImportReading("Yellow by Coldplay")), draft.entries[1].alternatives)
    }

    @Test
    fun `lx music text export uses wide gaps for title artist album`() {
        val draft = parsePlaylistImportText("晴天  周杰伦  叶惠美\n江南  林俊杰  第二天堂")

        assertEquals("晴天", draft.entries[0].title)
        assertEquals("周杰伦", draft.entries[0].artist)
        assertEquals("叶惠美", draft.entries[0].album)
        assertTrue(draft.entries[0].alternatives.isEmpty())
    }

    @Test
    fun `tight dash only splits lines with cjk text`() {
        val cjk = parsePlaylistImportText("晴天-周杰伦").entries.single()
        assertEquals("晴天", cjk.title)
        assertEquals("周杰伦", cjk.artist)
        assertTrue(PlaylistImportReading("晴天-周杰伦") in cjk.alternatives)

        val latin = parsePlaylistImportText("Twenty-One").entries.single()
        assertEquals("Twenty-One", latin.title)
        assertEquals("", latin.artist)
    }

    @Test
    fun `playlist name comes from a label or heading and comments are skipped`() {
        val draft = parsePlaylistImportText("歌单名：通勤\n// 备注\n晴天 - 周杰伦")
        assertEquals("通勤", draft.name)
        assertEquals(1, draft.entries.size)

        assertEquals("跑步", parsePlaylistImportText("# 跑步\n晴天 - 周杰伦").name)
    }

    @Test
    fun `duplicates are counted and removed`() {
        val draft = parsePlaylistImportText("晴天 - 周杰伦\n晴天  -  周杰伦\n稻香 - 周杰伦")

        assertEquals(2, draft.entries.size)
        assertEquals(1, draft.duplicateCount)
    }

    @Test
    fun `entries beyond the cap are truncated`() {
        val text = (1..MAX_PLAYLIST_IMPORT_ENTRIES + 5).joinToString("\n") { "歌曲$it - 歌手$it" }
        val draft = parsePlaylistImportText(text)

        assertEquals(MAX_PLAYLIST_IMPORT_ENTRIES, draft.entries.size)
        assertEquals(5, draft.truncatedCount)
    }

    @Test
    fun `share blurb yields a link and the quoted playlist name`() {
        val draft = parsePlaylistImportText("分享歌单「深夜循环」https://music.163.com/playlist?id=24381616 (@网易云音乐)")

        assertEquals(PlaylistImportFormat.SHARE_LINK, draft.format)
        assertEquals(listOf(PlaylistImportLink.NeteasePlaylist(24381616L)), draft.links)
        assertEquals("深夜循环", draft.name)
        assertTrue(draft.entries.isEmpty())
        assertFalse(draft.isEmpty)
    }

    @Test
    fun `song share lines carry the platform id`() {
        val draft = parsePlaylistImportText(
            "分享周杰伦的单曲《晴天》: https://music.163.com/song?id=186016 (来自@网易云音乐)\n" +
                "https://www.bilibili.com/video/BV1xx411c7mD"
        )

        assertEquals(186016L, draft.entries[0].neteaseSongId)
        assertEquals("晴天", draft.entries[0].title)
        assertEquals("", draft.entries[0].artist)
        assertEquals("BV1xx411c7mD", draft.entries[1].biliBvid)
        assertTrue(draft.links.isEmpty())
    }

    @Test
    fun `kugou code is collected as a link`() {
        val draft = parsePlaylistImportText("酷狗码：40725013")

        assertEquals(listOf(PlaylistImportLink.KugouCode("40725013")), draft.links)
    }

    @Test
    fun `lx music json export is recognised with netease ids`() {
        val json = """
            {"type":"playListPart_v2","data":{"id":"x","name":"我的收藏","list":[
              {"id":"wy_186016","name":"晴天","singer":"周杰伦","source":"wy","interval":"04:29",
               "meta":{"songId":186016,"albumName":"叶惠美","picUrl":"https://p1.music.126.net/a.jpg"}},
              {"id":"kg_1","name":"江南","singer":"林俊杰","source":"kg","interval":"04:27","meta":{"albumName":"第二天堂"}}
            ]}}
        """.trimIndent()
        val draft = parsePlaylistImportText(json)

        assertEquals(PlaylistImportFormat.LX_MUSIC, draft.format)
        assertEquals("我的收藏", draft.name)
        assertEquals(186016L, draft.entries[0].neteaseSongId)
        assertEquals("叶惠美", draft.entries[0].album)
        assertEquals(269_000L, draft.entries[0].durationMs)
        assertEquals("https://p1.music.126.net/a.jpg", draft.entries[0].coverUrl)
        assertNull(draft.entries[1].neteaseSongId)
        assertEquals("林俊杰", draft.entries[1].artist)
    }

    @Test
    fun `generic json picks the largest song array`() {
        val json = """
            {"tags":[{"name":"流行"}],"tracks":[
              {"title":"Yellow","artists":[{"name":"Coldplay"}],"album":{"name":"Parachutes"},"duration_ms":266000},
              {"title":"Fix You","artists":["Coldplay"],"duration":295}
            ]}
        """.trimIndent()
        val draft = parsePlaylistImportText(json)

        assertEquals(PlaylistImportFormat.JSON, draft.format)
        assertEquals(listOf("Yellow", "Fix You"), draft.entries.map { it.title })
        assertEquals("Coldplay", draft.entries[0].artist)
        assertEquals("Parachutes", draft.entries[0].album)
        assertEquals(266_000L, draft.entries[0].durationMs)
        assertEquals(295_000L, draft.entries[1].durationMs)
    }

    @Test
    fun `csv with a header maps columns and quoted commas`() {
        val csv = "Track Name,Artist Name(s),Album Name,Track Duration (ms)\n" +
            "\"Hello, Goodbye\",The Beatles,Magical Mystery Tour,208000\n" +
            "Yellow,Coldplay,Parachutes,266000"
        val draft = parsePlaylistImportText(csv)

        assertEquals(PlaylistImportFormat.TABLE, draft.format)
        assertEquals("Hello, Goodbye", draft.entries[0].title)
        assertEquals("The Beatles", draft.entries[0].artist)
        assertEquals(208_000L, draft.entries[0].durationMs)
        assertEquals("Parachutes", draft.entries[1].album)
    }

    @Test
    fun `markdown table skips the divider row`() {
        val table = "| 歌名 | 歌手 |\n| --- | --- |\n| 晴天 | 周杰伦 |\n| 江南 | 林俊杰 |"
        val draft = parsePlaylistImportText(table)

        assertEquals(PlaylistImportFormat.TABLE, draft.format)
        assertEquals(listOf("晴天", "江南"), draft.entries.map { it.title })
        assertEquals(listOf("周杰伦", "林俊杰"), draft.entries.map { it.artist })
    }

    @Test
    fun `m3u reads extinf as artist then title`() {
        val m3u = "#EXTM3U\n#PLAYLIST:Road Trip\n#EXTINF:266,Coldplay - Yellow\n/music/yellow.mp3\n" +
            "/music/Queen - Bohemian Rhapsody.flac"
        val draft = parsePlaylistImportText(m3u)

        assertEquals(PlaylistImportFormat.M3U, draft.format)
        assertEquals("Road Trip", draft.name)
        assertEquals("Yellow", draft.entries[0].title)
        assertEquals("Coldplay", draft.entries[0].artist)
        assertEquals(266_000L, draft.entries[0].durationMs)
        assertEquals("Bohemian Rhapsody", draft.entries[1].title)
        assertEquals("Queen", draft.entries[1].artist)
    }

    @Test
    fun `merging keeps the first copy and respects the cap`() {
        val base = parsePlaylistImportText("晴天 - 周杰伦\n稻香 - 周杰伦").entries
        val extra = parsePlaylistImportText("稻香 - 周杰伦\n夜曲 - 周杰伦").entries

        val merger = PlaylistImportMerger(base).apply { add(extra) }
        assertEquals(listOf("晴天", "稻香", "夜曲"), merger.entries.map { it.title })
    }

    @Test
    fun `flexible duration understands clock seconds and milliseconds`() {
        assertEquals(225_000L, parseFlexibleDurationMs("03:45"))
        assertEquals(3_725_000L, parseFlexibleDurationMs("1:02:05"))
        assertEquals(225_000L, parseFlexibleDurationMs("225"))
        assertEquals(225_000L, parseFlexibleDurationMs("225000"))
        assertEquals(0L, parseFlexibleDurationMs("abc"))
    }

    @Test
    fun `a bare first line above a list of pairs is the playlist name`() {
        val draft = parsePlaylistImportText("我的收藏\n1. 晴天 - 周杰伦\n2. 七里香 - 周杰伦\n3. 后来 - 刘若英")

        assertEquals("我的收藏", draft.name)
        assertEquals(listOf("晴天", "七里香", "后来"), draft.entries.map { it.title })
    }

    @Test
    fun `a bare first line stays a song when the rest are bare titles too`() {
        val draft = parsePlaylistImportText("晴天\n七里香\n后来")

        assertEquals(null, draft.name)
        assertEquals(listOf("晴天", "七里香", "后来"), draft.entries.map { it.title })
    }

    @Test
    fun `merging reports how many songs fell off the cap`() {
        val base = (1..MAX_PLAYLIST_IMPORT_ENTRIES - 2).map { PlaylistImportEntry("歌曲$it", "歌手") }
        val extra = (1..7).map { PlaylistImportEntry("新歌$it", "歌手") } + base.first()

        val merged = PlaylistImportMerger(base).apply { add(extra) }

        assertEquals(MAX_PLAYLIST_IMPORT_ENTRIES, merged.entries.size)
        // 重复的那首不算被截断
        assertEquals(5, merged.truncatedCount)
        assertEquals(0, PlaylistImportMerger(base).apply { add(extra.take(2)) }.truncatedCount)
        // 已经被挤掉的歌再来一次，不重复计数
        merged.add(extra)
        assertEquals(5, merged.truncatedCount)
    }

    @Test
    fun `a song's own artist list is not mistaken for the track list`() {
        val draft = parsePlaylistImportText(
            """{"tracks":[{"title":"Yellow","artists":[{"name":"Coldplay"},{"name":"Guest"}],""" +
                """"album":{"name":"Parachutes","artists":[{"name":"A"},{"name":"B"},{"name":"C"}]}}]}"""
        )

        assertEquals(listOf("Yellow"), draft.entries.map { it.title })
        assertEquals("Coldplay/Guest", draft.entries.single().artist)
        assertEquals("Parachutes", draft.entries.single().album)
    }

    @Test
    fun `an explicit order also applies to tab separated columns`() {
        val text = "周杰伦\t晴天\t叶惠美\n林俊杰\t江南\t第二天堂"

        val chosen = parsePlaylistImportText(text, PlaylistImportOrder.ARTIST_FIRST)
        assertEquals(listOf("晴天", "江南"), chosen.entries.map { it.title })
        assertEquals(listOf("周杰伦", "林俊杰"), chosen.entries.map { it.artist })
        assertEquals(listOf("叶惠美", "第二天堂"), chosen.entries.map { it.album })
        assertTrue(chosen.entries.all { it.alternatives.isEmpty() })

        // 没人指定时照导出文件的列序读，三列以上不猜
        val auto = parsePlaylistImportText(text)
        assertEquals(listOf("周杰伦", "林俊杰"), auto.entries.map { it.title })
        assertTrue(auto.entries.all { it.alternatives.isEmpty() })
    }

    @Test
    fun `two bare columns keep the swapped reading until an order is chosen`() {
        val auto = parsePlaylistImportText("周杰伦\t晴天").entries.single()
        assertEquals("周杰伦", auto.title)
        assertEquals(listOf(PlaylistImportReading("晴天", "周杰伦")), auto.alternatives)

        val titleFirst = parsePlaylistImportText("晴天\t周杰伦", PlaylistImportOrder.TITLE_FIRST).entries.single()
        assertEquals("晴天", titleFirst.title)
        assertTrue(titleFirst.alternatives.isEmpty())
    }

    @Test(timeout = 3_000)
    fun `share suffixes are stripped and long gaps do not stall the parser`() {
        assertEquals("晴天", parsePlainPlaylistLine("晴天 - 周杰伦 (分享自 @QQ音乐)")?.parts?.first())
        assertEquals(listOf("晴天", "周杰伦"), parsePlainPlaylistLine("晴天 - 周杰伦（来自@网易云音乐）")?.parts)
        // @ 后面不是平台名的不动
        assertTrue(parsePlainPlaylistLine("晴天 - 周杰伦 @某人")!!.parts.last().contains("某人"))

        val gap = " ".repeat(20_000)
        assertEquals(listOf("Song", "Artist"), parsePlainPlaylistLine("Song${gap}Artist")?.parts)
        assertEquals("Song", parsePlainPlaylistLine("Song$gap@ 网易云音乐")?.parts?.single())
    }

    @Test
    fun `a quoted csv cell may span lines and a stray quote does not swallow the rest`() {
        val quoted = parsePlaylistImportText("title,artist\n\"Hello\nWorld\",Singer\nYellow,Coldplay")
        assertEquals(listOf("Hello World", "Yellow"), quoted.entries.map { it.title })
        assertEquals(listOf("Singer", "Coldplay"), quoted.entries.map { it.artist })

        val stray = parsePlaylistImportText("title,artist\n\"Heroes,David Bowie\nYellow,Coldplay\nFix You,Coldplay")
        assertEquals(3, stray.entries.size)
        assertEquals(listOf("Yellow", "Fix You"), stray.entries.drop(1).map { it.title })
    }

    @Test
    fun `track lists grouped under artists are still found`() {
        val draft = parsePlaylistImportText(
            """{"name":"Favorites","artists":[{"name":"Coldplay","tracks":[{"title":"Yellow"},{"title":"Fix You"}]}]}"""
        )

        assertEquals(listOf("Yellow", "Fix You"), draft.entries.map { it.title })
    }

    @Test
    fun `cover addresses in pasted json are kept only for the platforms' own image hosts`() {
        val draft = parsePlaylistImportText(
            """[{"name":"晴天","artist":"周杰伦","picUrl":"https://evil.example/a.jpg"},""" +
                """{"name":"稻香","artist":"周杰伦","picUrl":"http://p1.music.126.net/a.jpg"},""" +
                """{"name":"夜曲","artist":"周杰伦","picUrl":"https://music.126.net.evil.example/a.jpg"}]"""
        )

        assertEquals(listOf(null, "http://p1.music.126.net/a.jpg", null), draft.entries.map { it.coverUrl })
    }

    @Test
    fun `a run of full width spaces does not become a column gap`() {
        assertEquals(listOf("Hello World"), parsePlainPlaylistLine("Hello\u3000\u3000\u3000World")?.parts)
        assertEquals(listOf("Hello", "World"), parsePlainPlaylistLine("Hello    World")?.parts)
    }

    @Test
    fun `every song link on a line becomes a song`() {
        val draft = parsePlaylistImportText("https://music.163.com/song?id=1 https://music.163.com/song?id=2")

        assertEquals(listOf(1L, 2L), draft.entries.map { it.neteaseSongId })
    }

    @Test
    fun `the guessed playlist name is reported and can be switched off`() {
        val text = "Imagine\nYellow - Coldplay\nFix You - Coldplay"

        val guessed = parsePlaylistImportText(text)
        assertEquals("Imagine", guessed.name)
        assertEquals("Imagine", guessed.leadingTitle)
        assertEquals(2, guessed.entries.size)

        val asSong = parsePlaylistImportText(text, firstLineIsSong = true)
        assertEquals(null, asSong.name)
        assertEquals(null, asSong.leadingTitle)
        assertEquals(listOf("Imagine", "Yellow", "Fix You"), asSong.entries.map { it.title })
    }

    @Test
    fun `links to different parts of one video are different songs`() {
        val draft = parsePlaylistImportText(
            "https://www.bilibili.com/video/BV1xx411c7mD\n" +
                "https://www.bilibili.com/video/BV1xx411c7mD?p=3\n" +
                "https://www.bilibili.com/video/BV1xx411c7mD?p=3"
        )

        assertEquals(listOf(null, 3), draft.entries.map { it.biliPage })
        assertEquals(1, draft.duplicateCount)
    }
}
