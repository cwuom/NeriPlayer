package moe.ouom.neriplayer.data.sync.store.state

import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.store.testing.MemorySyncPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SyncLegacyLyricLedgerCompactionTest {
    @get:Rule val temporary = TemporaryFolder()
    private val preferences = MemorySyncPreferences()
    private val directory by lazy { temporary.newFolder() }
    private val song = SyncSong(id = 1, album = "netease", matchedLyric = "旧歌词全文", originalLyric = "旧原词")
    private val stored = SyncSongLyricMergePolicy.normalize(song)

    @Test fun repeatedCandidatesWithNewDisplayFieldsNeverGrowTheLedger() {
        val storage = storage()
        repeat(20) { storage.retainLegacyLyricCandidates(listOf(song.copy(name = "歌名$it", addedAt = it.toLong()))) }
        assertEquals(listOf(song), storage.getLegacyLyricCandidates())
    }

    @Test fun computerPathsNeverStayInTheLedger() {
        val path = "D:\\Music\\a.flac"
        val file = SyncSong(id = 8, album = "专辑", mediaUri = path, matchedLyric = "电脑里的歌")
        seed(KEY_LEGACY_LYRIC_RECOVERY, listOf(song.copy(mediaUri = path), file))
        val storage = storage()
        assertTrue(storage.compactLegacyLyrics())
        assertEquals(listOf(song), storage.getLegacyLyricCandidates())
        storage.retainLegacyLyricCandidates(listOf(song.copy(mediaUri = path), file))
        assertEquals(listOf(song), storage.getLegacyLyricCandidates())
    }

    @Test fun aLedgerWrittenByAnOlderVersionIsTidiedOnceAndThenLeftAlone() {
        val other = song.copy(matchedLyric = "另一份全文")
        seed(KEY_LEGACY_LYRIC_RECOVERY, (1..30).flatMap { listOf(song.copy(name = "歌名$it"), other.copy(artist = "歌手$it")) })
        val storage = storage()
        assertEquals(60, storage.getLegacyLyricCandidates().size)
        assertTrue(storage.compactLegacyLyrics())
        assertEquals(listOf(song, other), storage.getLegacyLyricCandidates())
        val marker = preferences.values[KEY_LEGACY_LYRIC_RECOVERY]
        assertFalse(storage.compactLegacyLyrics())
        assertFalse(storage().compactLegacyLyrics())
        assertEquals(marker, preferences.values[KEY_LEGACY_LYRIC_RECOVERY])
        assertEquals(0L, storage.getSyncMutationVersion())
    }

    @Test fun textHeldByTheRegistryLeavesTheLedgerAndReturnsWhenTheEntryIsReplaced() {
        seed(KEY_LYRIC_OVERRIDES, listOf(stored))
        seed(KEY_LEGACY_LYRIC_RECOVERY, listOf(song))
        val storage = storage()
        assertTrue(storage.compactLegacyLyrics())
        assertTrue(storage.getLegacyLyricCandidates().isEmpty())
        assertEquals(listOf(stored), storage.getLyricOverrides())

        val edited = stored.copy(matchedLyric = "用户编辑", lyricSyncRevision = 50)
        storage.recordLyricOverride(edited)
        assertEquals(edited.matchedLyric, storage.getLyricOverrides().single().matchedLyric)
        val restarted = SecureTokenStorage(preferences.restart().preferences, directory)
        assertEquals(stored, SyncSongLyricMergePolicy.prepareLegacy(restarted.getLegacyLyricCandidates().single()))
    }

    @Test fun applyingMergedOverridesHandsDisplacedTextBackInTheSameCommit() {
        val kept = SyncSongLyricMergePolicy.normalize(song.copy(id = 2))
        seed(KEY_LYRIC_OVERRIDES, listOf(stored, kept))
        val storage = storage()
        val merged = listOf(stored.copy(matchedLyric = "远端编辑", lyricSyncRevision = 9), kept)
        preferences.failNextCommit = true
        runCatching { storage.setLyricOverridesIfMutationVersion(storage.getSyncMutationVersion(), merged) }
        val failed = SecureTokenStorage(preferences.restart().preferences, directory)
        assertEquals(setOf(stored, kept), failed.getLyricOverrides().toSet())
        assertTrue(failed.getLegacyLyricCandidates().isEmpty())

        assertTrue(failed.setLyricOverridesIfMutationVersion(failed.getSyncMutationVersion(), merged))
        assertEquals(setOf(9L, 1L), failed.getLyricOverrides().mapTo(HashSet()) { it.lyricSyncRevision })
        assertEquals(stored, SyncSongLyricMergePolicy.prepareLegacy(failed.getLegacyLyricCandidates().single()))
    }

    @Test fun restoredRegistryTextThatLosesToALocalEditStaysInTheLedger() {
        val storage = storage()
        val edited = stored.copy(matchedLyric = "本机编辑", lyricSyncRevision = 50)
        storage.recordLyricOverride(edited)
        // 整理后的备份只在登记表里保存这份旧全文
        repeat(2) { assertTrue(storage.setLyricOverridesIfMutationVersion(storage.getSyncMutationVersion(), listOf(stored))) }
        assertEquals(edited.matchedLyric, storage.getLyricOverrides().single().matchedLyric)
        assertEquals(stored, SyncSongLyricMergePolicy.prepareLegacy(storage.getLegacyLyricCandidates().single()))
    }

    @Test fun remoteRegistryTextThatLosesToALocalEditIsKeptBeforeTheRemoteCopyIsOverwritten() {
        val storage = storage()
        storage.recordLyricOverride(stored.copy(matchedLyric = "本机编辑", lyricSyncRevision = 50))
        val version = storage.getSyncMutationVersion()
        val known = SyncSongLyricMergePolicy.normalize(song.copy(id = 2))
        val newer = known.copy(id = 3, lyricSyncRevision = 7)
        repeat(2) { storage.retainLegacyLyrics(SyncData(lyricOverrides = listOf(stored, known, newer))) }
        assertEquals(stored, SyncSongLyricMergePolicy.prepareLegacy(storage.getLegacyLyricCandidates().single()))
        assertEquals(version, storage.getSyncMutationVersion())
    }

    @Test fun aRegistryEntryWithoutMatchedTextIsNotTreatedAsTheFilledInCandidate() {
        val incomplete = stored.copy(matchedLyric = null, originalLyric = "原词")
        val candidate = SyncSong(id = 1, album = "netease", matchedLyric = "原词", originalLyric = "原词")
        seed(KEY_LYRIC_OVERRIDES, listOf(incomplete))
        seed(KEY_LEGACY_LYRIC_RECOVERY, listOf(candidate))
        val storage = storage()
        storage.compactLegacyLyrics()
        assertEquals(listOf(candidate), storage.getLegacyLyricCandidates())
    }

    private fun storage() = SecureTokenStorage(preferences.preferences, directory)

    private fun seed(key: String, songs: List<SyncSong>) {
        val files = SyncDeletionStateStorage(preferences.preferences, directory)
        assertTrue(files.commitEdit { files.write(this, key, songs) })
    }
}
