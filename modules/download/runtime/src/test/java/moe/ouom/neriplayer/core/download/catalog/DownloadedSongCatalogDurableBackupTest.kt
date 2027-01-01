package moe.ouom.neriplayer.core.download.catalog

import java.io.File
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadedSongCatalogDurableBackupTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `durable catalog round trip preserves complete song metadata`() {
        val song = DownloadedSong(
            id = 42L,
            name = "title",
            subtitle = "译名",
            artist = "artist",
            album = "album",
            filePath = "content://downloads/audio/42.flac",
            fileSize = 123L,
            downloadTime = 456L,
            coverPath = "content://downloads/cover/42.jpg",
            coverUrl = "https://example.test/cover.jpg",
            matchedLyric = "matched",
            matchedTranslatedLyric = "translated",
            matchedRomanizedLyric = "romanized",
            matchedLyricSource = "netease",
            matchedSongId = "song-42",
            userLyricOffsetMs = 17L,
            customCoverUrl = "content://downloads/cover/custom.jpg",
            customName = "custom title",
            customArtist = "custom artist",
            originalName = "original title",
            originalArtist = "original artist",
            originalCoverUrl = "https://example.test/original.jpg",
            originalLyric = "original lyric",
            originalTranslatedLyric = "original translated",
            originalRomanizedLyric = "original romanized",
            mediaUri = "content://downloads/audio/42.flac",
            durationMs = 180_000L,
            stableKey = "42|netease|",
            sourceIdentityAlbum = "netease",
            sourceMediaUri = "https://music.example/42",
            sourceChannelId = "netease",
            sourceAudioId = "42",
            sourceSubAudioId = "sq",
            sourcePlaylistContextId = "playlist-1"
        )

        val restored = deserializeDownloadedSongsCatalog(
            raw = serializeDownloadedSongsCatalog(
                cacheKey = "root",
                songs = listOf(song),
                includeOriginalLyrics = true
            ),
            expectedCacheKey = "root",
            includeOriginalLyrics = true
        )

        assertEquals(listOf(song), restored)
    }

    @Test
    fun `legacy payload reader can recover original lyrics when fields are present`() {
        val song = song().copy(
            originalLyric = "original",
            originalTranslatedLyric = "translated",
            originalRomanizedLyric = "romanized"
        )

        val restored = deserializeDownloadedSongsCatalog(
            raw = serializeDownloadedSongsCatalog(
                cacheKey = "root",
                songs = listOf(song),
                includeOriginalLyrics = true
            ),
            expectedCacheKey = "root",
            includeOriginalLyrics = true
        )

        assertEquals(song, restored?.single())
    }

    @Test
    fun `old catalog file restores lyrics and ignores missing optional fields`() {
        val file = temporaryFolder.newFile("legacy-catalog.json")
        file.writeText(
            """
            {
              "songs": [null, {
                "id": 42,
                "name": "夜曲",
                "filePath": "content://downloads/audio/42.flac",
                "originalLyric": "[00:01.00]歌词\n[00:02.00]\"回声\"",
                "matchedLyric": "",
                "originalCoverUrl": null
              }],
              "cacheKey": "legacy-root"
            }
            """.trimIndent()
        )

        val restored = checkNotNull(readManagedCatalogBackupFile(file, "legacy-root")).single()

        assertEquals(42L, restored.id)
        assertEquals("夜曲", restored.name)
        assertNull(restored.subtitle)
        assertEquals("[00:01.00]歌词\n[00:02.00]\"回声\"", restored.originalLyric)
        assertEquals("", restored.matchedLyric)
        assertNull(restored.originalCoverUrl)
        assertNull(restored.originalTranslatedLyric)
        assertNull(readManagedCatalogBackupFile(file, "other-root"))
    }

    @Test
    fun `large durable backup round trips all lyric variants`() {
        val file = temporaryFolder.newFile("large-catalog.json")
        val lyric = "[00:01.00]第一行 \"回声\"\n".repeat(512)
        val songs = List(256) { index ->
            song().copy(
                id = index.toLong(),
                stableKey = "$index|local|",
                filePath = "content://audio/$index",
                matchedLyric = lyric,
                originalLyric = lyric,
                originalTranslatedLyric = lyric,
                originalRomanizedLyric = lyric
            )
        }

        assertTrue(writeManagedCatalogBackupFile(file, "root", songs))

        val restored = checkNotNull(readManagedCatalogBackupFile(file, "root"))
        assertEquals(songs.size, restored.size)
        restored.forEachIndexed { index, song ->
            assertEquals("content://audio/$index", song.filePath)
            assertEquals(lyric, song.matchedLyric)
            assertEquals(lyric, song.originalLyric)
            assertEquals(lyric, song.originalTranslatedLyric)
            assertEquals(lyric, song.originalRomanizedLyric)
        }
    }

    @Test
    fun `preview merge keeps complete backup metadata and adds current locator`() {
        val backup = song().copy(
            filePath = "content://old/audio",
            mediaUri = "content://old/audio",
            coverPath = "content://old/covers/song.jpg",
            originalLyric = "original"
        )
        val preview = song().copy(
            filePath = "content://new/audio",
            mediaUri = "content://new/audio",
            coverPath = "content://new/covers/song.jpg",
            fileSize = 999L,
            downloadTime = 888L
        )

        val merged = mergeCatalogBackupWithPreviews(
            backupSongs = listOf(backup),
            previewSongs = listOf(preview)
        )

        assertEquals(1, merged.size)
        assertEquals("content://new/audio", merged.single().filePath)
        assertEquals(999L, merged.single().fileSize)
        assertEquals("original", merged.single().originalLyric)
        assertEquals("content://new/covers/song.jpg", merged.single().coverPath)
        assertEquals(backup.name, merged.single().name)
    }

    @Test
    fun `legacy full payload wins over a minimal room preview`() {
        val legacy = song().copy(
            id = 42L,
            album = "Legacy album",
            coverPath = "content://covers/legacy.jpg",
            originalLyric = "legacy lyric",
            sourceChannelId = "netease",
            sourceAudioId = "42",
            stableKey = "42|netease|"
        )
        val roomPreview = DownloadedSong(
            id = 0L,
            name = "Preview title",
            artist = "Preview artist",
            album = "",
            filePath = "content://downloads/current.flac",
            fileSize = 99L,
            downloadTime = 100L,
            mediaUri = "content://downloads/current.flac",
            stableKey = "42|netease|"
        )

        val restored = mergeCatalogBackupWithPreviews(
            backupSongs = listOf(legacy),
            previewSongs = listOf(roomPreview)
        ).single()

        assertEquals(42L, restored.id)
        assertEquals("Legacy album", restored.album)
        assertEquals("legacy lyric", restored.originalLyric)
        assertEquals("content://downloads/current.flac", restored.filePath)
        assertEquals("netease", restored.sourceChannelId)
        assertEquals("42", restored.sourceAudioId)
    }

    @Test
    fun `empty full payload does not hide room previews`() {
        val preview = song().copy(filePath = "content://downloads/preview.flac")

        assertEquals(
            listOf(preview),
            mergeCatalogBackupWithPreviews(
                backupSongs = emptyList(),
                previewSongs = listOf(preview)
            )
        )
    }

    @Test
    fun `confirmed empty marker only applies to the same storage root`() {
        assertTrue(matchesConfirmedEmptyCatalogMarker(" root-a\n", "root-a"))
        assertFalse(matchesConfirmedEmptyCatalogMarker("root-b", "root-a"))
        assertFalse(matchesConfirmedEmptyCatalogMarker(null, "root-a"))
    }

    @Test
    fun `preview without stable key is consumed by its exact locator`() {
        val backup = song().copy(
            stableKey = null,
            filePath = "content://old-tree/audio/song.flac"
        )
        val preview = song().copy(
            stableKey = null,
            filePath = "content://new-tree/audio/song.flac",
            mediaUri = "content://old-tree/audio/song.flac"
        )

        val merged = mergeCatalogBackupWithPreviews(
            backupSongs = listOf(backup),
            previewSongs = listOf(preview)
        )

        assertEquals(1, merged.size)
        assertEquals("content://new-tree/audio/song.flac", merged.single().filePath)
    }

    @Test
    fun `duplicate preview rows are not appended twice`() {
        val preview = song().copy(filePath = "content://downloads/song.flac")

        val merged = mergeCatalogBackupWithPreviews(
            backupSongs = listOf(preview.copy(filePath = "content://old/song.flac")),
            previewSongs = listOf(preview, preview.copy(name = "duplicate row"))
        )

        assertEquals(1, merged.size)
        assertEquals("content://downloads/song.flac", merged.single().filePath)
    }

    @Test
    fun `large catalog merge keeps every unmatched preview once`() {
        val backups = (0 until 1_000).map { index ->
            song().copy(
                id = index.toLong(),
                stableKey = "stable-$index",
                filePath = "content://old/$index.flac"
            )
        }
        val previews = (0 until 1_000).map { index ->
            song().copy(
                id = index.toLong(),
                stableKey = "stable-$index",
                filePath = "content://new/$index.flac"
            )
        } + song().copy(
            id = 2_000L,
            stableKey = "stable-extra",
            filePath = "content://new/extra.flac"
        )

        val merged = mergeCatalogBackupWithPreviews(backups, previews)

        assertEquals(1_001, merged.size)
        assertEquals("content://new/999.flac", merged[999].filePath)
        assertEquals("content://new/extra.flac", merged.last().filePath)
    }

    @Test
    fun `failed backup write does not replace an existing payload`() {
        val existing = temporaryFolder.newFile("backup.json")
        existing.writeText("old-payload")
        val invalidSongs = object : AbstractList<DownloadedSong>() {
            override val size = 2

            override fun get(index: Int): DownloadedSong {
                check(index == 0) { "simulated failure after the first song" }
                return song()
            }
        }

        assertFalse(writeManagedCatalogBackupFile(existing, "root", invalidSongs))
        assertEquals("old-payload", existing.readText())
        assertEquals(listOf(existing.name), temporaryFolder.root.list()?.toList())
    }

    @Test
    fun `pending changes complete the last full backup`() {
        val backup = temporaryFolder.newFile("catalog.json.managed-v1.json")
        val old = song().copy(downloadTime = 1L, originalLyric = "old lyric")
        assertTrue(writeManagedCatalogBackupFile(backup, "root", listOf(old)))
        val untouchedBytes = backup.readText()
        val added = song().copy(
            id = 2L,
            stableKey = "2|local|",
            filePath = "content://audio/2",
            downloadTime = 9L,
            originalLyric = "added lyric"
        )

        assertTrue(appendPendingCatalogBackup(backup, "root", listOf(old.copy(name = "first edit"))))
        assertTrue(appendPendingCatalogBackup(backup, "root", listOf(added)))
        assertTrue(appendPendingCatalogBackup(backup, "root", listOf(old.copy(name = "second edit"))))

        val restored = checkNotNull(readManagedCatalogBackupWithPending(backup, "root"))
        assertEquals(listOf(added, old.copy(name = "second edit")), restored)
        assertEquals(untouchedBytes, backup.readText())
        assertNull(readManagedCatalogBackupWithPending(backup, "other-root"))
    }

    @Test
    fun `pending changes left behind never override a newer full backup`() {
        val backup = temporaryFolder.newFile("catalog.json.managed-v1.json")
        assertTrue(writeManagedCatalogBackupFile(backup, "root", listOf(song())))
        assertTrue(appendPendingCatalogBackup(backup, "root", listOf(song().copy(name = "stale"))))
        assertEquals("stale", readManagedCatalogBackupWithPending(backup, "root")?.single()?.name)

        val newest = song().copy(name = "name edited after the pending file was written")
        assertTrue(writeManagedCatalogBackupFile(backup, "root", listOf(newest)))

        assertTrue(pendingCatalogBackupFile(backup).isFile)
        assertEquals(listOf(newest), readManagedCatalogBackupWithPending(backup, "root"))
    }

    @Test
    fun `a song deleted while the full backup cannot be written leaves the pending file too`() {
        val backup = temporaryFolder.newFile("catalog.json.managed-v1.json")
        val kept = song()
        val alsoPending = song().copy(id = 2L, stableKey = "2|local|", filePath = "content://audio/2", downloadTime = 5L)
        val deleted = song().copy(id = 3L, stableKey = "3|local|", filePath = "content://audio/3", downloadTime = 9L)
        assertTrue(writeManagedCatalogBackupFile(backup, "root", listOf(kept)))
        assertTrue(appendPendingCatalogBackup(backup, "root", listOf(alsoPending, deleted)))

        val edited = alsoPending.copy(name = "edited")
        assertFalse(replaceManagedCatalogBackup(backup, "root", failingFirstRead(edited, kept)))
        assertEquals(listOf(edited, kept), readManagedCatalogBackupWithPending(backup, "root"))

        assertFalse(replaceManagedCatalogBackup(backup, "root", failingFirstRead(kept)))
        assertFalse(pendingCatalogBackupFile(backup).exists())
        assertEquals(listOf(kept), readManagedCatalogBackupWithPending(backup, "root"))
    }

    @Test
    fun `an unreadable pending file asks for a full backup instead of being overwritten`() {
        val backup = temporaryFolder.newFile("catalog.json")
        assertTrue(writeManagedCatalogBackupFile(backup, "root", listOf(song())))
        val pending = pendingCatalogBackupFile(backup).apply { writeText("{ not json") }

        assertFalse(appendPendingCatalogBackup(backup, "root", listOf(song())))
        assertEquals("{ not json", pending.readText())
    }

    @Test
    fun `pending changes survive when the full backup itself cannot be read`() {
        val backup = temporaryFolder.newFile("catalog.json.managed-v1.json")
        assertTrue(writeManagedCatalogBackupFile(backup, "root", listOf(song())))
        val edited = song().copy(name = "edited", originalLyric = "full lyric")
        assertTrue(appendPendingCatalogBackup(backup, "root", listOf(edited)))
        val writtenAt = backup.lastModified()
        backup.writeBytes(ByteArray(backup.length().toInt()) { 'x'.code.toByte() })
        assertTrue(backup.setLastModified(writtenAt))
        val older = song().copy(id = 7L, stableKey = "7|local|", filePath = "content://audio/7", downloadTime = 0L)

        assertNull(readManagedCatalogBackupWithPending(backup, "root"))
        assertEquals(
            setOf(edited, older),
            mergePendingCatalogBackup(backup, "root", listOf(song(), older)).toSet()
        )
        assertEquals(listOf(edited), readPendingCatalogBackup(backup, "root"))
        assertTrue(readPendingCatalogBackup(File(temporaryFolder.root, "missing.json"), "root").isEmpty())
    }

    @Test
    fun `changes are never deferred without a full backup to complete`() {
        val backup = File(temporaryFolder.root, "catalog.json.managed-v1.json")

        assertFalse(appendPendingCatalogBackup(backup, "root", listOf(song())))
        assertFalse(pendingCatalogBackupFile(backup).exists())
    }

    @Test
    fun `full backups are deferred only after a successful write of the same root`() {
        var nowMs = 1_000L
        val pace = DownloadedSongCatalogBackupPace(minIntervalMs = 30_000L, nowMs = { nowMs })
        val songs = listOf(song())
        assertFalse(pace.shouldDefer("root"))
        assertNull(pace.pendingDelayMs())

        pace.onBackupWritten("root", written = true)
        nowMs += 10_000L
        assertTrue(pace.shouldDefer("root"))
        assertFalse(pace.shouldDefer("other-root"))
        pace.defer("root", songs)
        assertEquals(20_000L, pace.pendingDelayMs())

        nowMs += 25_000L
        assertFalse(pace.shouldDefer("root"))
        assertEquals(0L, pace.pendingDelayMs())
        assertEquals(songs, pace.takePending("root"))
        assertNull(pace.takePending("root"))

        pace.onBackupWritten("root", written = false)
        assertFalse(pace.shouldDefer("root"))
        pace.onBackupWritten("root", written = true)
        pace.defer("root", songs)
        pace.requireFullBackup()
        assertFalse(pace.shouldDefer("root"))
        assertEquals(0L, pace.pendingDelayMs())
        assertNull(pace.takePending("other-root"))
        assertNull(pace.pendingDelayMs())
    }

    /** 整份写到一半失败，之后恢复正常 */
    private fun failingFirstRead(vararg songs: DownloadedSong) = object : AbstractList<DownloadedSong>() {
        private var failed = false
        override val size = songs.size

        override fun get(index: Int): DownloadedSong {
            if (!failed) {
                failed = true
                error("simulated full disk")
            }
            return songs[index]
        }
    }

    private fun song(): DownloadedSong {
        return DownloadedSong(
            id = 1L,
            name = "song",
            artist = "artist",
            album = "album",
            filePath = "content://audio",
            fileSize = 1L,
            downloadTime = 2L,
            stableKey = "1|local|"
        )
    }
}
