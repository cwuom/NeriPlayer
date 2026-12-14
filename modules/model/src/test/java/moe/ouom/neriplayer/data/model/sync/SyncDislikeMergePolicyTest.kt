package moe.ouom.neriplayer.data.model.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncDislikeMergePolicyTest {

    @Test
    fun `entry only on one side is kept`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "netease:1", updatedAt = 100L)),
            remote = listOf(entry(key = "netease:2", updatedAt = 200L)),
            deletions = emptyList(),
        )

        assertEquals(setOf("netease:1", "netease:2"), merged.map { it.key }.toSet())
    }

    @Test
    fun `newer update wins for same key`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "netease:1", suppressCount = 3, updatedAt = 100L)),
            remote = listOf(entry(key = "netease:1", suppressCount = 7, updatedAt = 200L)),
            deletions = emptyList(),
        )

        assertEquals(7, merged.single().suppressCount)
    }

    @Test
    fun `older update loses even when it carries more policies`() {
        val merged = mergeDislikeEntries(
            local = listOf(
                entry(key = "netease:1", suppressCount = 3, blockUntilMs = 9_000L, updatedAt = 400L)
            ),
            remote = listOf(entry(key = "netease:1", permanent = true, updatedAt = 100L)),
            deletions = emptyList(),
        )

        assertEquals(3, merged.single().suppressCount)
        assertFalse(merged.single().permanent)
    }

    @Test
    fun `deletion newer than update removes the entry`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "netease:1", updatedAt = 100L)),
            remote = emptyList(),
            deletions = listOf(SyncDislikeDeletion(key = "netease:1", deletedAt = 300L)),
        )

        assertTrue(merged.isEmpty())
    }

    @Test
    fun `update newer than deletion revives the entry`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "netease:1", updatedAt = 500L)),
            remote = emptyList(),
            deletions = listOf(SyncDislikeDeletion(key = "netease:1", deletedAt = 300L)),
        )

        assertEquals("netease:1", merged.single().key)
    }

    @Test
    fun `deletion with later timestamp survives and prunes matching entries`() {
        val kept = mergeBothWays(
            localEntries = listOf(entry(key = "netease:1", updatedAt = 200L)),
            remoteEntries = emptyList(),
            localDeletions = listOf(deletion("netease:1", 100L)),
            remoteDeletions = listOf(deletion("netease:1", 300L)),
        )

        assertEquals(300L, kept.deletions.single().deletedAt)
        assertTrue(kept.entries.isEmpty())
    }

    @Test
    fun `deletion pruned when matching entry is newer without losing other tombstones`() {
        val pruned = pruneDislikeDeletions(
            deletions = listOf(
                SyncDislikeDeletion(key = "netease:1", deletedAt = 100L),
                SyncDislikeDeletion(key = "netease:2", deletedAt = 400L),
            ),
            entries = listOf(
                entry(key = "netease:1", updatedAt = 500L),
                entry(key = "netease:1", updatedAt = 50L),
            ),
        )

        assertEquals(listOf("netease:2"), pruned.map { it.key })
    }

    @Test
    fun `artist and song with same text key do not collide`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "逃跑计划", kind = DISLIKE_KIND_SONG, updatedAt = 100L)),
            remote = listOf(entry(key = "逃跑计划", kind = DISLIKE_KIND_ARTIST, updatedAt = 100L)),
            deletions = emptyList(),
        )

        assertEquals(2, merged.size)
        assertEquals(
            setOf(DISLIKE_KIND_SONG, DISLIKE_KIND_ARTIST),
            merged.map { it.kind }.toSet()
        )
    }

    @Test
    fun `suppress used takes the larger value within the same revision`() {
        val merged = mergeDislikeEntries(
            local = listOf(entry(key = "netease:1", suppressCount = 5, suppressUsed = 4, updatedAt = 100L)),
            remote = listOf(entry(key = "netease:1", suppressCount = 5, suppressUsed = 1, updatedAt = 100L)),
            deletions = emptyList(),
        )

        assertEquals(4, merged.single().suppressUsed)
    }

    @Test
    fun `conflicting policies at the same time do not share skip counts`() {
        val exhausted = entry("netease:1", suppressCount = 1, suppressUsed = 2, updatedAt = 100L)
        val reset = exhausted.copy(suppressCount = 5, suppressUsed = 0)

        assertEquals(reset, mergeBothWays(listOf(exhausted), listOf(reset)).entries.single())
    }

    @Test
    fun `display merge is associative and commutative for every permutation`() {
        val permanent = entry("netease:1", permanent = true, updatedAt = 100L)
        val count = permanent.copy(permanent = false, suppressCount = 5, title = "Z", subtitle = "A")
        val named = permanent.copy(title = "Y", subtitle = "B")
        val copies = listOf(permanent, count, named)
        val expected = permanent.copy(title = "Z", subtitle = "B")
        assertEquals(expected, mergeBothWays(copies, emptyList()).entries.single())

        for (first in copies) {
            for (second in copies - first) {
                val third = (copies - first - second).single()
                val left = mergeBothWays(listOf(first), listOf(second)).entries.single()
                val right = mergeBothWays(listOf(second), listOf(third)).entries.single()
                assertEquals(expected, mergeBothWays(listOf(left), listOf(third)).entries.single())
                assertEquals(expected, mergeBothWays(listOf(first), listOf(right)).entries.single())
            }
        }
    }

    @Test
    fun `new policy revision does not inherit old usage or display`() {
        val old = entry("netease:1", suppressCount = 5, suppressUsed = 6, updatedAt = 100L)
            .copy(title = "old song", subtitle = "old artist")
        val revised = old.copy(suppressCount = 7, suppressUsed = 0, updatedAtMs = 200L, title = null, subtitle = null)

        val merged = mergeBothWays(listOf(old), listOf(revised))

        assertEquals(revised, merged.entries.single())
    }

    @Test
    fun `same millisecond policy conflicts follow the complete revision order`() {
        val base = entry("netease:1", updatedAt = 100L).copy(createdAtMs = 10L)
        val competitors = listOf(
            base,
            base.copy(createdAtMs = 20L),
            base.copy(createdAtMs = 20L, permanent = true),
            base.copy(createdAtMs = 20L, permanent = true, blockUntilMs = 250L),
            base.copy(createdAtMs = 20L, permanent = true, blockUntilMs = 250L, suppressCount = 2),
            base.copy(createdAtMs = 20L, permanent = true, blockUntilMs = 250L, suppressCount = 2, title = "a"),
            base.copy(createdAtMs = 20L, permanent = true, blockUntilMs = 250L, suppressCount = 2, title = "b"),
            base.copy(createdAtMs = 20L, permanent = true, blockUntilMs = 250L, suppressCount = 2, title = "b", subtitle = "a"),
        )

        for ((lower, higher) in competitors.zipWithNext()) {
            assertEquals(higher, mergeBothWays(listOf(lower), listOf(higher)).entries.single())
        }
    }

    @Test
    fun `nullable fields have deterministic ties and fill metadata from the winning revision`() {
        val absent = entry("netease:1", permanent = true, updatedAt = 100L)
        val explicit = absent.copy(blockUntilMs = -1L, suppressCount = -1, title = "", subtitle = "")
        val withDisplay = absent.copy(permanent = false, title = "song", subtitle = "artist", suppressUsed = 3)

        assertEquals(explicit, mergeBothWays(listOf(absent), listOf(explicit)).entries.single())
        assertEquals(
            absent.copy(title = "song", subtitle = "artist"),
            mergeBothWays(listOf(absent), listOf(withDisplay)).entries.single(),
        )
    }

    @Test
    fun `blank key entries are dropped instead of polluting the list`() {
        val valid = entry(key = "netease:1", updatedAt = 100L)
        val merged = mergeBothWays(
            localEntries = listOf(entry(key = "", updatedAt = 100L), valid.copy(kind = "OTHER")),
            remoteEntries = listOf(valid),
            localDeletions = listOf(deletion("netease:1", 200L, "OTHER")),
            remoteDeletions = listOf(deletion(" ", 200L)),
        )

        assertEquals(listOf(valid), merged.entries)
        assertTrue(merged.deletions.isEmpty())
    }

    @Test
    fun `stale high suppress used behind a tombstone does not leak into the revived entry`() {
        val old = entry(key = "netease:1", suppressCount = 5, suppressUsed = 2, updatedAt = 100L)
        val revived = entry(key = "netease:1", suppressCount = 5, suppressUsed = 0, updatedAt = 310L)
        val merged = mergeBothWays(
            localEntries = listOf(old),
            remoteEntries = listOf(revived),
            localDeletions = listOf(deletion("netease:1", 200L)),
        )

        assertEquals(listOf(revived), merged.entries)
        assertTrue(merged.deletions.isEmpty())
    }

    @Test
    fun `deletion matching the revision timestamp keeps both records`() {
        val item = entry("netease:1", updatedAt = 100L)
        val deleted = deletion("netease:1", 100L)

        assertEquals(
            SyncDislikeSections(listOf(item), listOf(deleted)),
            mergeBothWays(listOf(item), emptyList(), remoteDeletions = listOf(deleted)),
        )
    }

    @Test
    fun `capacity eviction keeps newest per kind and creates ordered tombstones`() {
        val songs = (0..1_000).map { entry("s" + it.toString().padStart(4, '0'), updatedAt = 100L) }
        val artists = (0..200).map { entry("a" + it.toString().padStart(3, '0'), DISLIKE_KIND_ARTIST, updatedAt = 200L) }
        val oldestSong = entry("z", updatedAt = 500L).copy(createdAtMs = 1L)
        val merged = mergeBothWays(songs.reversed(), artists.reversed() + oldestSong)

        assertEquals(artists.drop(1) + songs.drop(1), merged.entries)
        assertEquals(
            listOf(deletion("a000", 201L, DISLIKE_KIND_ARTIST), deletion("s0000", 101L), deletion("z", 501L)),
            merged.deletions,
        )
    }

    @Test
    fun `two full lists can delete each other before either side applies the result`() {
        fun fullList(prefix: String) =
            (1..DISLIKE_MAX_SONG_ENTRIES).map { entry("$prefix:$it", updatedAt = 100L) } +
                (1..DISLIKE_MAX_ARTIST_ENTRIES).map { entry("$prefix:$it", DISLIKE_KIND_ARTIST, updatedAt = 100L) }

        val left = fullList("left")
        val right = fullList("right")
        val merged = mergeBothWays(
            left, right,
            right.map { deletion(it.key, 200L, it.kind) },
            left.map { deletion(it.key, 200L, it.kind) },
        )

        assertTrue(merged.entries.isEmpty())
        assertEquals(left.size + right.size, merged.deletions.size)
        for (local in listOf(left, right)) {
            val applied = mergeBothWays(local, merged.entries, remoteDeletions = merged.deletions)
            assertTrue(applied.entries.isEmpty())
            assertEquals(DISLIKE_MAX_DELETIONS, applied.deletions.size)
        }
    }

    @Test
    fun `tombstones retain the latest two thousand with deterministic ties and encoding order`() {
        val songs = (0..1_999).map { deletion(it.toString().padStart(4, '0'), 200L) }
        val artist = deletion("1999", 200L, DISLIKE_KIND_ARTIST)
        val older = deletion("0000-older", 100L)
        val merged = mergeBothWays(emptyList(), emptyList(), songs.reversed(), listOf(artist, older))

        assertEquals(listOf(artist) + songs.dropLast(1), merged.deletions)
    }

    @Test
    fun `display fallback for a missing field is independent of candidate order`() {
        val winner = entry("netease:1", updatedAt = 300L).copy(permanent = true, title = "track")
        val nearA = winner.copy(permanent = false, subtitle = "artist A")
        val nearB = nearA.copy(subtitle = "artist B")
        val old = nearA.copy(title = "old title", subtitle = "zz older artist", updatedAtMs = 100L)

        val merged = mergeBothWays(listOf(nearA, winner), listOf(nearB, old))

        assertEquals("track", merged.entries.single().title)
        assertEquals("artist B", merged.entries.single().subtitle)
        assertNull(mergeBothWays(listOf(winner), listOf(old)).entries.single().subtitle)
    }

    private fun mergeBothWays(
        localEntries: List<SyncDislikeEntry>,
        remoteEntries: List<SyncDislikeEntry>,
        localDeletions: List<SyncDislikeDeletion> = emptyList(),
        remoteDeletions: List<SyncDislikeDeletion> = emptyList(),
    ): SyncDislikeSections {
        val sections = SyncDislikeMergePolicy.mergeSections(localEntries, remoteEntries, localDeletions, remoteDeletions)
        assertEquals(
            sections,
            SyncDislikeMergePolicy.mergeSections(
                remoteEntries.reversed(), localEntries.reversed(), remoteDeletions.reversed(), localDeletions.reversed(),
            ),
        )
        return sections
    }

    private fun mergeDislikeEntries(
        local: List<SyncDislikeEntry>,
        remote: List<SyncDislikeEntry>,
        deletions: List<SyncDislikeDeletion>,
    ): List<SyncDislikeEntry> = mergeBothWays(local, remote, localDeletions = deletions).entries

    private fun deletion(key: String, deletedAt: Long, kind: String = DISLIKE_KIND_SONG): SyncDislikeDeletion =
        SyncDislikeDeletion(key, kind, deletedAt)

    private fun entry(
        key: String,
        kind: String = DISLIKE_KIND_SONG,
        suppressCount: Int? = null,
        suppressUsed: Int = 0,
        blockUntilMs: Long? = null,
        permanent: Boolean = false,
        updatedAt: Long,
    ) = SyncDislikeEntry(
        key = key,
        kind = kind,
        suppressCount = suppressCount,
        suppressUsed = suppressUsed,
        blockUntilMs = blockUntilMs,
        permanent = permanent,
        createdAtMs = updatedAt,
        updatedAtMs = updatedAt,
    )
}
