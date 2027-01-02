package moe.ouom.neriplayer.data.heartbeat

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.heartbeat.DISLIKE_PURGE_GRACE_MS
import moe.ouom.neriplayer.data.model.heartbeat.DislikeDisplay
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.DislikePolicyTemplate
import moe.ouom.neriplayer.data.model.sync.DISLIKE_MAX_DELETIONS
import moe.ouom.neriplayer.data.model.sync.DISLIKE_MAX_SONG_ENTRIES
import moe.ouom.neriplayer.data.model.sync.SyncDislikeDeletion
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry
import moe.ouom.neriplayer.data.model.sync.SyncDislikeMergePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DislikedSongRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    private val mirrorKey = stringPreferencesKey("disliked_v1")
    private val entriesKey = stringPreferencesKey("disliked_v2")
    private val deletionsKey = stringPreferencesKey("disliked_deletions_v1")
    private val templateKey = stringPreferencesKey("disliked_default_policy_v1")

    @Test
    fun `applying capped cloud deletions does not resurrect the oldest deleted song`() = runTest {
        withRepository { repository, store ->
            repository.upsert(song("old:1"))
            store.edit { it[deletionsKey] = encodeDislikeDeletions(
                listOf(SyncDislikeDeletion("new", deletedAt = DISLIKE_MAX_DELETIONS + 1L)),
            ) }
            val local = repository.syncSnapshot()
            val remote = (1..DISLIKE_MAX_DELETIONS).map {
                SyncDislikeDeletion("old:$it", deletedAt = it.toLong())
            }
            val cloud = SyncDislikeMergePolicy.mergeSections(local.entries, emptyList(), local.deletions, remote)
            assertTrue(cloud.entries.isEmpty())
            assertEquals(DISLIKE_MAX_DELETIONS, cloud.deletions.size)

            repository.applySyncedEntries(cloud.entries, cloud.deletions)

            val applied = repository.syncSnapshot()
            assertTrue(applied.entries.isEmpty())
            assertEquals(DISLIKE_MAX_DELETIONS, applied.deletions.size)
        }
    }

    @Test
    fun `only committed local list changes and restores request automatic sync`() = runTest {
        withRepository { _, store ->
            val notifications = mutableListOf<String?>()
            val repository = DislikedSongRepository(store) {
                notifications += store.data.first()[entriesKey]
            }
            repository.setDefaultTemplate(DislikePolicyTemplate(false, 3))
            repository.removeRefs(listOf("missing" to DislikeKind.SONG))
            repository.applySyncedEntries(listOf(SyncDislikeEntry("remote")), emptyList())
            assertTrue(notifications.isEmpty())

            repository.toggle("song")
            assertEquals(store.data.first()[entriesKey], notifications.single())
            val revision = repository.snapshotEntries().single { it.key == "song" }.revision
            repository.recordBatchOutcome(setOf(revision), emptySet())
            repository.applyPolicy(listOf("song" to DislikeKind.SONG), DislikePolicyTemplate.DEFAULT)
            repository.removeRefs(listOf("song" to DislikeKind.SONG))
            assertEquals(4, notifications.size)
            repository.applySyncedEntries(listOf(SyncDislikeEntry("restored")), emptyList(), fromBackup = true)
            assertEquals(5, notifications.size)
        }
    }

    @Test
    fun `stale refill cannot spend the skip of a newly saved policy`() = runTest {
        withRepository { repository, _ ->
            val original = song("song").copy(suppressCount = 5, updatedAtMs = 100)
            repository.upsert(original)
            val ref = original.key to original.kind
            repository.applyPolicy(listOf(ref), DislikePolicyTemplate(false, 1))
            val saved = repository.snapshotEntries().single()

            repository.recordBatchOutcome(setOf(original.revision), emptySet())

            assertEquals(saved, repository.snapshotEntries().single())
            assertEquals(0, saved.suppressUsed)

            repository.recordBatchOutcome(setOf(saved.revision), emptySet())
            assertTrue(repository.recordBatchOutcome(emptySet(), setOf(original.revision)).isEmpty())
            assertEquals(1, repository.snapshotEntries().single().suppressUsed)
        }
    }

    @Test
    fun `first edit reconciles downgrade additions and removals and keeps expired songs`() = runTest {
        withRepository { repository, store ->
            val removed = song("removed").copy(permanent = true, updatedAtMs = 100)
            val expired = song("expired").copy(blockUntilMs = 1)
            val artist = song("added").copy(kind = DislikeKind.ARTIST, permanent = true)
            repository.upsert(removed)
            repository.upsert(expired)
            repository.upsert(artist)
            store.edit { it[mirrorKey] = encodeDislikedKeys(listOf("added")) }
            val downgraded = store.data.first()
            assertEquals(setOf("added", "expired"), repository.snapshot())
            assertEquals("removed", repository.syncSnapshot().deletions.single().key)
            assertEquals(downgraded, store.data.first())

            repository.applyPolicy(listOf("missing" to DislikeKind.SONG), DislikePolicyTemplate.DEFAULT)

            val persisted = store.data.first()
            val added = decodeDislikeEntries(persisted[entriesKey], null).single {
                it.key == "added" && it.kind == DislikeKind.SONG
            }
            assertTrue(added.permanent)
            assertTrue(added.createdAtMs > 100)
            assertEquals(added.createdAtMs, added.updatedAtMs)
            assertEquals(setOf(added, artist, expired), repository.snapshotEntries().toSet())
            val deleted = repository.syncSnapshot().deletions.single()
            assertEquals("removed", deleted.key)
            assertTrue(deleted.deletedAt > removed.effectiveUpdatedAtMs())

            repository.applyPolicy(listOf("missing" to DislikeKind.SONG), DislikePolicyTemplate.DEFAULT)
            assertEquals(persisted, store.data.first())
        }
    }

    @Test
    fun `legacy edits cannot delete songs beyond the old readers capacity`() = runTest {
        withRepository { repository, store ->
            val songs = (1..501).map { song("netease:$it").copy(createdAtMs = it.toLong()) }
            store.edit { it[entriesKey] = encodeDislikeEntries(songs) }
            repository.upsert(songs.first())
            store.edit { it[mirrorKey] = encodeDislikedKeys(songs.take(500).drop(1).map { song -> song.key }) }

            assertEquals(songs.drop(1), repository.snapshotEntries())
            assertEquals("netease:1", repository.syncSnapshot().deletions.single().key)
            repository.setDefaultTemplate(DislikePolicyTemplate.DEFAULT)
            assertEquals(songs.drop(1), repository.snapshotEntries())
            assertEquals("netease:1", repository.syncSnapshot().deletions.single().key)
        }
    }

    @Test
    fun `expiry during downgrade does not shift the legacy visibility boundary`() {
        val songs = (1..501).map { song("netease:$it") }.toMutableList()
        songs[0] = songs[0].copy(blockUntilMs = 150)
        val legacy = encodeDislikedKeys(songs.take(500).drop(2).map { it.key })

        val changes = checkNotNull(reconcileLegacyDislikes(songs, legacy, nowMs = 200, mirroredAtMs = 100))

        assertEquals(listOf(songs[1]), changes.removed)
        assertEquals(songs.first(), changes.entries.first())
        assertEquals(songs.last(), changes.entries.last())
    }

    @Test
    fun `a different policy at the same timestamp discards stale expiry and pending skips`() = runTest {
        withRepository { repository, _ ->
            val old = song("song").copy(suppressCount = 1, suppressUsed = 1, exhaustedAtMs = 10, updatedAtMs = 5)
            repository.upsert(old)
            val newer = SyncDislikeEntry("song", suppressCount = 2, updatedAtMs = 5)
            repository.applySyncedEntries(listOf(newer), emptyList())
            repository.recordBatchOutcome(setOf(old.revision), emptySet())

            val current = repository.snapshotEntries().single()
            assertEquals(2, current.suppressCount)
            assertEquals(0, current.suppressUsed)
            assertNull(current.exhaustedAtMs)
            assertEquals(current.revision, current.copy(title = "new", suppressUsed = 1).revision)
        }
    }

    @Test
    fun `decode returns empty for null or blank payload`() {
        assertEquals(emptySet<String>(), decodeDislikedKeys(null))
        assertEquals(emptySet<String>(), decodeDislikedKeys(""))
        assertEquals(emptySet<String>(), decodeDislikedKeys("   "))
    }

    @Test
    fun `decode returns empty for malformed json`() {
        assertEquals(emptySet<String>(), decodeDislikedKeys("{not json"))
        assertEquals(emptySet<String>(), decodeDislikedKeys("\"just a string\""))
    }

    @Test
    fun `decode trims and drops blank entries`() {
        assertEquals(setOf("netease:1", "netease:2"), decodeDislikedKeys("""["  netease:1  ","","   ","netease:2"]"""))
    }

    @Test
    fun `decode deduplicates repeated keys`() {
        assertEquals(setOf("netease:1"), decodeDislikedKeys("""["netease:1","netease:1"]"""))
    }

    @Test
    fun `oversized v1 payload is migrated before the first write evicts oldest entries`() = runTest {
        val payload = (1..(DISLIKE_MAX_SONG_ENTRIES + 50)).joinToString(
            prefix = "[",
            postfix = "]",
        ) { "\"netease:$it\"" }

        withRepository { repository, store ->
            store.edit { it[mirrorKey] = payload }
            assertEquals(DISLIKE_MAX_SONG_ENTRIES + 50, repository.snapshot().size)

            repository.upsert(song("new").copy(createdAtMs = 2_000))

            val snapshot = repository.syncSnapshot()
            assertEquals(DISLIKE_MAX_SONG_ENTRIES, snapshot.entries.size)
            assertEquals((1..51).map { "netease:$it" }.toSet(), snapshot.deletions.map { it.key }.toSet())
            assertTrue("netease:1050" in decodeDislikedKeys(store.data.first()[mirrorKey]))
        }
    }

    @Test
    fun `limit trimming keeps the most recently added key and writes a tombstone`() = runTest {
        withRepository { repository, store ->
            val existing = (1..DISLIKE_MAX_SONG_ENTRIES).map { index ->
                song("netease:$index").copy(createdAtMs = index.toLong())
            }
            store.edit { it[entriesKey] = encodeDislikeEntries(existing) }

            assertTrue(repository.toggle("netease:new"))

            val snapshot = repository.syncSnapshot()
            assertEquals(DISLIKE_MAX_SONG_ENTRIES, snapshot.entries.size)
            assertEquals(listOf(SyncDislikeDeletion("netease:1", "SONG", 2)), snapshot.deletions)
            assertTrue("netease:new" in repository.snapshot())
            assertFalse("netease:1" in decodeDislikedKeys(store.data.first()[mirrorKey]))
        }
    }

    @Test
    fun `default is permanent even with old preferences and toggle uses one normalized template`() = runTest {
        withRepository { repository, store ->
            store.edit { it[stringPreferencesKey("disliked_default_suppress")] = "2" }
            assertEquals(DislikePolicyTemplate.DEFAULT, repository.defaultTemplate())
            assertTrue(repository.toggle("old"))
            assertTrue(repository.snapshotEntries().single().permanent)

            repository.setDefaultTemplate(DislikePolicyTemplate(false, 11, 91))
            assertEquals(DislikePolicyTemplate(false, 10, 90), repository.defaultTemplateFlow.first())
            assertTrue(store.data.first()[templateKey].orEmpty().contains("\"blockDays\":90"))
            val display = DislikeDisplay("Title", "Artist", "cover")
            assertFalse(repository.toggle("  "))
            assertTrue(repository.toggle(" new ", display = display))
            val new = repository.snapshotEntries().single { it.key == "new" }
            assertEquals(10, new.suppressCount)
            assertEquals(new.createdAtMs + 90L * 86_400_000, new.blockUntilMs)
            assertEquals(display, DislikeDisplay(new.title, new.subtitle, new.coverUrl))
            assertTrue(repository.snapshotEntries().single { it.key == "old" }.permanent)
            assertEquals(setOf("old", "new"), repository.dislikedKeysFlow.first())
            assertFalse(repository.toggle("new"))
            assertEquals(setOf("old"), decodeDislikedKeys(store.data.first()[mirrorKey]))
        }
    }

    @Test
    fun `a song marked by an older version is shown as marked and can be unmarked`() = runTest {
        withRepository { repository, _ ->
            repository.toggle("39175763|netease|")
            assertTrue("netease:39175763" in repository.dislikedKeysFlow.first())
            assertFalse(repository.toggle("netease:39175763"))
            assertTrue(repository.snapshotEntries().isEmpty())
            assertEquals("39175763|netease|", repository.syncSnapshot().deletions.single().key)
        }
    }

    @Test
    fun `concurrent toggles alternate and end in the original state`() = runTest {
        withRepository { repository, store ->
            val results = List(12) { async { repository.toggle("same") } }.awaitAll()

            assertEquals(6, results.count { it })
            assertTrue(repository.snapshotEntries().isEmpty())
            assertEquals("[]", store.data.first()[mirrorKey])
            assertEquals("same", repository.syncSnapshot().deletions.single().key)
        }
    }

    @Test
    fun `toggle reports final status when clock skew causes the new entry to be evicted`() = runTest {
        withRepository { repository, store ->
            val existing = (1..DISLIKE_MAX_SONG_ENTRIES).map { index ->
                song("future:$index").copy(createdAtMs = Long.MAX_VALUE - index)
            }
            store.edit { it[entriesKey] = encodeDislikeEntries(existing) }

            assertFalse(repository.toggle("new"))

            assertEquals(DISLIKE_MAX_SONG_ENTRIES, repository.snapshot().size)
            assertEquals("new", repository.syncSnapshot().deletions.single().key)
        }
    }

    @Test
    fun `count increments only when blocking and records exhaustion without revising policy`() = runTest {
        withRepository { repository, store ->
            val explicit = song("explicit").copy(suppressCount = 2, suppressUsed = 1, updatedAtMs = 50)
            val legacy = song("legacy").copy(suppressUsed = 1)
            val alreadyRecorded = song("recorded").copy(suppressCount = 1, exhaustedAtMs = 1)
            val dateExpired = song("date").copy(suppressCount = 3, blockUntilMs = 10)
            val current = listOf(explicit, legacy, alreadyRecorded, dateExpired)
            store.edit { it[entriesKey] = encodeDislikeEntries(current) }
            val refs = current.map { it.revision }.toSet()

            assertTrue(repository.recordBatchOutcome(refs, emptySet(), nowMs = 10_000).isEmpty())

            val byKey = repository.snapshotEntries().associateBy { it.key }
            assertEquals(explicit.copy(suppressUsed = 2, exhaustedAtMs = 10_000), byKey["explicit"])
            assertEquals(legacy, byKey["legacy"])
            assertEquals(alreadyRecorded.copy(suppressUsed = 1), byKey["recorded"])
            assertEquals(dateExpired, byKey["date"])
            assertEquals(setOf("legacy"), decodeDislikedKeys(store.data.first()[mirrorKey]))
        }
    }

    @Test
    fun `synced entries keep newer local policy and restore only local display and matching expiry`() = runTest {
        withRepository { repository, store ->
            val localEdited = song("local").copy(suppressCount = 5, suppressUsed = 3, updatedAtMs = 200)
            val sameRevision = song("same").copy(suppressCount = 2, suppressUsed = 2, exhaustedAtMs = 101, updatedAtMs = 200)
            val newerRemote = song("updated").copy(suppressCount = 2, suppressUsed = 2, exhaustedAtMs = 102, updatedAtMs = 200, coverUrl = "cover")
            store.edit { it[entriesKey] = encodeDislikeEntries(listOf(localEdited, sameRevision, newerRemote)) }

            repository.applySyncedEntries(
                listOf(
                    SyncDislikeEntry("local", suppressCount = 2, suppressUsed = 2, updatedAtMs = 100),
                    SyncDislikeEntry("remote", updatedAtMs = 100),
                    SyncDislikeEntry("same", suppressCount = 2, suppressUsed = 3, updatedAtMs = 200, title = "Same"),
                    SyncDislikeEntry("updated", suppressCount = 2, suppressUsed = 2, updatedAtMs = 300, subtitle = "Remote"),
                ),
                emptyList(),
            )

            val byKey = repository.snapshotEntries().associateBy { it.key }
            assertEquals(setOf("local", "remote", "same", "updated"), byKey.keys)
            assertEquals(localEdited, byKey["local"])
            assertEquals(sameRevision.copy(suppressUsed = 3, title = "Same"), byKey["same"])
            assertEquals("Remote", byKey["updated"]?.subtitle)
            assertEquals("cover", byKey["updated"]?.coverUrl)
            assertTrue(byKey.getValue("updated").exhaustedAtMs!! > 102)
            assertEquals(setOf("local", "remote"), decodeDislikedKeys(store.data.first()[mirrorKey]))
        }
    }

    @Test
    fun `batch counts at most one rejection per rule and announces release once`() = runTest {
        withRepository { repository, store ->
            val first = song("first").copy(suppressCount = 3)
            val second = song("second").copy(suppressCount = 3, suppressUsed = 2)
            val untouched = song("untouched").copy(suppressUsed = 1)
            store.edit { it[entriesKey] = encodeDislikeEntries(listOf(first, second, untouched)) }
            val rejected = setOf(first.revision, second.revision)

            assertEquals(emptyList<DislikeEntry>(), repository.recordBatchOutcome(rejected, emptySet(), 10_000))
            assertEquals(
                listOf(first.copy(suppressUsed = 1), second.copy(suppressUsed = 3, exhaustedAtMs = 10_000), untouched),
                repository.snapshotEntries(),
            )
            val released = second.copy(suppressUsed = 4, exhaustedAtMs = 10_000)
            assertEquals(listOf(released), repository.recordBatchOutcome(emptySet(), rejected, 11_000))
            assertTrue(repository.recordBatchOutcome(emptySet(), rejected, 12_000).isEmpty())
            assertEquals(released, repository.snapshotEntries().single { it.key == "second" })
        }
    }

    @Test
    fun `removeRefs deletes only matching kind and clear records remaining deletions`() = runTest {
        withRepository { repository, store ->
            val song = song("shared")
            val artist = song.copy(kind = DislikeKind.ARTIST, createdAtMs = 2)
            repository.upsert(song)
            repository.upsert(artist)
            assertEquals("[\"shared\"]", store.data.first()[mirrorKey])

            repository.removeRefs(listOf("shared" to DislikeKind.SONG, "missing" to DislikeKind.SONG))
            assertEquals(listOf(artist), repository.snapshotEntries())
            assertTrue(repository.dislikedKeysFlow.first().isEmpty())
            assertEquals("SONG", repository.syncSnapshot().deletions.single().kind)
            assertEquals("[]", store.data.first()[mirrorKey])

            repository.clear()
            assertTrue(repository.snapshot().isEmpty())
            assertEquals(setOf("SONG", "ARTIST"), repository.syncSnapshot().deletions.map { it.kind }.toSet())
        }
    }

    @Test
    fun `purge stamps legacy exhaustion and removes expired records at the grace boundary`() = runTest {
        withRepository { repository, store ->
            val date = song("date").copy(blockUntilMs = 10)
            val count = song("count").copy(suppressCount = 1, suppressUsed = 1)
            val permanent = song("permanent").copy(permanent = true)
            repository.upsert(date)
            repository.upsert(count)
            repository.upsert(permanent)
            val now = 10 + DISLIKE_PURGE_GRACE_MS

            assertEquals(1, repository.purgeExpired(now))
            assertEquals(now, repository.snapshotEntries().single { it.key == "count" }.exhaustedAtMs)
            assertEquals("date", repository.syncSnapshot().deletions.single().key)
            assertEquals(setOf("permanent"), decodeDislikedKeys(store.data.first()[mirrorKey]))
            assertEquals(0, repository.purgeExpired(now + DISLIKE_PURGE_GRACE_MS - 1))
            assertEquals(1, repository.purgeExpired(now + DISLIKE_PURGE_GRACE_MS))
            assertEquals(listOf(permanent), repository.snapshotEntries())
        }
    }

    @Test
    fun `display updates preserve policy revision and applying a policy resets usage`() = runTest {
        withRepository { repository, store ->
            val original = song("song").copy(
                suppressCount = 1, suppressUsed = 2, exhaustedAtMs = 5, updatedAtMs = 10,
                title = "Old title", subtitle = "Artist", coverUrl = "cover",
            )
            repository.upsert(original)
            val ref = "song" to DislikeKind.SONG
            val display = DislikeDisplay(title = "New title")
            repository.updateDisplay(mapOf(ref to display, ("missing" to DislikeKind.SONG) to display))
            val updated = original.copy(title = "New title")
            assertEquals(listOf(updated), repository.snapshotEntries())
            val recorded = store.data.first()
            repository.updateDisplay(mapOf(ref to display))
            assertEquals(recorded, store.data.first())

            repository.applyPolicy(listOf(ref), DislikePolicyTemplate(permanent = false, suppressCount = 3))
            val revised = repository.snapshotEntries().single()
            assertTrue(revised.updatedAtMs > updated.updatedAtMs)
            assertEquals(updated.copy(suppressCount = 3, suppressUsed = 0, exhaustedAtMs = null, updatedAtMs = revised.updatedAtMs), revised)
            assertNull(revised.blockUntilMs)
            assertEquals(setOf("song"), decodeDislikedKeys(store.data.first()[mirrorKey]))
        }
    }

    @Test
    fun `quick removal and remark defeat stale counts and discard the covered tombstone`() = runTest {
        withRepository { repository, _ ->
            repository.setDefaultTemplate(DislikePolicyTemplate(false, 1))
            assertTrue(repository.toggle("song"))
            val revision = repository.snapshotEntries().single().revision
            repository.recordBatchOutcome(setOf(revision), emptySet())
            val stale = repository.syncSnapshot().entries
            assertFalse(repository.toggle("song"))
            val deleted = repository.syncSnapshot().deletions
            assertTrue(deleted.single().deletedAt > stale.single().updatedAtMs)

            assertTrue(repository.toggle("song"))
            repository.applySyncedEntries(stale, deleted)
            val snapshot = repository.syncSnapshot()
            assertEquals(0, snapshot.entries.single().suppressUsed)
            assertTrue(snapshot.deletions.isEmpty())
        }
    }

    @Test
    fun `local mutation bounds old tombstones and keeps the newest deletion`() = runTest {
        withRepository { repository, store ->
            val old = (1L..2_001).map { SyncDislikeDeletion("old:$it", "SONG", it) }
            store.edit { it[deletionsKey] = encodeDislikeDeletions(old) }
            repository.upsert(song("new"))
            repository.removeRefs(listOf("new" to DislikeKind.SONG))

            val deletions = repository.syncSnapshot().deletions
            assertEquals(2_000, deletions.size)
            assertTrue(deletions.any { it.key == "new" })
            assertFalse(deletions.any { it.key in setOf("old:1", "old:2") })
        }
    }

    @Test
    fun `first sync applies legacy tombstones before pruning the archive`() = runTest {
        withRepository { repository, store ->
            val old = (1L..2_001).map { SyncDislikeDeletion("old:$it", "SONG", it) }
            store.edit { it[deletionsKey] = encodeDislikeDeletions(old) }
            val snapshot = repository.syncSnapshot()

            val sections = SyncDislikeMergePolicy.mergeSections(
                snapshot.entries, listOf(SyncDislikeEntry("old:1")), snapshot.deletions, emptyList(),
            )

            assertTrue(sections.entries.isEmpty())
            assertEquals(2_000, sections.deletions.size)
        }
    }

    private fun decodeDislikedKeys(raw: String?): Set<String> =
        decodeDislikeEntries(rawV2 = null, rawV1 = raw).map { it.key }.toSet()

    private fun song(key: String) = DislikeEntry(key, DislikeKind.SONG)

    private suspend fun TestScope.withRepository(
        block: suspend (DislikedSongRepository, DataStore<Preferences>) -> Unit,
    ) {
        val file = temporary.newFile("dislikes.preferences_pb")
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(StandardTestDispatcher(testScheduler) + job),
            produceFile = { file },
        )
        try {
            block(DislikedSongRepository(store), store)
        } finally {
            job.cancelAndJoin()
        }
    }
}
