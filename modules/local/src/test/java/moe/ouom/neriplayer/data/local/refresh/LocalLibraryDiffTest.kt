package moe.ouom.neriplayer.data.local.refresh

import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLibraryDiffTest {
    private val kept = fileSong("$MUSIC/kept.mp3")

    private fun diff(baseline: List<SongItem>, scanned: List<SongItem>, entries: List<SongItem>): LocalLibraryDiff =
        diffLocalLibrary(libraryFilesOf(baseline), libraryFilesOf(scanned), scanned, entries)

    @Test
    fun `an empty candidate list never reads playlist members`() {
        var reads = 0
        val entries = object : AbstractList<SongItem>() {
            override val size = 100_000
            override fun get(index: Int) = kept.also { reads++ }
        }
        assertEquals(LocalLibraryDiff(emptyList(), emptyList(), emptyMap()), diff(emptyList(), emptyList(), entries))
        assertEquals(0, reads)
    }

    @Test
    fun `an observed old path prevents a move even when the reused id has the same timestamp`() {
        val original = kept.copy(mediaUri = mediaStoreUri(7))
        val reindexed = original.copy(mediaUri = mediaStoreUri(8))
        val fresh = fileSong("$MUSIC/fresh.mp3", mediaUri = mediaStoreUri(7))
        val baseline = libraryFilesOf(listOf(original))
        val observer = LocalLibraryScanObserver(baseline)
        val selected = observer.select(listOf(fresh, reindexed))

        assertEquals(listOf(fresh), selected)
        assertEquals(ScannedReference(mediaStoreUri(8), kept.durationMs), observer.mediaReferences[kept.localFilePath])
        assertEquals(ScannedReference(mediaStoreUri(7)), observer.mediaReferences[fresh.localFilePath])
        val changes = diffLocalLibrary(baseline, observer.files, selected, listOf(original))
        assertEquals(listOf(fresh), changes.additions)
        assertTrue(changes.moves.isEmpty())
        assertTrue(changes.modified.isEmpty())
    }

    @Test
    fun `a moved file is followed even when another file took its place`() {
        val entry = kept.copy(mediaUri = mediaStoreUri(7))
        val moved = fileSong("$MUSIC/album/kept.mp3", mediaUri = mediaStoreUri(7))
        val successor = fileSong("$MUSIC/kept.mp3", mediaUri = mediaStoreUri(8), modifiedAtMs = 8_000_000L)

        for (scanned in listOf(listOf(moved, successor), listOf(successor, moved))) {
            val changes = diff(listOf(entry), scanned, listOf(entry))
            assertEquals(LocalLibraryMove(entry, moved), changes.moves.single())
            assertEquals(libraryKeysOf(successor).toSet(), changes.successors)
            assertTrue(changes.additions.isEmpty() && changes.modified.isEmpty())
        }
    }

    @Test
    fun `a moved file is followed when its replacement has the same timestamp`() {
        val entry = kept.copy(mediaUri = mediaStoreUri(7), customName = "mine")
        val moved = fileSong("$MUSIC/album/kept.mp3", mediaUri = mediaStoreUri(7))
        val successor = fileSong("$MUSIC/kept.mp3", mediaUri = mediaStoreUri(8), name = "other")
        val baseline = libraryFilesOf(listOf(entry))
        fun changes(moved: SongItem): LocalLibraryDiff {
            val observer = LocalLibraryScanObserver(baseline)
            val selected = observer.select(listOf(successor, moved))
            assertEquals(listOf(moved), selected)
            return diffLocalLibrary(baseline, observer.files, selected, listOf(entry))
        }

        val followed = changes(moved)
        assertEquals(LocalLibraryMove(entry, moved), followed.moves.single())
        assertEquals(setOf("$MUSIC/kept.mp3"), followed.successors)
        assertTrue(followed.additions.isEmpty() && followed.modified.isEmpty())
        // 歌名或时长对不上，就是编号换给了另一首歌
        for (other in listOf(moved.copy(name = "fresh"), moved.copy(durationMs = 200_000L), moved.copy(durationMs = 0L))) {
            val added = changes(other)
            assertEquals(listOf(other), added.additions)
            assertTrue(added.moves.isEmpty() && added.successors.isEmpty())
        }
    }

    @Test
    fun `files renamed onto each other keep their own entries`() {
        val first = fileSong("$MUSIC/01.mp3", mediaUri = mediaStoreUri(1), modifiedAtMs = 1_000_000L)
        val second = fileSong("$MUSIC/02.mp3", mediaUri = mediaStoreUri(2), modifiedAtMs = 2_000_000L)
        val entries = listOf(first, second)
        val firstNow = fileSong("$MUSIC/02.mp3", mediaUri = mediaStoreUri(1), modifiedAtMs = 1_000_000L)

        for (place in listOf("01", "03")) {
            val secondNow = fileSong("$MUSIC/$place.mp3", mediaUri = mediaStoreUri(2), modifiedAtMs = 2_000_000L)
            val changes = diff(entries, listOf(firstNow, secondNow), entries)
            assertEquals(listOf(LocalLibraryMove(first, firstNow), LocalLibraryMove(second, secondNow)), changes.moves)
            assertTrue(changes.additions.isEmpty() && changes.modified.isEmpty() && changes.successors.isEmpty())
        }
        // 两个文件都没动、只有编号对调时，条目留在原来的路径
        val renumbered = listOf(first.copy(mediaUri = mediaStoreUri(2)), second.copy(mediaUri = mediaStoreUri(1)))
        assertTrue(diff(entries, renumbered, entries).moves.isEmpty())
    }

    @Test
    fun `only references taken over by another file are replaced`() {
        val lost = fileSong("$MUSIC/lost.mp3", mediaUri = mediaStoreUri(1))
        val taken = fileSong("$MUSIC/taken.mp3", mediaUri = mediaStoreUri(2))
        val unseen = fileSong("$MUSIC/unseen.mp3", mediaUri = mediaStoreUri(3))
        val references = mapOf(
            "$MUSIC/lost.mp3" to mediaStoreUri(11), "$MUSIC/taken.mp3" to mediaStoreUri(12),
            "$MUSIC/new.mp3" to mediaStoreUri(2), "$MUSIC/other.mp3" to mediaStoreUri(3)
        ).mapValues { ScannedReference(it.value) }

        assertEquals(mapOf("$MUSIC/taken.mp3" to mediaStoreUri(12)), reusedReferences(listOf(lost, taken, unseen), references).byPath)
        assertTrue(reusedReferences(listOf(taken), emptyMap()).byPath.isEmpty())
    }

    @Test
    fun `an id reported for two files is given to neither`() {
        val first = fileSong("$MUSIC/first.mp3", mediaUri = mediaStoreUri(1))
        val second = fileSong("$MUSIC/second.mp3", mediaUri = mediaStoreUri(2))
        // 扫完 first 所在的来源之后媒体库重新编号，9 又给了 fresh
        val references = mapOf(
            "$MUSIC/first.mp3" to mediaStoreUri(9), "$MUSIC/fresh.mp3" to mediaStoreUri(9),
            "$MUSIC/second.mp3" to mediaStoreUri(1), "$MUSIC/other.mp3" to mediaStoreUri(2)
        ).mapValues { ScannedReference(it.value) }

        assertEquals(mapOf("$MUSIC/second.mp3" to mediaStoreUri(1)), reusedReferences(listOf(first, second), references).byPath)
    }

    /** 媒体库给的时长和标签里的可以差很多，光凭原路径对不上不能当成互换 */
    @Test
    fun `a length that never matched does not keep a reused id`() {
        val song = fileSong("$MUSIC/song.mp3", mediaUri = mediaStoreUri(1)).copy(durationMs = 180_000L)
        fun referencesWithOldIdAt(durationMs: Long) = mapOf(
            "$MUSIC/song.mp3" to ScannedReference(mediaStoreUri(2), 240_000L),
            "$MUSIC/other.mp3" to ScannedReference(mediaStoreUri(1), durationMs)
        )

        for (unrelated in listOf(0L, 90_000L)) {
            assertEquals(
                mapOf("$MUSIC/song.mp3" to mediaStoreUri(2)),
                reusedReferences(listOf(song), referencesWithOldIdAt(unrelated)).byPath
            )
        }
        assertTrue(reusedReferences(listOf(song), referencesWithOldIdAt(180_400L)).byPath.isEmpty())
    }

    @Test
    fun `an unchanged library produces no changes`() {
        assertEquals(
            LocalLibraryDiff(additions = emptyList(), moves = emptyList(), modified = emptyMap()),
            diff(baseline = listOf(kept), scanned = listOf(kept), entries = listOf(kept))
        )
    }

    @Test
    fun `files that appeared after the last scan are added once`() {
        val fresh = fileSong("$MUSIC/fresh.mp3")

        val changes = diff(listOf(kept), listOf(kept, fresh, fresh.copy(name = "again")), listOf(kept))

        assertEquals(listOf(fresh), changes.additions)
        assertTrue(changes.moves.isEmpty())
        assertTrue(changes.modified.isEmpty())
    }

    @Test
    fun `files the user left out or removed do not come back`() {
        val leftOut = fileSong("$MUSIC/left-out.mp3", modifiedAtMs = 1_000_000L)
        val touched = leftOut.copy(sourceModifiedAtMs = 9_000_000L)

        val changes = diff(listOf(kept, leftOut), listOf(kept, touched), listOf(kept))

        assertTrue(changes.additions.isEmpty())
        assertTrue(changes.modified.isEmpty())
    }

    @Test
    fun `a left out file is still recognised after it moved`() {
        val leftOut = fileSong("$MUSIC/left-out.mp3", mediaUri = mediaStoreUri(4))
        val moved = fileSong("$MUSIC/sorted/renamed.mp3", mediaUri = mediaStoreUri(4))

        assertEquals(
            LocalLibraryDiff(emptyList(), emptyList(), emptyMap()),
            diff(listOf(kept, leftOut), listOf(kept, moved), listOf(kept))
        )
    }

    @Test
    fun `a reused media store id does not hide a new file`() {
        val leftOut = fileSong("$MUSIC/left-out.mp3", mediaUri = mediaStoreUri(4))
        val fresh = fileSong("$MUSIC/fresh.mp3", mediaUri = mediaStoreUri(4), modifiedAtMs = 8_000_000L)
        val undated = fresh.copy(sourceModifiedAtMs = null)

        assertEquals(listOf(fresh), diff(listOf(leftOut), listOf(fresh), emptyList()).additions)
        assertEquals(
            listOf(undated),
            diff(listOf(leftOut.copy(sourceModifiedAtMs = null)), listOf(undated), emptyList()).additions
        )
    }

    @Test
    fun `an entry imported another way is not added again`() {
        val shared = fileSong("$MUSIC/shared.mp3", mediaUri = mediaStoreUri(3))

        val changes = diff(listOf(kept), listOf(kept, shared), listOf(kept, fileSong("$MUSIC/shared.mp3")))

        assertTrue(changes.additions.isEmpty())
        assertTrue(changes.moves.isEmpty())
    }

    @Test
    fun `same names in different folders are separate files`() {
        val other = fileSong("$MUSIC/live/kept.mp3")

        assertEquals(listOf(other), diff(listOf(kept), listOf(kept, other), listOf(kept)).additions)
    }

    @Test
    fun `a retagged file refreshes the existing entry`() {
        val retagged = kept.copy(name = "new title", sourceModifiedAtMs = 5_000_000L)

        assertEquals(mapOf("$MUSIC/kept.mp3" to kept), diff(listOf(kept), listOf(retagged), listOf(kept)).modified)
    }

    @Test
    fun `modification times only count when both scans know them to the second`() {
        val millisecondsApart = kept.copy(sourceModifiedAtMs = 1_000_999L)
        val unknown = kept.copy(sourceModifiedAtMs = null)

        assertTrue(diff(listOf(kept), listOf(millisecondsApart), listOf(kept)).modified.isEmpty())
        assertTrue(diff(listOf(kept), listOf(unknown), listOf(kept)).modified.isEmpty())
        assertTrue(diff(listOf(unknown), listOf(kept), listOf(kept)).modified.isEmpty())
    }

    @Test
    fun `a moved file updates its entry and keeps what the user edited`() {
        val entry = fileSong("$MUSIC/old.mp3", mediaUri = mediaStoreUri(5)).copy(
            customName = "my title",
            customArtist = "my artist",
            customCoverUrl = "/covers/mine.jpg",
            userLyricOffsetMs = 250L,
            matchedLyric = "[00:01]matched",
            matchedLyricSource = MusicPlatform.CLOUD_MUSIC,
            matchedSongId = "12"
        )
        val moved = fileSong("$MUSIC/sorted/new.mp3", mediaUri = mediaStoreUri(5))

        val changes = diff(listOf(entry), listOf(moved), listOf(entry))

        assertTrue(changes.additions.isEmpty())
        val updated = changes.moves.single().scannedWithUserEdits()
        assertEquals("$MUSIC/sorted/new.mp3", updated.localFilePath)
        assertEquals("my title", updated.customName)
        assertEquals("my artist", updated.customArtist)
        assertEquals("/covers/mine.jpg", updated.customCoverUrl)
        assertEquals(250L, updated.userLyricOffsetMs)
        assertEquals("[00:01]matched", updated.matchedLyric)
        assertEquals("12", updated.matchedSongId)
    }

    @Test
    fun `lyrics stored in the file win over an older online match`() {
        val entry = kept.copy(matchedLyric = "online", matchedLyricSource = MusicPlatform.CLOUD_MUSIC)
        val inFile = kept.copy(matchedLyric = "embedded")

        val updated = LocalLibraryMove(entry, inFile).scannedWithUserEdits()

        assertEquals("embedded", updated.matchedLyric)
        assertNull(updated.matchedLyricSource)
        val edited = entry.copy(lyricSyncEdited = true, matchedLyric = "typed by hand")
        assertEquals("typed by hand", LocalLibraryMove(edited, inFile).scannedWithUserEdits().matchedLyric)
    }

    @Test
    fun `an entry saved without a path is recognised once its path is known`() {
        val entry = fileSong(path = null, mediaUri = mediaStoreUri(8))
        val nowWithPath = fileSong("$MUSIC/eight.mp3", mediaUri = mediaStoreUri(8))

        val changes = diff(listOf(entry), listOf(nowWithPath), listOf(entry))

        assertEquals(LocalLibraryDiff(emptyList(), emptyList(), emptyMap()), changes)
    }

    @Test
    fun `the observer lists every file but only lets new and modified ones through`() {
        val modified = fileSong("$MUSIC/modified.mp3")
        val observer = LocalLibraryScanObserver(libraryFilesOf(listOf(kept, modified)))
        val fresh = fileSong("$MUSIC/fresh.mp3")
        val touched = modified.copy(sourceModifiedAtMs = 7_000_000L)

        assertEquals(listOf(touched, fresh), observer.select(listOf(kept, touched, fresh)))
        assertTrue(observer.select(listOf(kept)).isEmpty())
        assertEquals(
            mapOf("$MUSIC/kept.mp3" to 1_000L, "$MUSIC/modified.mp3" to 7_000L, "$MUSIC/fresh.mp3" to 1_000L),
            observer.files
        )
    }
}
