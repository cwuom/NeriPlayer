package moe.ouom.neriplayer.data.roaming

import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackMood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoamingCatalogTest {
    private fun song(id: Int, name: String = "song $id", lyric: String? = null) =
        SongItem(id.toLong(), name, "artist", "album", 1L, 200_000L, null, matchedLyric = lyric)

    private fun mood(vararg shares: Pair<MusicMood, Float>, tags: List<String> = emptyList()) =
        TrackMood(shares.map { MoodShare(it.first, it.second) }, tags, source = InsightSource.Local)

    private fun catalog(analyzed: List<Pair<SongItem, TrackMood>>, missing: Int = 0) = RoamingCatalog.of(
        analyzed.map { it.first } + List(missing) { song(10_000 + it) },
        analyzed.associate { (song, mood) -> song.stableKey() to mood }
    )

    private fun same(count: Int, mood: TrackMood, from: Int = 0) = List(count) { song(from + it) to mood }

    @Test
    fun `a large library needs thirty analyzed songs`() {
        val calm = mood(MusicMood.Calm to 1f)
        val almost = catalog(same(29, calm), missing = 500)
        assertEquals(30, almost.required)
        assertFalse(almost.ready)
        assertFalse(almost.tooSmall)
        assertTrue(catalog(same(30, calm), missing = 499).ready)
    }

    @Test
    fun `a small playlist needs most of its songs but never fewer than ten`() {
        val calm = mood(MusicMood.Calm to 1f)
        assertEquals("one or two songs of twenty may have no audio", 16, catalog(same(15, calm), missing = 5).required)
        assertFalse(catalog(same(15, calm), missing = 5).ready)
        assertTrue(catalog(same(16, calm), missing = 4).ready)

        val tiny = catalog(same(9, calm))
        assertTrue("analyzing everything would still not be enough", tiny.tooSmall)
        assertFalse(tiny.ready)
        val ten = catalog(same(10, calm))
        assertTrue(ten.ready)
        assertFalse(ten.tooSmall)
        assertTrue(catalog(emptyList()).tooSmall)
    }

    @Test
    fun `a song in two playlists is counted once and an empty answer is not an analysis`() {
        val twice = song(1)
        val unknown = song(2)
        val tagged = song(3)
        val catalog = RoamingCatalog.of(
            listOf(twice, unknown, twice, tagged),
            mapOf(
                twice.stableKey() to mood(MusicMood.Sad to 1f), unknown.stableKey() to mood(),
                tagged.stableKey() to mood(tags = listOf("流行"))
            )
        )
        assertEquals(listOf(twice, tagged), catalog.tracks.map { it.song })
        assertEquals(listOf(unknown), catalog.unanalyzed)
        assertEquals(3, catalog.total)
    }

    @Test
    fun `songs from the statistics are recognized by the key they were saved with`() {
        val listed = song(1)
        val sad = mood(MusicMood.Sad to 1f)
        val catalog = RoamingCatalog.of(
            listOf(listed), mapOf(listed.stableKey() to sad, "saved-key" to sad),
            played = listOf(listed.stableKey() to song(1, "older copy"), "saved-key" to song(2), "unknown" to song(3))
        )
        assertEquals("the copy in the playlist knows more about the song", listOf("song 1", "song 2"), catalog.tracks.map { it.song.name })
        assertEquals(listOf("song 3"), catalog.unanalyzed.map { it.name })
    }

    @Test
    fun `playlists appear once a mood or a kind has enough songs and the longest comes first`() {
        val sad = same(8, mood(MusicMood.Sad to 1f, tags = listOf("流行-华语流行")))
        val calm = same(7, mood(MusicMood.Calm to 1f, tags = listOf("流行-欧美流行", "爵士")), from = 100)
        val mixes = catalog(sad + calm).mixes
        assertEquals("sad songs do not fill a scene by themselves", emptyList<RoamingMix<SongItem>>(), mixes.filter { it.choice.scene != null })
        assertEquals(
            listOf(
                RoamingChoice(kinds = setOf(RoamingKind.Language(RoamingLanguage.WESTERN))), RoamingChoice(kinds = setOf(RoamingKind.Genre("流行"))),
                RoamingChoice(feeling = RoamingFeeling.SAD)
            ),
            mixes.map { it.choice }
        )
        assertEquals(listOf(15, 15, 8), mixes.map { it.size })
        assertEquals(listOf(15, 15, 8), mixes.map { it.songs.size })
    }

    @Test
    fun `several playlists together hold every song once`() {
        val sadPop = same(8, mood(MusicMood.Sad to 1f, tags = listOf("流行")))
        val calmPop = same(9, mood(MusicMood.Calm to 1f, tags = listOf("流行")), from = 100)
        val happy = same(10, mood(MusicMood.Happy to 1f), from = 200)
        val catalog = catalog(sadPop + calmPop + happy)
        val sad = RoamingChoice(feeling = RoamingFeeling.SAD)
        val pop = RoamingChoice(kinds = setOf(RoamingKind.Genre("流行")))
        val together = catalog.songsIn(setOf(sad, pop)).map { it.id }
        assertEquals(17, together.size)
        assertEquals((sadPop + calmPop).map { it.first.id }.toSet(), together.toSet())
        assertEquals(emptyList<SongItem>(), catalog.songsIn(emptySet()))
        assertEquals("a playlist that is gone adds nothing", 8, catalog.songsIn(setOf(sad, RoamingChoice(feeling = RoamingFeeling.TENSE))).size)
    }

    @Test
    fun `only songs that changed are sorted again`() {
        val calm = mood(MusicMood.Calm to 1f)
        val songs = List(4) { song(it, lyric = "[00:10.00]line") }
        fun read(songs: List<SongItem>, moods: List<TrackMood>, known: RoamingCatalog<SongItem>?) =
            RoamingCatalog.of(songs, songs.mapIndexed { index, song -> song.stableKey() to moods[index] }.toMap(), known = known)
        val before = read(songs, List(4) { calm }, known = null)
        val again = read(songs, List(4) { calm }, known = before)
        assertTrue(before.tracks.indices.all { before.tracks[it] === again.tracks[it] })
        assertTrue("nothing to work out again", before.hasSameSongs(again))

        val sad = mood(MusicMood.Sad to 1f)
        val sung = songs.toMutableList().also { it[1] = song(1, lyric = "[00:10.00]别的歌词"); it[2] = song(2, name = "renamed", lyric = "[00:10.00]line") }
        val changed = read(sung, listOf(sad, calm, calm, calm), known = before)
        assertEquals(listOf(false, false, false, true), before.tracks.indices.map { before.tracks[it] === changed.tracks[it] })
        assertEquals(sad, changed.tracks[0].mood)
        assertEquals(RoamingLanguage.CHINESE, changed.tracks[1].language)
        assertEquals("renamed", changed.tracks[2].song.name)
        assertFalse(before.hasSameSongs(changed))
    }

    @Test
    fun `reading a large library again waits longer`() {
        assertEquals(1.seconds, roamingRest(5.milliseconds))
        assertEquals(1.seconds, roamingRest(40.milliseconds))
        assertEquals(10.seconds, roamingRest(400.milliseconds))
    }

    @Test
    fun `the closest songs lead a mood playlist and passing moods stay out`() {
        val mostly = song(1) to mood(MusicMood.Calm to 0.6f, MusicMood.Energetic to 0.4f)
        val fully = song(2) to mood(MusicMood.Calm to 1f)
        val barely = song(3) to mood(MusicMood.Energetic to 0.8f, MusicMood.Calm to 0.2f)
        val mix = catalog(listOf(mostly, fully, barely)).mix(RoamingChoice(feeling = RoamingFeeling.CALM))
        assertEquals(listOf(2L, 1L), mix.songs.map { it.id })
    }

    @Test
    fun `mood and kind are applied together`() {
        val sadJazz = same(2, mood(MusicMood.Sad to 1f, tags = listOf("爵士")))
        val sadRock = same(3, mood(MusicMood.Sad to 1f, tags = listOf("摇滚")), from = 10)
        val happyJazz = same(4, mood(MusicMood.Happy to 1f, tags = listOf("爵士")), from = 20)
        val catalog = catalog(sadJazz + sadRock + happyJazz)
        val choice = RoamingChoice(RoamingFeeling.SAD, kinds = setOf(RoamingKind.Genre("爵士")))
        assertEquals(setOf(0L, 1L), catalog.shuffled(choice).map { it.id }.toSet())
        assertEquals(2, catalog.countOf(choice))
        assertEquals(9, catalog.countOf(RoamingChoice()))
        assertEquals(0, catalog.countOf(RoamingChoice(kinds = setOf(RoamingKind.Genre("古典")))))
    }

    @Test
    fun `several kinds take every song that is one of them`() {
        val calm = mood(MusicMood.Calm to 1f)
        val jazz = same(2, calm.copy(tags = listOf("爵士")))
        val rock = same(3, calm.copy(tags = listOf("摇滚")), from = 10)
        val both = same(1, calm.copy(tags = listOf("爵士", "摇滚")), from = 20)
        val folk = same(4, calm.copy(tags = listOf("民谣")), from = 30)
        val catalog = catalog(jazz + rock + both + folk)
        val choice = RoamingChoice(kinds = setOf(RoamingKind.Genre("爵士"), RoamingKind.Genre("摇滚")))
        assertEquals("a song that is both comes once", setOf(0L, 1L, 10L, 11L, 12L, 20L), catalog.shuffled(choice).map { it.id }.toSet())
        assertEquals(6, catalog.shuffled(choice).size)
        assertEquals(6, catalog.countOf(choice))
        assertEquals(6, catalog.mix(choice).songs.size)
        assertEquals("one without songs takes nothing away", 6, catalog.countOf(choice.copy(kinds = choice.kinds + RoamingKind.Genre("古典"))))
    }

    @Test
    fun `a scene has its own playlist and can be combined with a mood`() {
        val calm = same(8, mood(MusicMood.Calm to 1f))
        val wild = same(9, mood(MusicMood.Energetic to 1f), from = 100)
        val sad = same(10, mood(MusicMood.Sad to 1f), from = 200)
        val catalog = catalog(calm + wild + sad)
        val scenes = catalog.mixes.mapNotNull { mix -> mix.choice.scene?.let { it to mix.songs.size } }
        assertEquals(
            "the longest first and as listed when they are as long as each other",
            listOf(RoamingScene.WORKOUT to 9, RoamingScene.COMMUTE to 9, RoamingScene.STUDY to 8, RoamingScene.CAFE to 8, RoamingScene.SLEEP to 8), scenes
        )

        assertEquals("a quiet sad song is fine for studying", 10, catalog.countOf(RoamingChoice(RoamingFeeling.SAD, RoamingScene.STUDY)))
        assertEquals("but not for a workout", 0, catalog.countOf(RoamingChoice(RoamingFeeling.SAD, RoamingScene.WORKOUT)))
        assertEquals(8, catalog.countOf(RoamingChoice(scene = RoamingScene.STUDY)))
    }

    @Test
    fun `instrumental music leads the playlist for studying`() {
        val sung = song(1) to mood(MusicMood.Calm to 1f)
        val piano = song(2) to mood(MusicMood.Calm to 1f, tags = listOf("纯音乐"))
        assertEquals(listOf(2L, 1L), catalog(listOf(sung, piano)).mix(RoamingChoice(scene = RoamingScene.STUDY)).songs.map { it.id })
        assertEquals("singing does not matter here", listOf(1L, 2L), catalog(listOf(sung, piano)).mix(RoamingChoice()).songs.map { it.id })
    }

    @Test
    fun `the moods offered first are the ones asked for most`() {
        val first = listOf(RoamingFeeling.HAPPY, RoamingFeeling.ENERGETIC, RoamingFeeling.SAD, RoamingFeeling.LONGING)
        assertEquals(first, RoamingFeeling.entries.take(4))
    }

    @Test
    fun `every start has its own order and close songs usually come first`() {
        val close = same(20, mood(MusicMood.Happy to 1f))
        val loose = same(20, mood(MusicMood.Happy to 0.4f, MusicMood.Tense to 0.6f), from = 100)
        val catalog = catalog(close + loose)
        val happy = RoamingChoice(feeling = RoamingFeeling.HAPPY)
        val first = catalog.shuffled(happy, Random(1)).map { it.id }
        assertEquals(40, first.toSet().size)
        assertNotEquals(first, catalog.shuffled(happy, Random(2)).map { it.id })
        val closeInFront = (0 until 50).sumOf { seed -> catalog.shuffled(happy, Random(seed)).take(10).count { it.id < 100 } }
        assertTrue("$closeInFront of 500", closeInFront > 350)
    }

    @Test
    fun `only the most common genres are offered`() {
        val tags = List(12) { "genre $it" }
        val analyzed = tags.flatMapIndexed { index, tag -> same(8 + index, mood(MusicMood.Tense to 1f, tags = listOf(tag)), from = index * 100) }
        val genres = catalog(analyzed).kinds.filterIsInstance<RoamingKind.Genre>()
        assertEquals(tags.reversed().take(8), genres.map { it.name })
    }

    @Test
    fun `choices survive being saved`() {
        val kinds = listOf(RoamingKind.Instrumental, RoamingKind.Genre("流行")) + RoamingLanguage.entries.map(RoamingKind::Language)
        for (kind in kinds) assertEquals(kind, RoamingKind.of(kind.key))
        assertEquals("what it does not know is left out", kinds.toSet(), RoamingKind.of(kinds.map { it.key } + "language:MARTIAN"))
        assertEquals("the order does not depend on what was tapped first", kinds.sortedWith(RoamingKind.Order), kinds.reversed().sortedWith(RoamingKind.Order))
        for (broken in listOf("", "genre:", "genre: ", "language:KLINGON", "other")) assertNull(RoamingKind.of(broken))
        assertEquals("every mood belongs to a feeling", MusicMood.entries.toSet(), MusicMood.entries.filterTo(HashSet()) { mood ->
            RoamingFeeling.entries.any { it.leads(mood(mood to 1f)) }
        })
    }

    @Test
    fun `playlists take covers that no other one shows yet`() {
        val both = mood(MusicMood.Sad to 0.5f, MusicMood.Longing to 0.5f)
        val songs = List(8) { song(it).copy(coverUrl = if (it == 0) null else "cover $it") }
        val catalog = catalog(songs.map { it to both })
        catalog.prepare()
        val covers = catalog.mixes.map { catalog.coverOf(it.choice) }
        assertTrue(covers.size > 1 && null !in covers)
        assertEquals(covers.size, covers.distinct().size)
        val first = catalog.mixes.first().choice
        assertEquals("the range does not change the cover", catalog.coverOf(first), catalog.coverOf(first.copy(sources = setOf("local:1"))))
        assertNull(catalog(same(8, both)).coverOf(first))
    }
}
