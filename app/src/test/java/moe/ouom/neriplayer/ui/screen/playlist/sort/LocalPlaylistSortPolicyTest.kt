package moe.ouom.neriplayer.ui.screen.playlist.sort

import java.util.Locale
import moe.ouom.neriplayer.data.local.library.LocalTrackTagRecord
import moe.ouom.neriplayer.data.local.library.localTrackTagKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import moe.ouom.neriplayer.platform.netease.mapping.NeteaseAlbumPlacement
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaylistSortPolicyTest {
    private val collator = localPlaylistTitleCollator(Locale.ENGLISH)

    private fun song(
        id: Long,
        name: String = "Song $id",
        artist: String = "Artist",
        album: String = "Album",
        durationMs: Long = 180_000L,
        addedAt: Long = 0L,
        membershipAddedAtMs: Long? = null,
        customName: String? = null
    ) = SongItem(
        id = id, name = name, artist = artist, album = album, albumId = 0L, durationMs = durationMs,
        coverUrl = null, addedAt = addedAt, membershipAddedAtMs = membershipAddedAtMs, customName = customName
    )

    private fun sort(
        songs: List<SongItem>,
        field: LocalPlaylistSortField,
        descending: Boolean,
        stats: Map<Long, LocalPlaylistSongPlayStats> = emptyMap()
    ) = sortLocalPlaylistSongs(
        songs = songs,
        order = LocalPlaylistSortOrder(field, descending),
        statsFor = { stats[it.id] },
        collator = collator
    ).map { it.id }

    @Test
    fun `custom order keeps the stored list and descending reverses it`() {
        val songs = listOf(song(1), song(2), song(3))
        assertSame(songs, sortLocalPlaylistSongs(songs, LocalPlaylistSortOrder.Default, { null }, collator = collator))
        assertEquals(listOf(3L, 2L, 1L), sort(songs, LocalPlaylistSortField.CUSTOM, descending = true))
    }

    @Test
    fun `title sort ignores case uses the edited name and keeps ties in custom order`() {
        val songs = listOf(
            song(1, name = "beta"),
            song(2, name = "Alpha"),
            song(3, name = "zulu", customName = "Alpha"),
            song(4, name = "alpha")
        )
        assertEquals(listOf(2L, 3L, 4L, 1L), sort(songs, LocalPlaylistSortField.TITLE, descending = false))
        // 降序只反转取值比较，相同取值仍按原顺序，不同设备结果一致
        assertEquals(listOf(1L, 2L, 3L, 4L), sort(songs, LocalPlaylistSortField.TITLE, descending = true))
    }

    @Test
    fun `chinese titles interleave with latin titles by pinyin`() {
        val songs = listOf(
            song(1, name = "晚风信笺"),
            song(2, name = "Velvet Skyline"),
            song(3, name = "Afterglow"),
            song(4, name = "旧街角的唱片店"),
            song(5, name = "Blue Hour"),
            song(6, name = "一万次晴天")
        )
        assertEquals(listOf(3L, 5L, 4L, 2L, 1L, 6L), sort(songs, LocalPlaylistSortField.TITLE, descending = false))
        // 中文环境的排序器也必须穿插，而不是把汉字整体排到一边
        val chinese = sortLocalPlaylistSongs(
            songs, LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, false), { null },
            collator = localPlaylistTitleCollator(Locale.SIMPLIFIED_CHINESE)
        ).map { it.id }
        assertEquals(listOf(3L, 5L, 4L, 2L, 1L, 6L), chinese)
    }

    private fun localSong(path: String, album: String, artist: String = "Artist") = SongItem(
        id = path.hashCode().toLong(), name = path.substringAfterLast('/'), artist = artist, album = album, albumId = 0L,
        durationMs = 180_000L, coverUrl = null, mediaUri = path, localFilePath = path, localFileName = path.substringAfterLast('/')
    )

    @Test
    fun `file names sort their numbers by value`() {
        val songs = listOf("10.mp3", "b.mp3", "2.mp3", "1.mp3").map { localSong("/m/$it", "Album") }
        fun sorted(descending: Boolean) = sortLocalPlaylistSongs(
            songs, LocalPlaylistSortOrder(LocalPlaylistSortField.FILE_NAME, descending), { null }, collator = collator
        ).map { it.localFileName }

        assertEquals(listOf("1.mp3", "2.mp3", "10.mp3", "b.mp3"), sorted(descending = false))
        assertEquals(listOf("b.mp3", "10.mp3", "2.mp3", "1.mp3"), sorted(descending = true))
    }

    private fun sortByTrack(songs: List<SongItem>, tags: Map<SongItem, LocalTrackTags> = emptyMap(), descending: Boolean = false) =
        sortLocalPlaylistSongs(
            songs = songs,
            order = LocalPlaylistSortOrder(LocalPlaylistSortField.TRACK_NUMBER, descending),
            statsFor = { null },
            collator = collator,
            tagsOf = tags::get
        )

    @Test
    fun `track number sort groups by album then follows disc and track`() {
        val blueDisc2 = localSong("/m/Blue/x.mp3", "Blue")
        val amberFirst = localSong("/m/Amber/b.mp3", "Amber")
        val blueSecond = localSong("/m/Blue/y.mp3", "Blue")
        val noAlbum = localSong("/m/z.mp3", "")
        val blueFirst = localSong("/m/Blue/z.mp3", "Blue")
        val amberLast = localSong("/m/Amber/a.mp3", "Amber")
        val songs = listOf(blueDisc2, amberFirst, blueSecond, noAlbum, blueFirst, amberLast)
        val tags = mapOf(
            blueDisc2 to LocalTrackTags(trackNumber = 1, discNumber = 2),
            blueSecond to LocalTrackTags(trackNumber = 2),
            blueFirst to LocalTrackTags(trackNumber = 1)
        )

        // 没有曲目号的保持歌单原顺序，没有专辑的始终在最后
        assertEquals(listOf(amberFirst, amberLast, blueFirst, blueSecond, blueDisc2, noAlbum), sortByTrack(songs, tags))
        assertEquals(
            listOf(blueDisc2, blueSecond, blueFirst, amberFirst, amberLast, noAlbum),
            sortByTrack(songs, tags, descending = true)
        )
    }

    @Test
    fun `track number sort keeps albums sharing a title apart`() {
        val a1 = localSong("/m/A/01.mp3", "Greatest Hits", "A")
        val a2 = localSong("/m/A/02.mp3", "Greatest Hits", "A")
        val b1 = localSong("/m/B/01.mp3", "Greatest Hits", "B")
        val b2 = localSong("/m/B/02.mp3", "Greatest Hits", "B")
        val tagged = listOf(a1, a2).associateWith { LocalTrackTags(albumArtist = "A") } +
            listOf(b1, b2).associateWith { LocalTrackTags(albumArtist = "B") }

        listOf(emptyMap(), tagged).forEach { tags ->
            assertEquals(listOf(a1, a2, b1, b2), sortByTrack(listOf(b2, a2, b1, a1), tags))
            // 把倒序结果存成自定义顺序后再排一次，两张专辑的先后不能变
            val descending = sortByTrack(listOf(b2, a2, b1, a1), tags, descending = true)
            assertEquals(listOf(b2, b1, a2, a1), descending)
            assertEquals(descending, sortByTrack(descending, tags, descending = true))
        }
    }

    @Test
    fun `track number sort still orders songs without an album`() {
        val second = localSong("/m/A/02.flac", "")
        val first = localSong("/m/A/01.flac", "")
        val other = localSong("/m/B/01.flac", "")
        val tagged = localSong("/m/B/x.flac", "")
        val album = localSong("/m/C/01.flac", "Blue")
        val songs = listOf(tagged, second, other, first, album)
        val tags = mapOf(tagged to LocalTrackTags(trackNumber = 2))

        assertEquals(listOf(album, first, second, other, tagged), sortByTrack(songs, tags))
        assertEquals(listOf(album, tagged, other, second, first), sortByTrack(songs, tags, descending = true))
    }

    @Test
    fun `track number sort agrees with the album page on double digit file names`() {
        val songs = listOf("11 k.mp3", "02 b.mp3", "10 j.mp3", "01 a.mp3").map { localSong("/m/Live/$it", "Live") }

        assertEquals(listOf("01 a.mp3", "02 b.mp3", "10 j.mp3", "11 k.mp3"), sortByTrack(songs).map { it.localFileName })
    }

    @Test
    fun `positions looked up on the platform count when the file has none`() {
        val order = LocalPlaylistSortOrder(LocalPlaylistSortField.TRACK_NUMBER, descending = false)
        val songs = listOf(localSong("/m/a.mp3", "Thief"), localSong("/m/b.mp3", "Thief"))
        val records = songs.mapIndexed { index, song ->
            localTrackTagKey(song)!! to LocalTrackTagRecord(LocalTrackTags(), placement = NeteaseAlbumPlacement("Thief", null, 2 - index, 1))
        }.toMap()

        assertEquals(songs.reversed(), sortSongs(songs, order, null, { it.album }, records))
    }

    @Test
    fun `saved order follows the tags behind the displayed list`() {
        val order = LocalPlaylistSortOrder(LocalPlaylistSortField.TRACK_NUMBER, descending = false)
        val songs = listOf(localSong("/m/Thief/a.mp3", "Thief"), localSong("/m/Thief/b.mp3", "Thief"))
        val arrivedLater = songs.mapIndexed { index, song ->
            localTrackTagKey(song)!! to LocalTrackTagRecord(LocalTrackTags(trackNumber = 2 - index))
        }.toMap()
        fun displayed(tags: Map<String, LocalTrackTagRecord>): DisplayedLocalPlaylistSongs {
            val sort = { unsorted: List<SongItem> -> sortSongs(unsorted, order, null, { it.album }, tags) }
            return DisplayedLocalPlaylistSongs(sort(songs), songs, order, sort)
        }
        val onScreen = displayed(emptyMap())

        assertEquals(songs.reversed(), displayed(arrivedLater).songs)
        assertEquals(onScreen.songs, onScreen.orderFor(songs, visible = songs))
        assertTrue(onScreen.canSaveAs(order, songs))
        // 后台还没按这个排序排完时，屏幕上是别的顺序，不能保存
        assertFalse(onScreen.canSaveAs(order.copy(descending = true), songs))
    }

    @Test
    fun `saving is refused when the playlist changed after the preview`() {
        val order = LocalPlaylistSortOrder(LocalPlaylistSortField.TRACK_NUMBER, descending = false)
        val previewed = listOf("02 b.mp3", "01 a.mp3").map { localSong("/m/Thief/$it", "Thief") }
        val hidden = localSong("/m/Thief/03 c.mp3", "Thief")
        val added = localSong("/m/Thief/04 d.mp3", "Thief")
        val sort = { songs: List<SongItem> -> sortSongs(songs, order, null, { it.album }, emptyMap()) }
        val onScreen = DisplayedLocalPlaylistSongs(sort(previewed), previewed, order, sort)

        assertFalse(onScreen.canSaveAs(order, previewed + added))
        assertNull(onScreen.orderFor(previewed + added, visible = previewed + added))
        assertNull(onScreen.orderFor(previewed.take(1), visible = previewed.take(1)))
        // 被内容设置藏起来的歌不影响预览，保存时跟着一起排，不会丢
        assertEquals(previewed.reversed() + hidden, onScreen.orderFor(listOf(hidden) + previewed, visible = previewed))
    }

    @Test
    fun `track number order survives saving the reversed order`() {
        fun best(file: String, artist: String) = localSong("/m/Download/$file", "Best", artist)
        val songs = listOf(best("01 b.mp3", "B"), best("02 a.mp3", "A"), best("01 c.mp3", "C"))
        val tags = mapOf(songs[1] to LocalTrackTags(albumArtist = "A"))
        val ascending = sortByTrack(songs, tags)
        val savedDescending = sortByTrack(songs, tags, descending = true)

        assertEquals(ascending.reversed(), savedDescending)
        assertEquals(ascending, sortByTrack(savedDescending, tags))
    }

    @Test
    fun `album and track sorts keep imported tracks next to manually saved tracks`() {
        val manual = song(1, album = "Amber").copy(channelId = "netease")
        val other = song(2, album = "Blue")
        val imported = song(3, album = "NeteaseAmber").copy(channelId = "netease")
        val songs = listOf(imported, other, manual)

        for (field in listOf(LocalPlaylistSortField.ALBUM, LocalPlaylistSortField.TRACK_NUMBER)) {
            assertEquals(listOf(3L, 1L, 2L), sort(songs, field, descending = false))
            assertEquals(listOf(2L, 3L, 1L), sort(songs, field, descending = true))
        }
        assertEquals("NeteaseAmber", imported.album)
    }

    @Test
    fun `missing album and unknown duration stay at the end in both directions`() {
        val songs = listOf(
            song(1, album = "", durationMs = 0L),
            song(2, album = "Blue", durationMs = 200_000L),
            song(3, album = "Amber", durationMs = 100_000L)
        )
        assertEquals(listOf(3L, 2L, 1L), sort(songs, LocalPlaylistSortField.ALBUM, descending = false))
        assertEquals(listOf(2L, 3L, 1L), sort(songs, LocalPlaylistSortField.ALBUM, descending = true))
        assertEquals(listOf(3L, 2L, 1L), sort(songs, LocalPlaylistSortField.DURATION, descending = false))
        assertEquals(listOf(2L, 3L, 1L), sort(songs, LocalPlaylistSortField.DURATION, descending = true))
    }

    @Test
    fun `least played first puts never played songs at the top`() {
        val songs = listOf(song(1), song(2), song(3), song(4))
        val stats = mapOf(
            1L to LocalPlaylistSongPlayStats(playCount = 5, totalListenMs = 900_000L, lastPlayedAt = 3_000L),
            2L to LocalPlaylistSongPlayStats(playCount = 1, totalListenMs = 1_200_000L, lastPlayedAt = 9_000L),
            4L to LocalPlaylistSongPlayStats(playCount = 12, totalListenMs = 300_000L, lastPlayedAt = 1_000L)
        )
        assertEquals(listOf(3L, 2L, 1L, 4L), sort(songs, LocalPlaylistSortField.PLAY_COUNT, descending = false, stats))
        assertEquals(listOf(4L, 1L, 2L, 3L), sort(songs, LocalPlaylistSortField.PLAY_COUNT, descending = true, stats))
        assertEquals(listOf(2L, 1L, 4L, 3L), sort(songs, LocalPlaylistSortField.LISTEN_TIME, descending = true, stats))
        assertEquals(listOf(3L, 4L, 1L, 2L), sort(songs, LocalPlaylistSortField.LAST_PLAYED, descending = false, stats))
        assertEquals(listOf(2L, 1L, 4L, 3L), sort(songs, LocalPlaylistSortField.LAST_PLAYED, descending = true, stats))
    }

    @Test
    fun `date added prefers playlist membership time over the display stamp`() {
        val songs = listOf(
            song(1, addedAt = 900L, membershipAddedAtMs = 100L),
            song(2, addedAt = 800L),
            song(3, addedAt = 700L, membershipAddedAtMs = 300L)
        )
        assertEquals(listOf(1L, 3L, 2L), sort(songs, LocalPlaylistSortField.DATE_ADDED, descending = false))
        assertEquals(listOf(2L, 3L, 1L), sort(songs, LocalPlaylistSortField.DATE_ADDED, descending = true))
    }

    @Test
    fun `downloaded songs without playlist timestamps sort by download time`() {
        val songs = listOf(
            song(1).copy(logicalCreatedAtMs = 300L),
            song(2).copy(logicalCreatedAtMs = 100L),
            song(3).copy(logicalCreatedAtMs = 200L)
        )
        assertEquals(listOf(2L, 3L, 1L), sort(songs, LocalPlaylistSortField.DATE_ADDED, descending = false))
        assertEquals(listOf(1L, 3L, 2L), sort(songs, LocalPlaylistSortField.DATE_ADDED, descending = true))
    }

    @Test
    fun `large playlists sort without dropping or duplicating songs`() {
        val songs = (1L..5_000L).map { song(it, name = "Track ${(it * 7919) % 5_000}") }
        val sorted = sortLocalPlaylistSongs(
            songs, LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, false), { null }, collator = collator
        )
        assertEquals(songs.toSet(), sorted.toSet())
        assertEquals(sorted.map { it.name }.sortedWith(collator), sorted.map { it.name })
    }

    @Test
    fun `tapping the selected field flips direction and a new field uses its natural default`() {
        val byCount = LocalPlaylistSortOrder.defaultFor(LocalPlaylistSortField.PLAY_COUNT)
        assertEquals(true, byCount.descending)
        assertEquals(byCount.copy(descending = false), nextLocalPlaylistSortOrder(byCount, LocalPlaylistSortField.PLAY_COUNT))
        assertEquals(
            LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, descending = false),
            nextLocalPlaylistSortOrder(byCount, LocalPlaylistSortField.TITLE)
        )
    }

    @Test
    fun `stats sorts are not ready until their stats arrive`() {
        val byPlays = LocalPlaylistSortOrder(LocalPlaylistSortField.PLAY_COUNT, descending = false)
        assertTrue(byPlays.waitingForStats(null))
        assertFalse(byPlays.waitingForStats(emptyMap()))
        assertFalse(LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, descending = false).waitingForStats(null))
    }

    @Test
    fun `a stats snapshot only counts for the songs and field it was read for`() {
        val songs = listOf(song(1), song(2))
        val query = LocalPlaylistSortStatsQuery(LocalPlaylistSortField.PLAY_COUNT, songs, emptyMap())
        assertTrue(query.matches(LocalPlaylistSortField.PLAY_COUNT, songs.toList()))
        assertFalse(query.matches(LocalPlaylistSortField.PLAY_COUNT, songs + song(3)))
        assertFalse(query.matches(LocalPlaylistSortField.LISTEN_TIME, songs))
    }
}
