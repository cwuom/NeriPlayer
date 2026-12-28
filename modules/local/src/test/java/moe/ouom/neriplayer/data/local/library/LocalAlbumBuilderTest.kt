package moe.ouom.neriplayer.data.local.library

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAlbumBuilderTest {

    private fun build(
        songs: List<SongItem>,
        tags: Map<SongItem, LocalTrackTags> = emptyMap()
    ): List<LocalAlbumSummary> = buildLocalAlbums(songs, tags::get, ::directoryOfPath, "Unknown Artist")

    @Test
    fun `tracks follow disc and track tags instead of file names`() {
        val intro = localSong("/storage/emulated/0/Music/Thief/zzz.flac", album = "Thief")
        val second = localSong("/storage/emulated/0/Music/Thief/aaa.flac", album = "Thief")
        val bonus = localSong("/storage/emulated/0/Music/Thief/bonus.flac", album = "Thief")
        val albums = build(
            listOf(bonus, second, intro),
            mapOf(
                intro to LocalTrackTags(trackNumber = 1, year = 2020),
                second to LocalTrackTags(trackNumber = 2, year = 2020),
                bonus to LocalTrackTags(trackNumber = 1, discNumber = 2)
            )
        )

        val album = albums.single()
        assertEquals(listOf(intro, second, bonus), album.songs)
        assertEquals(listOf(1, 1, 2), album.tracks.map { it.discNumber })
        assertEquals(2, album.discCount)
        assertEquals(2020, album.year)
        assertEquals("Artist", album.artist)
        assertFalse(album.variousArtists)
    }

    @Test
    fun `file name numbering is the fallback for untagged files`() {
        val songs = listOf(
            localSong("/storage/emulated/0/Music/Live/10 Encore.mp3", album = "Live"),
            localSong("/storage/emulated/0/Music/Live/02 Second.mp3", album = "Live"),
            localSong("/storage/emulated/0/Music/Live/01 First.mp3", album = "Live")
        )

        assertEquals(listOf(1, 2, 10), build(songs).single().tracks.map { it.trackNumber })
    }

    @Test
    fun `disc sub folders belong to one album`() {
        val songs = listOf(
            localSong("/storage/emulated/0/Music/Alive/CD2/01 b.mp3", album = "Alive"),
            localSong("/storage/emulated/0/Music/Alive/CD1/01 a.mp3", album = "Alive"),
            localSong("/storage/emulated/0/Music/Alive/CD1/02 c.mp3", album = "Alive")
        )

        val album = build(songs).single()
        assertEquals(listOf("01 a.mp3", "02 c.mp3", "01 b.mp3"), album.songs.map { it.localFileName })
        assertEquals(listOf(1, 1, 2), album.tracks.map { it.discNumber })
    }

    @Test
    fun `source labels do not split an album or alter its tracks`() {
        val title = "十一月的萧邦"
        val first = localSong("/music/01 a.flac", album = title)
        val second = localSong("/music/02 b.flac", album = "网易云-$title")
        val third = localSong("/music/03 c.flac", album = "QQ-$title")
        val album = build(listOf(third, second, first)).single()

        assertEquals(title, album.title)
        assertEquals(build(listOf(first)).single().key, album.key)
        assertEquals(listOf(first, second, third), album.songs)
    }

    @Test
    fun `same title by different album artists stays separate`() {
        val first = localSong("/storage/emulated/0/Music/A/1.mp3", album = "Greatest Hits", artist = "A")
        val second = localSong("/storage/emulated/0/Music/B/1.mp3", album = "Greatest Hits", artist = "B")
        val albums = build(
            listOf(first, second),
            mapOf(first to LocalTrackTags(albumArtist = "A"), second to LocalTrackTags(albumArtist = "B"))
        )

        assertEquals(2, albums.size)
        assertNotEquals(albums[0].key, albums[1].key)
        assertEquals(setOf("A", "B"), albums.map { it.artist }.toSet())
    }

    @Test
    fun `same title in different folders stays separate without tags`() {
        val albums = build(
            listOf(
                localSong("/storage/emulated/0/Music/A/1.mp3", album = "Greatest Hits", artist = "A"),
                localSong("/storage/emulated/0/Music/B/1.mp3", album = "Greatest Hits", artist = "B")
            )
        )

        assertEquals(2, albums.size)
    }

    @Test
    fun `compilation in one folder is a single various artists album`() {
        val albums = build(
            listOf(
                localSong("/storage/emulated/0/Music/Mix/01 a.mp3", album = "Mix", artist = "A"),
                localSong("/storage/emulated/0/Music/Mix/02 b.mp3", album = "Mix", artist = "B"),
                localSong("/storage/emulated/0/Music/Mix/03 c.mp3", album = "Mix", artist = "C")
            )
        )

        val album = albums.single()
        assertTrue(album.variousArtists)
        assertEquals("", album.artist)
        assertEquals(3, album.songs.size)
    }

    @Test
    fun `partly tagged album keeps untagged tracks from the same folder`() {
        val tagged = localSong("/storage/emulated/0/Music/Mix/01 a.mp3", album = "Mix", artist = "A")
        val untagged = localSong("/storage/emulated/0/Music/Mix/02 b.mp3", album = "Mix", artist = "B")
        val albums = build(listOf(tagged, untagged), mapOf(tagged to LocalTrackTags(albumArtist = "Various Artists")))

        val album = albums.single()
        assertEquals("Various Artists", album.artist)
        assertEquals(listOf(tagged, untagged), album.songs)
    }

    @Test
    fun `flat folder with clashing track numbers is split by artist`() {
        val albums = build(
            listOf(
                localSong("/storage/emulated/0/Download/01 a.mp3", album = "Best", artist = "A"),
                localSong("/storage/emulated/0/Download/02 a2.mp3", album = "Best", artist = "A"),
                localSong("/storage/emulated/0/Download/01 b.mp3", album = "Best", artist = "B")
            )
        )

        assertEquals(listOf(1, 2), albums.map { it.songs.size }.sorted())
    }

    @Test
    fun `untagged track clashing with the tagged album in its folder is another album`() {
        val tagged = localSong("/storage/emulated/0/Download/01 a.mp3", album = "Best", artist = "A")
        val sameArtist = localSong("/storage/emulated/0/Download/02 a2.mp3", album = "Best", artist = "A")
        val other = localSong("/storage/emulated/0/Download/01 b.mp3", album = "Best", artist = "B")
        val albums = build(listOf(tagged, sameArtist, other), mapOf(tagged to LocalTrackTags(albumArtist = "A")))

        assertEquals(mapOf("A" to listOf(tagged, sameArtist), "B" to listOf(other)), albums.associate { it.artist to it.songs })
    }

    @Test
    fun `splitting untagged songs from a tagged album ignores the playlist order`() {
        fun best(file: String, artist: String) = localSong("/storage/emulated/0/Download/$file", album = "Best", artist = artist)
        val tagged = best("02 a.mp3", "A")
        val ownFirst = best("01 a.mp3", "A")
        val otherB = best("01 b.mp3", "B")
        val otherC = best("01 c.mp3", "C")
        val guest = best("03 g.mp3", "Guest")
        val tags = mapOf(tagged to LocalTrackTags(albumArtist = "A"))
        fun grouped(songs: List<SongItem>) = build(songs, tags).map { album -> album.songs.toSet() }.toSet()

        // B 和 C 互相撞号，谁都不能因为排在前面就并进 A 的专辑；没撞号的客串歌手仍然归回去
        val mixed = listOf(otherB, tagged, guest, otherC)
        val expected = setOf(setOf(tagged, guest), setOf(otherB), setOf(otherC))
        assertEquals(expected, grouped(mixed))
        assertEquals(expected, grouped(mixed.reversed()))

        // 撞号的一方就是专辑艺术家本人时，留在专辑里的是他自己的那一首
        val withOwn = listOf(otherB, ownFirst, tagged)
        val expectedWithOwn = setOf(setOf(ownFirst, tagged), setOf(otherB))
        assertEquals(expectedWithOwn, grouped(withOwn))
        assertEquals(expectedWithOwn, grouped(withOwn.reversed()))
    }

    /** 旧版本下载的歌：专辑艺术家照抄单曲歌手，文件名里也没有编号 */
    private fun downloaded(title: String, artist: String, folder: String = "Download/NeriPlayer", album: String = "Strings in Owl") =
        localSong("/storage/emulated/0/$folder/$title - $artist.flac".replace(" / ", " _ "), album = album, artist = artist)
            .let { it.copy(sourceStableKey = "${it.id}|netease|") }

    private fun copiedTags(songs: List<SongItem>) = songs.associateWith { LocalTrackTags(albumArtist = it.artist) }

    @Test
    fun `duets whose album artist copies the track artists stay in the album`() {
        val solo = downloaded("Vivop", "Empty old City")
        val untagged = downloaded("Looma", "Empty old City")
        val duet = downloaded("Offline Saga", "Empty old City / 水槽")
        val guestFirst = downloaded("Pulse in Flora", "HoYoFair / Empty old City")
        val songs = listOf(duet, guestFirst, untagged, solo)
        val tags = copiedTags(songs - untagged)

        listOf(songs, songs.reversed()).forEach { order ->
            val album = build(order, tags).single()
            assertEquals("Empty old City", album.artist)
            assertFalse(album.variousArtists)
            assertEquals(songs.toSet(), album.songs.toSet())
        }
        // 没有合作曲时专辑还是同一个标识，收藏的排序方式和打开着的页面不会失效
        assertEquals(build(listOf(solo), tags).single().key, build(songs, tags).single().key)
    }

    @Test
    fun `duets without a solo track are grouped by their first artist`() {
        val songs = listOf(downloaded("a", "Empty old City / 水槽"), downloaded("b", "Empty old City / HoYoFair"))

        assertEquals("Empty old City", build(songs, copiedTags(songs)).single().artist)
    }

    @Test
    fun `album artists of files from elsewhere are taken as written`() {
        val solo = downloaded("solo", "A", album = "Christmas")
        val duo = List(2) { downloaded("duo $it", "A / B", album = "Christmas").copy(sourceStableKey = null) }
        val albums = build(duo + solo, copiedTags(duo + solo))

        assertEquals(mapOf("A" to setOf(solo), "A / B" to duo.toSet()), albums.associate { it.artist to it.songs.toSet() })
    }

    @Test
    fun `files that have a track number are taken as written`() {
        val solo = downloaded("solo", "A", album = "Christmas")
        val duo = List(2) { downloaded("duo $it", "A / B", album = "Christmas") }
        val tags = copiedTags(duo + solo).mapValues { (song, tag) -> if (song in duo) tag.copy(trackNumber = 5 + duo.indexOf(song)) else tag }

        assertEquals(mapOf("A" to listOf(solo), "A / B" to duo), build(duo + solo, tags).associate { it.artist to it.songs })
    }

    @Test
    fun `an album made by two artists keeps both names and its own key`() {
        val both = List(2) { downloaded("duo $it", "A / B", album = "Together") }
        val solo = downloaded("solo", "A", album = "Together")
        val duo = build(both, copiedTags(both)).single()
        assertEquals("A / B", duo.artist)
        assertTrue(duo.key.endsWith("artist:a / b"))

        // 有一首歌明确写着专辑是两个人的，单人的那几首不会把合作曲抢走
        val tags = copiedTags(both) + (solo to LocalTrackTags(albumArtist = "A / B"))
        assertEquals("A / B", build(both + solo, tags).single().artist)
    }

    @Test
    fun `same title in another folder does not take over duets`() {
        val solo = List(2) { downloaded("solo $it", "A", folder = "Music/A", album = "Christmas") }
        val duo = List(2) { downloaded("duo $it", "A / B", folder = "Music/A and B", album = "Christmas") }
        val albums = build(solo + duo, copiedTags(solo + duo))

        assertEquals(mapOf("A" to solo.toSet(), "A / B" to duo.toSet()), albums.associate { it.artist to it.songs.toSet() })
    }

    @Test
    fun `duets are left alone when nobody knows their folder`() {
        fun placeless(id: Long, artist: String) = downloaded("song $id", artist, album = "Christmas")
            .copy(localFilePath = null, mediaUri = "content://some.provider/$id", sourceStableKey = "$id|netease|")
        val solo = placeless(1L, "A")
        val duo = placeless(2L, "A / B")

        assertEquals(setOf("A", "A / B"), build(listOf(solo, duo), copiedTags(listOf(solo, duo))).map { it.artist }.toSet())
    }

    @Test
    fun `songs without album go to one unknown album listed last`() {
        val albums = build(
            listOf(
                localSong("/storage/emulated/0/Download/b.mp3"),
                localSong("/storage/emulated/0/Music/Zed/1.mp3", album = "Zed"),
                localSong("/storage/emulated/0/Download/a.mp3", album = "Local Files")
            )
        )

        assertEquals(listOf("Zed", ""), albums.map { it.title })
        val unknown = albums.last()
        assertEquals(LOCAL_UNKNOWN_ALBUM_KEY, unknown.key)
        assertTrue(unknown.isUnknown)
        assertEquals(listOf("a.mp3", "b.mp3"), unknown.songs.map { it.localFileName })
    }

    @Test
    fun `folder name standing in for a missing album tag is not an album`() {
        val memo = localSong("/storage/emulated/0/Download/voice memo.m4a", album = "Download")
        val numbered = localSong("/storage/emulated/0/Music/Fantasy/01 Intro.mp3", album = "Fantasy")
        val tagged = localSong("/storage/emulated/0/Music/Download/song.mp3", album = "Download")
        val albums = build(
            listOf(memo, numbered, tagged),
            mapOf(
                memo to LocalTrackTags(albumMissing = true),
                // 文件名带曲目编号，多半是一张没打标签的专辑放在以专辑命名的文件夹里
                numbered to LocalTrackTags(albumMissing = true),
                tagged to LocalTrackTags()
            )
        )

        assertEquals(listOf("Download", "Fantasy", ""), albums.map { it.title })
        assertEquals(listOf(memo), albums.last().songs)
        assertEquals(listOf(tagged), albums.first().songs)
    }

    @Test
    fun `source labels in folder names do not turn missing tags into albums`() {
        val songs = listOf(
            localSong("/music/网易云-Demo/voice.mp3", album = "网易云-Demo"),
            localSong("/music/Download/voice.mp3", album = "NeteaseDownload").copy(sourceStableKey = "123|netease|")
        )
        val albums = build(songs, songs.associateWith { LocalTrackTags(albumMissing = true) })

        assertTrue(albums.single().isUnknown)
    }

    @Test
    fun `untagged numbered folder keeps its double digit tracks`() {
        val numbered = listOf("01 First.mp3", "02 Second.mp3", "10 Encore.mp3")
            .map { localSong("/storage/emulated/0/Music/Live/$it", album = "Live") }
        val memo = localSong("/storage/emulated/0/Music/Live/memo.mp3", album = "Live")
        // 整个文件夹都没有编号时，数字开头的仍然只是歌名
        val title = localSong("/storage/emulated/0/Download/7 Years.mp3", album = "Download")
        val songs = numbered + memo + title
        val albums = build(songs, songs.associateWith { LocalTrackTags(albumMissing = true) })

        assertEquals(listOf("Live", ""), albums.map { it.title })
        assertEquals(numbered, albums.first().songs)
        assertEquals(listOf(title, memo), albums.last().songs)
    }

    @Test
    fun `file name numbering ignores titles that merely start with a number`() {
        assertNull(parseFileNameNumbering("7 Years.mp3"))
        assertNull(parseFileNameNumbering("1979.mp3"))
        assertEquals(7, parseFileNameNumbering("07 Years.mp3")?.track)
        assertEquals(3, parseFileNameNumbering("3. Song.mp3")?.track)
        val multiDisc = parseFileNameNumbering("2-05 Title.flac")!!
        assertEquals(2, multiDisc.disc)
        assertEquals(5, multiDisc.track)
    }

    @Test
    fun `disc folder names are recognised`() {
        assertEquals(1, discFolderNumber("/Music/Album/CD1"))
        assertEquals(2, discFolderNumber("/Music/Album/Disc 2"))
        assertEquals(3, discFolderNumber("/Music/Album/disk_03"))
        assertNull(discFolderNumber("/Music/Album/CDs"))
        assertNull(discFolderNumber("/Music/Discovery"))
    }
}
