package moe.ouom.neriplayer.data.local.playlist.sort

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * File: moe.ouom.neriplayer.data.local.playlist.sort/PlaylistOrderImportTest
 * Updated: 2026/11/21
 */

import kotlin.coroutines.cancellation.CancellationException
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistOrderImportTest {
    @Test
    fun `plain text keeps one song per line`() {
        val result = parsePlaylistOrderText(
            """
            晴天
            稻香
            七里香
            """.trimIndent()
        )

        assertEquals(
            listOf(
                PlaylistOrderEntry("晴天"),
                PlaylistOrderEntry("稻香"),
                PlaylistOrderEntry("七里香")
            ),
            result.entries
        )
        assertEquals(0, result.skippedLineCount)
    }

    @Test
    fun `index prefix and blank lines are ignored`() {
        val result = parsePlaylistOrderText(
            """
            1. 晴天
            2、稻香

            # 这是注释
            3) 七里香
            """.trimIndent()
        )

        assertEquals(listOf("晴天", "稻香", "七里香"), result.entries.map { it.primary })
    }

    @Test
    fun `first data line is not mistaken for a header`() {
        val result = parsePlaylistOrderText("Track 2 - Someone\nMy Song - Other")

        assertEquals(2, result.entries.size)
        assertEquals("Track 2", result.entries[0].primary)
    }

    @Test
    fun `headerless csv keeps its first row`() {
        val result = parsePlaylistOrderText("晴天,周杰伦\n稻香,周杰伦")

        assertEquals(2, result.entries.size)
        assertEquals("晴天" to "周杰伦", result.entries[0].fields())
    }

    @Test
    fun `csv with header keeps title and artist`() {
        val result = parsePlaylistOrderText(
            """
            歌名,歌手
            晴天,周杰伦
            "Hello, World",Adele
            """.trimIndent()
        )

        assertEquals(2, result.entries.size)
        assertEquals("晴天" to "周杰伦", result.entries[0].fields())
        assertEquals("Hello, World" to "Adele", result.entries[1].fields())
    }

    @Test
    fun `dash separator keeps both fields without assuming orientation`() {
        val result = parsePlaylistOrderText("晴天 - 周杰伦\n周杰伦 – 稻香")

        assertEquals("晴天" to "周杰伦", result.entries[0].fields())
        assertEquals("周杰伦" to "稻香", result.entries[1].fields())
    }

    @Test
    fun `matching accepts both title and artist orientations`() {
        val songs = listOf(
            song(id = 1, name = "晴天", artist = "周杰伦"),
            song(id = 2, name = "稻香", artist = "周杰伦")
        )

        val titleFirst = matchPlaylistOrder(
            songs,
            parsePlaylistOrderText("稻香 - 周杰伦\n晴天 - 周杰伦").entries
        )
        val artistFirst = matchPlaylistOrder(
            songs,
            parsePlaylistOrderText("周杰伦 - 稻香\n周杰伦 - 晴天").entries
        )

        assertEquals(listOf(2L, 1L), titleFirst.orderedSongs.map { it.id })
        assertEquals(listOf(2L, 1L), artistFirst.orderedSongs.map { it.id })
        assertEquals(2, titleFirst.matchedCount)
        assertEquals(2, artistFirst.matchedCount)
    }

    @Test
    fun `songs missing from the file are appended in their original order`() {
        val songs = listOf(
            song(id = 1, name = "A"),
            song(id = 2, name = "B"),
            song(id = 3, name = "C"),
            song(id = 4, name = "D")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("C\nA").entries)

        assertEquals(listOf(3L, 1L, 2L, 4L), match.orderedSongs.map { it.id })
        assertEquals(2, match.matchedCount)
        assertEquals(2, match.appendedCount)
        assertTrue(match.unmatchedEntries.isEmpty())
    }

    @Test
    fun `unmatched entries are reported without dropping songs`() {
        val songs = listOf(song(id = 1, name = "A"), song(id = 2, name = "B"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("A\n不存在的歌\nB").entries)

        assertEquals(listOf(1L, 2L), match.orderedSongs.map { it.id })
        assertEquals(2, match.matchedCount)
        assertEquals(listOf("不存在的歌"), match.unmatchedEntries)
    }

    @Test
    fun `matching ignores case full width characters and punctuation`() {
        val songs = listOf(song(id = 1, name = "晴天 (Live)", artist = "周杰伦"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("晴天（ｌｉｖｅ）").entries)

        assertEquals(listOf(1L), match.orderedSongs.map { it.id })
        assertEquals(1, match.matchedCount)
    }

    @Test
    fun `duplicate titles are matched to distinct songs`() {
        val songs = listOf(
            song(id = 1, name = "Intro", artist = "A"),
            song(id = 2, name = "Intro", artist = "B")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("Intro\nIntro").entries)

        assertEquals(listOf(1L, 2L), match.orderedSongs.map { it.id })
        assertEquals(2, match.matchedCount)
    }

    @Test
    fun `blank document produces no entries`() {
        val result = parsePlaylistOrderText("   \n\n")

        assertTrue(result.entries.isEmpty())
    }

    @Test
    fun `numeric title is not stripped as a row index`() {
        val songs = listOf(song(id = 1, name = "1984", artist = "David Bowie"))

        val parse = parsePlaylistOrderText("1984 - David Bowie")
        val match = matchPlaylistOrder(songs, parse.entries)

        assertEquals("1984" to "David Bowie", parse.entries.single().fields())
        assertEquals(1, match.matchedCount)
        assertEquals(listOf(1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `dash row index is stripped when both fields follow`() {
        val parse = parsePlaylistOrderText("12 - 晴天 - 周杰伦")

        assertEquals("晴天" to "周杰伦", parse.entries.single().fields())
    }

    @Test
    fun `unspaced hyphen stays inside the title`() {
        val songs = listOf(song(id = 1, name = "AC"), song(id = 2, name = "AC-DC"))

        val parse = parsePlaylistOrderText("AC-DC")
        val match = matchPlaylistOrder(songs, parse.entries)

        assertEquals(PlaylistOrderEntry("AC-DC"), parse.entries.single())
        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(1, match.matchedCount)
    }

    @Test
    fun `single row headerless csv keeps title and artist`() {
        val songs = listOf(
            song(id = 1, name = "Hello", artist = "Someone"),
            song(id = 2, name = "Hello", artist = "Adele")
        )

        val parse = parsePlaylistOrderText("Hello,Adele")
        val match = matchPlaylistOrder(songs, parse.entries)

        assertEquals("Hello" to "Adele", parse.entries.single().fields())
        assertEquals(2L, match.orderedSongs.first().id)
    }

    @Test
    fun `fuzzy line does not take a song another line names exactly`() {
        val songs = listOf(song(id = 1, name = "Intro Live"), song(id = 2, name = "Outro"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("Intro\nIntro Live").entries)

        assertEquals(listOf(1L, 2L), match.orderedSongs.map { it.id })
        assertEquals(1, match.matchedCount)
        assertEquals(listOf("Intro"), match.unmatchedEntries)
    }

    @Test
    fun `explicit artist that does not match leaves the row unmatched`() {
        val songs = listOf(
            song(id = 1, name = "Intro", artist = "A"),
            song(id = 2, name = "Intro", artist = "B")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("Intro,A\nIntro,A").entries)

        assertEquals(listOf(1L, 2L), match.orderedSongs.map { it.id })
        assertEquals(1, match.matchedCount)
        assertEquals(listOf("Intro - A"), match.unmatchedEntries)
    }

    @Test
    fun `csv columns are not tried in reverse`() {
        val songs = listOf(song(id = 1, name = "Adele", artist = "Hello"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("title,artist\nHello,Adele").entries)

        assertEquals(0, match.matchedCount)
    }

    @Test
    fun `csv title keeps a leading number`() {
        val songs = listOf(song(id = 1, name = "14", artist = "A"), song(id = 2, name = "3.14", artist = "A"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("3.14,A").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `csv row with an empty title column is skipped`() {
        val result = parsePlaylistOrderText("title,artist\n,Adele\nHello,Adele")

        assertEquals(listOf("Hello" to "Adele"), result.entries.map { it.fields() })
        assertEquals(1, result.skippedLineCount)
    }

    @Test
    fun `whole line matches titles that index and separator rules would cut`() {
        val songs = listOf(
            song(id = 1, name = "A Space Odyssey"),
            song(id = 2, name = "2001: A Space Odyssey"),
            song(id = 3, name = "AC"),
            song(id = 4, name = "AC | DC")
        )

        val match = matchPlaylistOrder(
            songs,
            parsePlaylistOrderText("2001: A Space Odyssey\nAC | DC").entries
        )

        assertEquals(listOf(2L, 4L, 1L, 3L), match.orderedSongs.map { it.id })
        assertEquals(2, match.matchedCount)
    }

    @Test
    fun `symbol only and supplementary plane titles still match`() {
        val songs = listOf(song(id = 1, name = "𠮷"), song(id = 2, name = "!"), song(id = 3, name = "?"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("!\n𠮷").entries)

        assertEquals(listOf(2L, 1L, 3L), match.orderedSongs.map { it.id })
        assertEquals(2, match.matchedCount)
    }

    @Test(timeout = 5_000)
    fun `long whitespace runs are parsed in linear time`() {
        val line = "A" + " ".repeat(200_000) + "- B"

        val result = parsePlaylistOrderText(line)

        assertEquals("A" to "B", result.entries.single().fields())
    }

    @Test
    fun `documents over the row limit are rejected before matching`() {
        val text = (0..MAX_PLAYLIST_ORDER_ENTRIES).joinToString("\n") { "song $it" }

        val result = parsePlaylistOrderText(text)

        assertTrue(result.tooManyEntries)
        assertTrue(result.entries.isEmpty())
    }

    @Test
    fun `preview applies only to the playlist snapshot it was matched against`() {
        val a = song(id = 1, name = "A")
        val b = song(id = 2, name = "B")
        val c = song(id = 3, name = "C")
        val match = matchPlaylistOrder(listOf(a, b, c), parsePlaylistOrderText("C").entries)
        val recoveredB = b.copy(coverUrl = "cover")

        assertEquals(listOf(3L, 1L, 2L), match.orderFor(listOf(a, recoveredB, c))?.map { it.id })
        assertEquals("cover", match.orderFor(listOf(a, recoveredB, c))?.last()?.coverUrl)
        assertNull(match.orderFor(listOf(b, a, c)))
        assertNull(match.orderFor(listOf(a, b)))
        assertNull(match.orderFor(listOf(a, b.copy(customName = "C"), c)))
        assertNull(match.orderFor(listOf(a, b.copy(customArtist = "Other"), c)))
    }

    @Test
    fun `whole line does not beat an exact title and artist`() {
        val songs = listOf(
            song(id = 1, name = "周杰伦《晴天》", artist = "Uploader"),
            song(id = 2, name = "晴天", artist = "周杰伦")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("周杰伦 - 晴天").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `tab separated columns are not retried as a whole line`() {
        val parse = parsePlaylistOrderText("晴天\t周杰伦")

        assertNull(parse.entries.single().wholeLine)
    }

    @Test
    fun `placeholder artist counts as missing artist`() {
        val songs = listOf(song(id = 1, name = "晴天", artist = "未知艺术家"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("周杰伦 - 晴天").entries)

        assertEquals(1, match.matchedCount)
    }

    @Test
    fun `featured artists match in any order`() {
        val songs = listOf(song(id = 1, name = "Other", artist = "Alice"), song(id = 2, name = "Duet", artist = "Alice/Bob"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("Duet,Bob/Alice").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `comma inside a guessed csv title still matches the whole line`() {
        val songs = listOf(song(id = 1, name = "Hello", artist = "Lionel"), song(id = 2, name = "Hello, Goodbye", artist = "The Beatles"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("Hello, Goodbye").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(1, match.matchedCount)
    }

    @Test
    fun `single character title matches its version suffix but prefers the plain song`() {
        val liveOnly = listOf(song(id = 1, name = "光年之外"), song(id = 2, name = "光 (Live)", artist = "陈粒"))
        val both = listOf(song(id = 1, name = "光 (Live)"), song(id = 2, name = "光"))

        val liveMatch = matchPlaylistOrder(liveOnly, parsePlaylistOrderText("陈粒 - 光").entries)
        val plainMatch = matchPlaylistOrder(both, parsePlaylistOrderText("光").entries)

        assertEquals(listOf(2L, 1L), liveMatch.orderedSongs.map { it.id })
        assertEquals(listOf(2L, 1L), plainMatch.orderedSongs.map { it.id })
    }

    @Test
    fun `guessed csv fields win over the whole line fallback`() {
        val songs = listOf(
            song(id = 1, name = "晴天（周杰伦）", artist = "Uploader"),
            song(id = 2, name = "晴天 (Live)", artist = "周杰伦")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("晴天,周杰伦").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `full artist credit wins over a partial overlap`() {
        val songs = listOf(
            song(id = 1, name = "Stay", artist = "Justin Bieber/Alessia Cara"),
            song(id = 2, name = "Stay", artist = "The Kid LAROI/Justin Bieber")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("Stay,Justin Bieber / The Kid LAROI").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `only recognised version suffixes are stripped from titles`() {
        val songs = listOf(song(id = 1, name = "I (Who Have Nothing)"), song(id = 2, name = "I (Live)"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("I").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(1, match.matchedCount)
    }

    @Test
    fun `whole line exact title beats a loose guessed csv field match`() {
        val songs = listOf(
            song(id = 1, name = "Hello God", artist = "Dolly Parton"),
            song(id = 2, name = "Hello, Dolly!", artist = "Louis Armstrong")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("Hello, Dolly!").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `exact title with a partial artist credit beats the whole line`() {
        val songs = listOf(
            song(id = 1, name = "周杰伦《珊瑚海》", artist = "Uploader"),
            song(id = 2, name = "珊瑚海", artist = "周杰伦 / 梁心颐")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("周杰伦 - 珊瑚海").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `dash separated version suffix is recognised`() {
        val songs = listOf(
            song(id = 1, name = "晴天（周杰伦）", artist = "Uploader"),
            song(id = 2, name = "晴天 - Live", artist = "周杰伦")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("晴天,周杰伦").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `rows naming an artist are reserved before title only rows`() {
        val songs = listOf(song(id = 1, name = "Intro", artist = "Alice"), song(id = 2, name = "Intro", artist = "Bob"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("title,artist\nIntro,\nIntro,Alice").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(2, match.matchedCount)
    }

    @Test
    fun `title containing a separator keeps the trailing artist`() {
        val songs = listOf(
            song(id = 1, name = "Wonderwall", artist = "Other"),
            song(id = 2, name = "Wonderwall - Remastered", artist = "Oasis")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("Wonderwall - Remastered - Oasis").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(1, match.matchedCount)
    }

    @Test
    fun `hash prefixed titles are data and hash space lines are comments`() {
        val songs = listOf(song(id = 1, name = "Other"), song(id = 2, name = "#SELFIE", artist = "The Chainsmokers"))

        val csv = parsePlaylistOrderText("title,artist\n# 备注\n#SELFIE,The Chainsmokers")
        val match = matchPlaylistOrder(songs, csv.entries)

        assertEquals(listOf("#SELFIE" to "The Chainsmokers"), csv.entries.map { it.fields() })
        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `full title rows are reserved before version suffix fallbacks`() {
        val songs = listOf(song(id = 1, name = "Intro (Live)"), song(id = 2, name = "Intro (Acoustic)"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("Intro\nIntro (Live)").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(2, match.matchedCount)
    }

    @Test
    fun `rows without commas in a guessed csv keep txt fields`() {
        val songs = listOf(
            song(id = 1, name = "Wonderwall", artist = "Other"),
            song(id = 2, name = "Wonderwall", artist = "Oasis"),
            song(id = 3, name = "Hello, World"),
            song(id = 4, name = "Dear, John")
        )

        val parse = parsePlaylistOrderText("Hello, World\nDear, John\nWonderwall - Oasis")
        val match = matchPlaylistOrder(songs, parse.entries)

        assertEquals("Wonderwall" to "Oasis", parse.entries.last().fields())
        assertEquals(listOf(3L, 4L, 2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(3, match.matchedCount)
    }

    @Test
    fun `full artist credit rows are reserved before partial overlaps`() {
        val songs = listOf(
            song(id = 1, name = "Intro", artist = "Alice / Bob"),
            song(id = 2, name = "Intro", artist = "Alice / Carol")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("Intro,Alice\nIntro,Alice / Bob").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(2, match.matchedCount)
    }

    @Test
    fun `dash rows in a guessed csv keep their txt fields`() {
        val songs = listOf(
            song(id = 1, name = "Hello", artist = "Other"),
            song(id = 2, name = "Hello, Goodbye", artist = "The Beatles")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("The Beatles - Hello, Goodbye").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(1, match.matchedCount)
    }

    @Test
    fun `dash inside a guessed csv title still matches by its columns`() {
        val songs = listOf(
            song(id = 1, name = "晴天", artist = "周杰伦"),
            song(id = 2, name = "晴天 - Live", artist = "周杰伦")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("晴天 - Live,周杰伦").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `comma rows keep their artist among title only rows`() {
        val songs = listOf(
            song(id = 1, name = "Intro", artist = "Bob"),
            song(id = 2, name = "Intro", artist = "Alice"),
            song(id = 3, name = "Outro"),
            song(id = 4, name = "End")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("Intro,Alice\nOutro\nEnd").entries)

        assertEquals(listOf(2L, 3L, 4L, 1L), match.orderedSongs.map { it.id })
        assertEquals(3, match.matchedCount)
    }

    @Test
    fun `csv header wins over a tab inside a quoted field`() {
        val songs = listOf(song(id = 1, name = "Hello", artist = "Alice"), song(id = 2, name = "Hello World", artist = "Alice"))

        val parse = parsePlaylistOrderText("title,artist\n\"Hello\tWorld\",Alice")
        val match = matchPlaylistOrder(songs, parse.entries)

        assertEquals(listOf("Hello\tWorld" to "Alice"), parse.entries.map { it.fields() })
        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertTrue(match.unmatchedEntries.isEmpty())
    }

    @Test
    fun `emoji titles keep their symbol instead of only the variation selector`() {
        val songs = listOf(song(id = 1, name = "❤️"), song(id = 2, name = "♾️"))

        val infinity = matchPlaylistOrder(songs, parsePlaylistOrderText("♾️").entries)
        val heartWithoutSelector = matchPlaylistOrder(songs, parsePlaylistOrderText("❤").entries)

        assertEquals(listOf(2L, 1L), infinity.orderedSongs.map { it.id })
        assertEquals(listOf(1L, 2L), heartWithoutSelector.orderedSongs.map { it.id })
        assertEquals(1, heartWithoutSelector.matchedCount)
    }

    @Test
    fun `numbered comma titles still match by the whole line`() {
        val songs = listOf(song(id = 1, name = "Yesterday"), song(id = 2, name = "Hello, Goodbye"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("1. Hello, Goodbye\n2. Yesterday").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(2, match.matchedCount)
    }

    @Test
    fun `decomposed unicode matches its composed form`() {
        val songs = listOf(
            song(id = 1, name = "Cafe"),
            song(id = 2, name = "Café"),
            song(id = 3, name = "Halo", artist = "Other"),
            song(id = 4, name = "Halo", artist = "Beyoncé")
        )

        val title = matchPlaylistOrder(songs, parsePlaylistOrderText("Café").entries)
        val artist = matchPlaylistOrder(songs, parsePlaylistOrderText("Halo,Beyoncé").entries)

        assertEquals(2L, title.orderedSongs.first().id)
        assertEquals(4L, artist.orderedSongs.first().id)
    }

    @Test
    fun `matching stops when the caller is cancelled`() {
        val songs = listOf(song(id = 1, name = "A"), song(id = 2, name = "B"))
        var checks = 0

        assertThrows(CancellationException::class.java) {
            matchPlaylistOrder(songs, parsePlaylistOrderText("A\nB").entries) {
                checks++
                throw CancellationException("sheet dismissed")
            }
        }
        assertEquals(1, checks)
    }

    @Test
    fun `one tab row does not turn other comma rows into plain titles`() {
        val songs = listOf(
            song(id = 1, name = "Intro", artist = "Bob"),
            song(id = 2, name = "Intro", artist = "Alice"),
            song(id = 3, name = "Outro", artist = "Bob")
        )

        val parse = parsePlaylistOrderText("Intro,Alice\nOutro,\tBob")
        val match = matchPlaylistOrder(songs, parse.entries)

        assertEquals(listOf("Intro" to "Alice", "Outro," to "Bob"), parse.entries.map { it.fields() })
        assertEquals(listOf(2L, 3L, 1L), match.orderedSongs.map { it.id })
    }

    @Test
    fun `comma inside a tab separated title is not a second split`() {
        val entry = parsePlaylistOrderText("Hello, Goodbye\tAdele").entries.single()

        assertEquals("Hello, Goodbye" to "Adele", entry.fields())
        assertTrue(entry.alternativeSplits.isEmpty())
    }

    @Test(timeout = 10_000)
    fun `very long comma line is parsed without splitting every field`() {
        val parse = parsePlaylistOrderText("a,".repeat(1_000_000))

        assertEquals(listOf("a" to "a"), parse.entries.map { it.fields() })
    }

    @Test(timeout = 10_000)
    fun `very long dash line is parsed without splitting every segment`() {
        val entry = parsePlaylistOrderText("a - ".repeat(500_000)).entries.single()

        assertEquals("a", entry.primary)
        assertTrue(entry.alternativeSplits.isEmpty())
    }

    @Test
    fun `numbered title with a separator matches the unsplit title`() {
        val songs = listOf(
            song(id = 1, name = "Champagne Supernova", artist = "Oasis"),
            song(id = 2, name = "Wonderwall - Remastered", artist = "Oasis")
        )

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("1. Wonderwall - Remastered\n2. Champagne Supernova").entries)

        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(2, match.matchedCount)
    }

    @Test
    fun `unstripped whole line wins over its index-stripped form`() {
        val songs = listOf(song(id = 1, name = "A Space Odyssey - Intro"), song(id = 2, name = "2001: A Space Odyssey - Intro"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("2001: A Space Odyssey - Intro").entries)

        assertEquals(2L, match.orderedSongs.first().id)
    }

    @Test
    fun `emoji presentation does not matter between letters`() {
        val songs = listOf(song(id = 1, name = "Other"), song(id = 2, name = "I ❤️ U"))

        val match = matchPlaylistOrder(songs, parsePlaylistOrderText("I ❤ U").entries)

        assertEquals(normalizeMatchKey("I ❤ U"), normalizeMatchKey("I ❤️ U"))
        assertEquals(listOf(2L, 1L), match.orderedSongs.map { it.id })
        assertEquals(1, match.matchedCount)
    }

    @Test
    fun `empty tab column stays an empty artist instead of shifting the album in`() {
        val songs = listOf(song(id = 1, name = "Intro", artist = "Bob"), song(id = 2, name = "Outro", artist = "Alice"))

        val parse = parsePlaylistOrderText("Intro\t\tAlbum\nOutro\tAlice\tAlbum")
        val match = matchPlaylistOrder(songs, parse.entries)

        assertEquals(listOf("Intro" to null, "Outro" to "Alice"), parse.entries.map { it.fields() })
        assertEquals(listOf(1L, 2L), match.orderedSongs.map { it.id })
        assertEquals(2, match.matchedCount)
    }

    private fun PlaylistOrderEntry.fields() = primary to secondary

    private fun song(id: Long, name: String, artist: String = "Artist $id") = SongItem(
        id = id,
        name = name,
        artist = artist,
        album = "Album",
        albumId = 0L,
        durationMs = 1000L,
        coverUrl = null
    )
}
