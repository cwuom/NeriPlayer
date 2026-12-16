package moe.ouom.neriplayer.ui.screen.playlist.sort

import java.util.Locale
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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

    @Test
    fun `track number sort groups by album then follows disc and track`() {
        val songs = listOf(
            song(1, album = "Blue"),
            song(2, album = "Amber"),
            song(3, album = "Blue"),
            song(4, album = ""),
            song(5, album = "Blue"),
            song(6, album = "Amber")
        )
        // 碟号在高位、曲目号在低位
        val positions = mapOf(1L to (2L shl 32 or 1L), 3L to (1L shl 32 or 2L), 5L to (1L shl 32 or 1L), 2L to 7L, 6L to 7L)
        fun sorted(descending: Boolean) = sortLocalPlaylistSongs(
            songs = songs,
            order = LocalPlaylistSortOrder(LocalPlaylistSortField.TRACK_NUMBER, descending),
            statsFor = { null },
            collator = collator,
            trackPositionOf = { positions[it.id] ?: Long.MAX_VALUE }
        ).map { it.id }

        // 曲目号相同的保持歌单原顺序，没有专辑的始终在最后
        assertEquals(listOf(2L, 6L, 5L, 3L, 1L, 4L), sorted(descending = false))
        assertEquals(listOf(1L, 3L, 5L, 2L, 6L, 4L), sorted(descending = true))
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
