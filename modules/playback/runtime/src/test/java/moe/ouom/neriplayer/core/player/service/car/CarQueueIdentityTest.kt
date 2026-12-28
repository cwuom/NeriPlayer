package moe.ouom.neriplayer.core.player.service.car

import java.nio.ByteBuffer
import java.security.MessageDigest
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CarQueueIdentityTest {
    @Test
    fun `selecting in the last published window initializes no other ids`() {
        val songs = List(10_000) { song(it.toLong()) }
        val entries = carQueueEntries(songs)
        val window = carQueueWindow(entries, songs.lastIndex)
        val ids = window.map { it.id }

        assertEquals(9_950, carQueueIndex(songs, ids[50], songs.lastIndex))
        assertEquals(100, entries.count { it.idInitialized })
        assertEquals(9_950, carQueueIndex(songs, ids[50], 0))
        assertNull(carQueueIndex(songs.dropLast(100), ids[50], 0))
    }

    @Test
    fun `ids follow songs after reorder and reject a removed song`() {
        val songs = listOf(song(1), song(2), song(3))
        val ids = carQueueEntries(songs).associate { it.song.id to it.id }
        val reordered = listOf(songs[2], songs[0])
        assertEquals(ids[3], carQueueItemId(reordered, 0))
        assertEquals(ids[1], carQueueItemId(reordered, 1))
        assertNull(carQueueIndex(reordered, checkNotNull(ids[2])))
        assertEquals(0, carQueueIndex(reordered, checkNotNull(ids[3])))
    }

    @Test
    fun `duplicate songs have distinct queue ids`() {
        val songs = List(3) { song(1) }
        val entries = carQueueEntries(songs)
        assertEquals(3, entries.map { it.id }.toSet().size)
        assertEquals(listOf(0, 1, 2), entries.map { carQueueIndex(songs, it.id) })
    }

    @Test
    fun `immutable queue reference reuses computed identities`() {
        val cache = CarQueueIdentityCache()
        val songs = List(1_000) { song(it.toLong()) }
        val first = cache.entries(songs)
        assertSame(first, cache.entries(songs))
        assertNotSame(first, cache.entries(songs.reversed()))
        val beforeClear = cache.entries(songs)
        cache.clear()
        assertNotSame(beforeClear, cache.entries(songs))
    }

    @Test
    fun `a copied queue holding the same songs reuses the computed identities`() {
        val cache = CarQueueIdentityCache()
        val songs = List(2_000) { song(it % 700L) }
        val first = cache.entries(songs)

        assertSame(first, cache.entries(songs.toList()))
        assertSame(first, cache.entries(ArrayList(songs)))

        val equalCopies = songs.map { it.copy() }
        val recomputed = cache.entries(equalCopies)
        assertNotSame(first, recomputed)
        assertEquals(first.map { it.id }, recomputed.map { it.id })

        val replacedLast = equalCopies.toMutableList().apply { this[lastIndex] = song(5_000) }
        val rebuilt = cache.entries(replacedLast)
        assertNotSame(recomputed, rebuilt)
        assertEquals(first.dropLast(1).map { it.id }, rebuilt.dropLast(1).map { it.id })
        assertNotSame(rebuilt, cache.entries(replacedLast.dropLast(1)))
    }

    @Test
    fun `replacing one song keeps every other computed entry`() {
        val cache = CarQueueIdentityCache()
        val songs = listOf(song(1), song(2), song(1), song(3))
        val first = cache.entries(songs)
        val updated = songs.toMutableList().apply { this[1] = songs[1].copy(durationMs = 9_000L) }

        val second = cache.entries(updated)

        assertEquals(first.map { it.id }, second.map { it.id })
        for (index in listOf(0, 2, 3)) assertSame(first[index], second[index])
        assertEquals(9_000L, second[1].song.durationMs)

        // 前面的同一首歌被移走后，后面那首的编号要跟着变成第一次出现
        val removed = cache.entries(listOf(song(4)) + songs.drop(1))
        assertEquals(first[0].id, removed[2].id)
    }

    @Test
    fun `queue ids stay the sha-256 of each stable key and its occurrence`() {
        val songs = List(2_000) { song(it % 700L) }
        val digest = MessageDigest.getInstance("SHA-256")
        val occurrences = mutableMapOf<String, Int>()
        val expected = songs.map { song ->
            val key = song.stableKey()
            val occurrence = occurrences.getOrDefault(key, 0).also { occurrences[key] = it + 1 }
            ByteBuffer.wrap(digest.digest("$key\u0000$occurrence".toByteArray(Charsets.UTF_8))).long and Long.MAX_VALUE
        }

        val entries = CarQueueIdentityCache().entries(songs)

        assertEquals(expected, entries.map { it.id })
        assertEquals(songs.indices.toList(), entries.map { it.index })
        assertEquals(songs.size, entries.map { it.id }.toSet().size)
    }

    @Test
    fun `a large queue publishes a bounded window containing the selected song`() {
        val entries = carQueueEntries(List(1_000) { song(it.toLong()) })
        for (selected in listOf(0, 250, 999)) {
            val window = carQueueWindow(entries, selected)
            assertEquals(100, window.size)
            assertTrue(window.any { it.index == selected })
        }
        assertEquals(-1L, carQueueItemId(emptyList(), 0))
        assertNull(carQueueIndex(emptyList(), 0L))
    }

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "netease", 0, 1_000L, null)
}
