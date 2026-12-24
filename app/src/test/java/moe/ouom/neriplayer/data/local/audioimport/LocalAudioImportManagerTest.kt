package moe.ouom.neriplayer.data.local.audioimport

import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import org.junit.Before

import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.emptyDownloadLibrarySnapshot

class LocalAudioImportManagerTest {
    @Before
    fun bindMediaHost() {
        LocalMediaHostAccess.bind(
            downloads = AndroidLocalMediaDownloads,
            covers = AndroidLocalMediaCovers,
            crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
        )
    }


    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `external import reports every item clipped by the safety limit`() {
        assertEquals(0, clippedExternalImportCount(distinctUriCount = 500))
        assertEquals(1, clippedExternalImportCount(distinctUriCount = 501))
        assertEquals(37, clippedExternalImportCount(distinctUriCount = 537))
    }

    @Test
    fun `large media store directory keeps audio priority within cache bound`() {
        val children = buildList {
            repeat(20) { index ->
                add(
                    QueriedFolderChild(
                        documentUri = mock(Uri::class.java),
                        displayName = "cover-$index.jpg",
                        mimeType = "image/jpeg",
                        isDirectory = false
                    )
                )
            }
            repeat(20) { index ->
                add(
                    QueriedFolderChild(
                        documentUri = mock(Uri::class.java),
                        displayName = "audio-$index.mp3",
                        mimeType = "audio/mpeg",
                        isDirectory = false
                    )
                )
            }
        }

        val bounded = boundMediaStoreSidecarChildrenForCache(
            children = children,
            maxEntries = 20
        )

        assertEquals(20, bounded.size)
        assertTrue(bounded.any { child -> child.displayName.endsWith(".mp3") })
        assertTrue(bounded.none { child -> child.displayName.endsWith(".txt") })
    }

    @Test
    fun `large scans defer expensive container metadata after bounded threshold`() {
        assertFalse(shouldDeferExpensiveScanMetadata(songCount = 256))
        assertTrue(shouldDeferExpensiveScanMetadata(songCount = 257))
        assertFalse(shouldDeferExpensiveScanMetadata(songCount = 0))
    }

    @Test
    fun `metadata sidecar lookup reuses provider numbered metadata`() {
        val audioName = "言って。 - Neri - 言って。 - netease.mp3"
        val numberedName = "$audioName.npmeta (2).json"
        val canonicalName = "$audioName.npmeta.json"

        assertEquals(
            "content://downloads/numbered",
            selectMetadataSidecarReference(
                referencesByName = mapOf(
                    numberedName.lowercase() to "content://downloads/numbered"
                ),
                audioName = audioName
            )
        )
        assertEquals(
            "content://downloads/canonical",
            selectMetadataSidecarReference(
                referencesByName = mapOf(
                    numberedName.lowercase() to "content://downloads/numbered",
                    canonicalName.lowercase() to "content://downloads/canonical"
                ),
                audioName = audioName
            )
        )
    }

    @Test
    fun `stale SAF cover prefers rebound managed reference`() {
        assertEquals(
            "content://new-root/Covers/demo.jpg",
            selectHydratedLocalCoverReference(
                sidecarCover = "content://old-root/Covers/demo.jpg",
                existingCover = "content://old-root/Covers/demo.jpg",
                reboundCover = "content://new-root/Covers/demo.jpg",
                metadataFallbackCover = "https://image.example/demo.jpg"
            )
        )
    }

    @Test
    fun `stale SAF cover keeps a newly scanned sibling cover`() {
        assertEquals(
            "content://new-root/Covers/demo.jpg",
            selectHydratedLocalCoverReference(
                sidecarCover = "content://old-root/Covers/demo.jpg",
                existingCover = "content://new-root/Covers/demo.jpg",
                reboundCover = null,
                metadataFallbackCover = "https://image.example/demo.jpg"
            )
        )
    }

    @Test
    fun `stale SAF cover falls back to metadata URL when no local reference exists`() {
        assertEquals(
            "https://image.example/demo.jpg",
            selectHydratedLocalCoverReference(
                sidecarCover = "content://old-root/Covers/demo.jpg",
                existingCover = "content://old-root/Covers/demo.jpg",
                reboundCover = null,
                metadataFallbackCover = "https://image.example/demo.jpg"
            )
        )
    }

    @Test
    fun `non SAF sidecar cover remains authoritative`() {
        assertEquals(
            "/music/Covers/demo.jpg",
            selectHydratedLocalCoverReference(
                sidecarCover = "/music/Covers/demo.jpg",
                existingCover = null,
                reboundCover = null,
                metadataFallbackCover = "https://image.example/demo.jpg"
            )
        )
    }

    @Test
    fun `valid sidecar cover is not replaced by remote existing cover`() {
        assertEquals(
            "/music/Covers/demo.jpg",
            selectHydratedLocalCoverReference(
                sidecarCover = "/music/Covers/demo.jpg",
                existingCover = "https://image.example/old-demo.jpg",
                reboundCover = null,
                metadataFallbackCover = "https://image.example/demo.jpg"
            )
        )
    }

    @Test
    fun `stale quick SAF cover does not hide detailed cover`() {
        assertEquals(
            "file:///data/local_audio_covers/demo.jpg",
            selectMergedImportedCoverReference(
                quickCover = "content://old-tree/Covers/demo.jpg",
                detailedCover = "file:///data/local_audio_covers/demo.jpg"
            )
        )
    }

    @Test
    fun `shared album thumbnail cannot hide detailed song cover during merge`() {
        assertEquals(
            "file:///data/local_audio_covers/demo.jpg",
            selectMergedImportedCoverReference(
                quickCover = "content://media/external/audio/albumart/42",
                detailedCover = "file:///data/local_audio_covers/demo.jpg"
            )
        )
    }

    @Test
    fun `hydration clears explicitly invalid cover references after fallback exhaustion`() {
        val context = mock(Context::class.java)
        val audioFile = tempFolder.newFile("song.mp3").apply { writeText("audio") }
        val invalidCover = tempFolder.newFile("cover.jpg").apply { writeText("not an image") }
        val song = SongItem(
            id = 7L,
            name = "Song",
            artist = "Artist",
            album = "Local Files",
            albumId = 0L,
            durationMs = 1_000L,
            coverUrl = invalidCover.toURI().toString(),
            originalCoverUrl = invalidCover.toURI().toString(),
            localFilePath = audioFile.absolutePath,
            localFileName = audioFile.name,
            channelId = "local"
        )

        val hydrated = LocalAudioImportManager.hydrateLocalSongCoverMetadata(
            context = context,
            song = song
        )

        assertNull(hydrated.coverUrl)
        assertNull(hydrated.originalCoverUrl)
    }

    @Test
    fun `media store scan keeps SAF only files`() {
        val indexed = songForFolderMerge(
            id = 1L,
            name = "indexed",
            reference = "content://media/audio/1",
            fileName = "indexed.mp3"
        )
        val indexedFromSaf = indexed.copy(
            id = 2L,
            mediaUri = "content://documents/indexed",
            audioId = "2"
        )
        val safOnly = songForFolderMerge(
            id = 3L,
            name = "new-copy",
            reference = "content://documents/new-copy",
            fileName = "new-copy.mp3"
        )

        val merged = mergeFolderScanResults(
            mediaStoreResult = LocalAudioImportResult(listOf(indexed), 0),
            safResult = LocalAudioImportResult(listOf(indexedFromSaf, safOnly), 0)
        )

        assertEquals(2, merged.songs.size)
        assertTrue(merged.songs.any { it.name == "indexed" })
        assertTrue(merged.songs.any { it.name == "new-copy" })
    }

    @Test
    fun `large folder scans keep media store tags when files are named title first`() {
        fun scanned(reference: String, title: String?, artist: String?, album: String?) =
            LocalAudioImportManager.buildQuickImportedSong(
                seed = QuickImportedSongSeed(
                    sourceRef = reference,
                    displayName = "倒数 - G.E.M.邓紫棋.flac",
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = 229_000L
                ),
                unknownArtistLabel = "未知艺术家"
            )
        val indexed = scanned("content://media/external/audio/media/134", "倒数", "G.E.M.邓紫棋", "另一个童话")
        val fromFolder = scanned("content://documents/134", title = null, artist = null, album = null)

        // 只有文件名时按「歌手 - 歌名」拆分，这种命名会拆反
        assertEquals("G.E.M.邓紫棋", fromFolder.name)
        val merged = mergeFolderScanResults(
            mediaStoreResult = LocalAudioImportResult(listOf(indexed), 0, metadataDeferred = true),
            safResult = LocalAudioImportResult(listOf(fromFolder), 0, metadataDeferred = true)
        ).songs.single()

        assertEquals("倒数", merged.name)
        assertEquals("G.E.M.邓紫棋", merged.artist)
        assertEquals("另一个童话", merged.album)
    }

    @Test
    fun `media store rows require a resolved or readable source`() {
        assertTrue(
            shouldKeepMediaStoreAudioRow(
                hasResolvedFile = true,
                hasProviderAudioReference = false,
                hasReadableMediaStoreReference = false
            )
        )
        assertTrue(
            shouldKeepMediaStoreAudioRow(
                hasResolvedFile = false,
                hasProviderAudioReference = true,
                hasReadableMediaStoreReference = false
            )
        )
        assertTrue(
            shouldKeepMediaStoreAudioRow(
                hasResolvedFile = false,
                hasProviderAudioReference = false,
                hasReadableMediaStoreReference = true
            )
        )
        assertFalse(
            shouldKeepMediaStoreAudioRow(
                hasResolvedFile = false,
                hasProviderAudioReference = false,
                hasReadableMediaStoreReference = false
            )
        )
        assertFalse(
            shouldKeepMediaStoreAudioRow(
                hasResolvedFile = false,
                hasProviderAudioReference = false,
                hasReadableMediaStoreReference = false
            )
        )
    }

    @Test
    fun `large media store scans bound expensive readability probes`() {
        assertTrue(
            shouldProbeMediaStoreContentReference(
                rowOrdinal = 1,
                hasResolvedFile = false,
                probeLimit = 256
            )
        )
        assertFalse(
            shouldProbeMediaStoreContentReference(
                rowOrdinal = 257,
                hasResolvedFile = false,
                probeLimit = 256
            )
        )
        assertTrue(
            shouldProbeMediaStoreContentReference(
                rowOrdinal = 10_000,
                hasResolvedFile = true,
                probeLimit = 256
            )
        )
        assertTrue(
            hasUsableMediaStoreContentReference(
                rowOrdinal = 257,
                hasResolvedFile = false,
                probeSucceeded = false,
                probeLimit = 256
            )
        )
        assertFalse(
            hasUsableMediaStoreContentReference(
                rowOrdinal = 256,
                hasResolvedFile = false,
                probeSucceeded = false,
                probeLimit = 256
            )
        )
    }

    @Test
    fun `managed candidates require strict finalization evidence before publication`() {
        val completedAudio = managedAudioEntry(name = "managed.mp3")

        fun gate(
            metadata: DownloadedAudioMetadata?,
            rootEntriesComplete: Boolean = true,
            audio: StoredEntry = completedAudio
        ): ManagedDownloadCandidatePublicationGate {
            val snapshot = emptyDownloadLibrarySnapshot().copy(
                audioEntries = listOf(audio),
                metadataEntriesByAudioName = mapOf(
                    audio.name to managedAudioEntry(name = "${audio.name}.npmeta.json")
                ),
                metadataByAudioName = metadata?.let { value -> mapOf(audio.name to value) }.orEmpty(),
                rootEntriesComplete = rootEntriesComplete
            )
            return ManagedDownloadCandidatePublicationGate(
                snapshot = snapshot,
                treeDocumentId = "primary:neriplayer-download"
            )
        }

        fun publication(
            metadata: DownloadedAudioMetadata?,
            rootEntriesComplete: Boolean = true,
            audio: StoredEntry = completedAudio
        ): ManagedDownloadCandidatePublication {
            return gate(metadata, rootEntriesComplete, audio).evaluateRelativePath(
                relativePath = "neriplayer-download/",
                displayName = audio.name,
                candidateReferences = listOf(audio.reference)
            )
        }

        assertEquals(
            ManagedDownloadCandidatePublication.FINALIZED,
            publication(
                DownloadedAudioMetadata(
                    downloadFinalized = true,
                    metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED
                )
            )
        )
        assertEquals(
            ManagedDownloadCandidatePublication.FINALIZED,
            publication(
                DownloadedAudioMetadata(
                    downloadFinalized = true,
                    metadataEmbeddingState = DownloadedAudioEmbeddingState.USER_DISABLED
                )
            )
        )
        assertEquals(ManagedDownloadCandidatePublication.WITHHELD, publication(null))
        assertEquals(
            ManagedDownloadCandidatePublication.WITHHELD,
            publication(
                DownloadedAudioMetadata(
                    downloadFinalized = false,
                    metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED
                )
            )
        )
        assertEquals(
            ManagedDownloadCandidatePublication.WITHHELD,
            publication(
                DownloadedAudioMetadata(
                    downloadFinalized = true,
                    metadataEmbeddingState = DownloadedAudioEmbeddingState.LEGACY_UNVERIFIED
                )
            )
        )
        assertEquals(
            ManagedDownloadCandidatePublication.FINALIZED,
            publication(
                DownloadedAudioMetadata(
                    downloadFinalized = true,
                    metadataEmbeddingState = DownloadedAudioEmbeddingState.UNSUPPORTED_CONTAINER
                )
            )
        )
        assertEquals(
            ManagedDownloadCandidatePublication.WITHHELD,
            publication(
                DownloadedAudioMetadata(
                    downloadFinalized = false,
                    metadataEmbeddingState = DownloadedAudioEmbeddingState.UNSUPPORTED_CONTAINER
                )
            )
        )
        assertEquals(
            ManagedDownloadCandidatePublication.WITHHELD,
            publication(
                metadata = DownloadedAudioMetadata(
                    downloadFinalized = true,
                    metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED
                ),
                rootEntriesComplete = false
            )
        )

        val pendingAudio = managedAudioEntry(
            name = "managed.mp3.npdl_pending.001.pending"
        )
        assertEquals(
            ManagedDownloadCandidatePublication.WITHHELD,
            publication(
                metadata = DownloadedAudioMetadata(
                    downloadFinalized = true,
                    metadataEmbeddingState = DownloadedAudioEmbeddingState.EMBEDDED_VERIFIED
                ),
                audio = pendingAudio
            )
        )
        assertEquals(
            ManagedDownloadCandidatePublication.NON_MANAGED,
            gate(metadata = null).evaluateRelativePath(
                relativePath = "neriplayer-download/",
                displayName = "ordinary-local-song.mp3"
            )
        )
        assertEquals(
            ManagedDownloadCandidatePublication.NON_MANAGED,
            gate(metadata = null).evaluateRelativePath(
                relativePath = "Music/Albums/",
                displayName = completedAudio.name
            )
        )
    }

    @Test
    fun `standalone FLAC files inside download folder do not require download sidecars`() {
        val audioEntries = listOf(
            managedAudioEntry("netease - 鹿乃 - 夜明けと蛍 (1).flac"),
            managedAudioEntry("netease - Yael Naim - New Soul.flac")
        )
        val snapshot = emptyDownloadLibrarySnapshot().copy(
            audioEntries = audioEntries
        )
        val gate = ManagedDownloadCandidatePublicationGate(
            snapshot = snapshot,
            treeDocumentId = "primary:neriplayer-download"
        )

        audioEntries.forEach { audio ->
            assertEquals(
                ManagedDownloadCandidatePublication.NON_MANAGED,
                gate.evaluate(
                    isInsideManagedRoot = true,
                    displayName = audio.name,
                    candidateReferences = listOf(audio.reference)
                )
            )
            assertEquals(
                ManagedDownloadCandidatePublication.NON_MANAGED,
                gate.evaluateRelativePath("neriplayer-download/", audio.name)
            )
        }
    }

    @Test
    fun `standalone audio discovered after a complete snapshot remains scannable`() {
        val gate = ManagedDownloadCandidatePublicationGate(
            snapshot = emptyDownloadLibrarySnapshot(),
            treeDocumentId = "primary:neriplayer-download"
        )

        assertEquals(
            ManagedDownloadCandidatePublication.NON_MANAGED,
            gate.evaluateRelativePath(
                relativePath = "neriplayer-download/",
                displayName = "newly copied.flac"
            )
        )
    }

    @Test
    fun `missing or incomplete snapshot cannot prove managed sidecars are absent`() {
        listOf(
            null,
            emptyDownloadLibrarySnapshot().copy(rootEntriesComplete = false)
        ).forEach { snapshot ->
            val gate = ManagedDownloadCandidatePublicationGate(
                snapshot = snapshot,
                treeDocumentId = "primary:neriplayer-download"
            )
            assertEquals(
                ManagedDownloadCandidatePublication.WITHHELD,
                gate.evaluateRelativePath("neriplayer-download/", "unknown.flac")
            )
        }
    }

    @Test
    fun `pending audio without sidecars cannot be published as standalone audio`() {
        val pending = managedAudioEntry("song.flac.npdl_pending.001.pending")
        val snapshot = emptyDownloadLibrarySnapshot().copy(
            pendingAudioEntries = listOf(pending)
        )
        val gate = ManagedDownloadCandidatePublicationGate(
            snapshot = snapshot,
            treeDocumentId = "primary:neriplayer-download"
        )

        assertEquals(
            ManagedDownloadCandidatePublication.WITHHELD,
            gate.evaluateRelativePath("neriplayer-download/", pending.name)
        )
        assertEquals(
            ManagedDownloadCandidatePublication.WITHHELD,
            gate.evaluateRelativePath("neriplayer-download/", pending.logicalName)
        )
    }

    @Test
    fun `unreadable or pending metadata cannot be mistaken for an absent sidecar`() {
        val audio = managedAudioEntry("Song.FLAC")
        val emptySnapshot = emptyDownloadLibrarySnapshot().copy(
            audioEntries = listOf(audio)
        )
        listOf(
            emptySnapshot.copy(
                metadataEntriesByAudioName = mapOf(
                    "song.flac" to managedAudioEntry("song.flac.npmeta (1).json")
                )
            ),
            emptySnapshot.copy(
                pendingMetadataByAudioName = mapOf(
                    "song.flac" to DownloadedAudioMetadata(
                        downloadFinalized = false
                    )
                )
            )
        ).forEach { snapshot ->
            val gate = ManagedDownloadCandidatePublicationGate(
                snapshot = snapshot,
                treeDocumentId = "primary:neriplayer-download"
            )
            assertEquals(
                ManagedDownloadCandidatePublication.WITHHELD,
                gate.evaluateRelativePath("neriplayer-download/", audio.name)
            )
        }
    }

    @Test
    fun `media store rows stay inside the selected folder scope`() {
        assertTrue(
            LocalAudioImportManager.isMediaStoreRowInFolderScope(
                rowRelativePath = "Music/Albums/",
                selectedRelativePath = "Music/"
            )
        )
        assertFalse(
            LocalAudioImportManager.isMediaStoreRowInFolderScope(
                rowRelativePath = "Music2/Albums/",
                selectedRelativePath = "Music/"
            )
        )
        assertFalse(
            LocalAudioImportManager.isMediaStoreRowInFolderScope(
                rowRelativePath = null,
                selectedRelativePath = "Music/"
            )
        )
        assertTrue(
            LocalAudioImportManager.isMediaStoreRowInFolderScope(
                rowRelativePath = null,
                selectedRelativePath = ""
            )
        )
        assertFalse(
            LocalAudioImportManager.isMediaStoreRowInFolderScope(
                rowRelativePath = "Music/",
                selectedRelativePath = ""
            )
        )
    }

    @Test
    fun `scan traversal does not fall back after cancellation`() {
        assertFalse(
            shouldFallbackToDocumentFileAfterTraversalFailure(
                CancellationException("scan cancelled")
            )
        )
        assertTrue(
            shouldFallbackToDocumentFileAfterTraversalFailure(
                IllegalStateException("provider failed")
            )
        )
    }

    @Test
    fun `global media store rows skip sidecar identity hydration when metadata is complete`() {
        val song = SongItem(
            id = 1L,
            name = "Display Song",
            artist = "Artist",
            album = "Album",
            albumId = 0L,
            durationMs = 180_000L,
            coverUrl = null,
            mediaUri = "content://media/external/audio/media/1",
            localFileName = "song.mp3",
            localFilePath = "/storage/emulated/0/neriplayer-download/song.mp3"
        )

        assertFalse(LocalAudioImportManager.needsLocalIdentityMetadataProbe(song))
        assertFalse(shouldHydrateLocalSongFastIdentity(song, metadataReference = null))
        assertTrue(
            shouldHydrateLocalSongFastIdentity(
                song = song.copy(artist = "<unknown>"),
                metadataReference = null
            )
        )
        assertTrue(
            shouldHydrateLocalSongFastIdentity(
                song = song,
                metadataReference = "content://downloads/song.mp3.npmeta.json"
            )
        )
        assertFalse(
            shouldHydrateLocalSongFastIdentity(
                song = song,
                metadataReference = "content://media/external_primary/file/61458"
            )
        )
    }

    @Test
    fun `metadata result helper rethrows cancellation and logs ordinary failures`() {
        val cancellation = CancellationException("metadata cancelled")
        assertThrows(CancellationException::class.java) {
            Result.failure<SongItem>(cancellation).getOrRethrowCancellation { }
        }

        val failures = mutableListOf<Throwable>()
        val recovered = Result.failure<SongItem>(IllegalStateException("metadata failed"))
            .getOrRethrowCancellation(failures::add)

        assertNull(recovered)
        assertEquals(1, failures.size)
    }

    @Test
    fun `device scan propagates cancellation from progress callback`() {
        val context = mock(Context::class.java)
        val resolver = mock(ContentResolver::class.java)
        val cursor = mock(Cursor::class.java)
        val cancellation = CancellationException("scan cancelled")

        `when`(context.contentResolver).thenReturn(resolver)
        `when`(cursor.count).thenReturn(0)
        `when`(cursor.moveToNext()).thenReturn(false)
        doReturn(cursor).`when`(resolver).query(any(), any(), any(), any(), any())

        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking {
                LocalAudioImportManager.scanDeviceSongs(context) {
                    throw cancellation
                }
            }
        }

        assertEquals(cancellation.message, thrown.message)
    }

    @Test
    fun `copyNearbySidecars keeps track specific cover ahead of generic folder art`() {
        val sourceDir = tempFolder.newFolder("source-track-cover")
        val sourceAudio = File(sourceDir, "song.flac").apply { writeText("audio") }
        File(sourceDir, "song.png").writeText("track-cover")
        File(sourceDir, "cover.jpg").writeText("generic-cover")

        val targetDir = tempFolder.newFolder("imports-track-cover")
        val targetAudio = File(targetDir, "imported_song.flac").apply { writeText("audio") }

        LocalAudioImportManager.copyNearbySidecars(sourceAudio, targetAudio)

        val copiedTrackCover = File(targetDir, "imported_song.png")
        val copiedGenericCover = File(File(targetDir, "Covers"), "imported_song.jpg")
        val resolvedCover = LocalMediaSupport.findNearbyCover(targetAudio)

        assertTrue(copiedTrackCover.exists())
        assertTrue(copiedGenericCover.exists())
        assertNotNull(resolvedCover)
        assertEquals(copiedTrackCover.canonicalPath, resolvedCover?.canonicalPath)
    }

    @Test
    fun `copyNearbySidecars stores generic folder art in Covers fallback path`() {
        val sourceDir = tempFolder.newFolder("source-generic-cover")
        val sourceAudio = File(sourceDir, "song.flac").apply { writeText("audio") }
        File(sourceDir, "folder.jpg").writeText("generic-cover")

        val targetDir = tempFolder.newFolder("imports-generic-cover")
        val targetAudio = File(targetDir, "imported_song.flac").apply { writeText("audio") }

        LocalAudioImportManager.copyNearbySidecars(sourceAudio, targetAudio)

        val unexpectedSiblingCover = File(targetDir, "imported_song.jpg")
        val copiedGenericCover = File(File(targetDir, "Covers"), "imported_song.jpg")
        val resolvedCover = LocalMediaSupport.findNearbyCover(targetAudio)

        assertFalse(unexpectedSiblingCover.exists())
        assertTrue(copiedGenericCover.exists())
        assertEquals(copiedGenericCover.canonicalPath, resolvedCover?.canonicalPath)
    }

    @Test
    fun `external audio replacement preserves an existing recoverable backup`() {
        val context = mock(Context::class.java)
        val resolver = mock(ContentResolver::class.java)
        val uri = mock(Uri::class.java)
        val uriString = "content://downloads/audio/1"
        `when`(uri.toString()).thenReturn(uriString)
        val target = tempFolder.newFile("song.mp3").apply { writeText("stale") }
        val uriKey = MessageDigest.getInstance("SHA-256")
            .digest(uriString.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val backup = File(
            target.parentFile,
            ".${target.name}.${uriKey.take(8)}.backup"
        ).apply { writeText("recoverable") }

        `when`(context.contentResolver).thenReturn(resolver)
        doReturn(ByteArrayInputStream("fresh".toByteArray()))
            .`when`(resolver)
            .openInputStream(uri)

        copyExternalAudioToTarget(context, uri, target, 5L)

        assertEquals("fresh", target.readText())
        assertEquals("recoverable", backup.readText())
    }

    @Test
    fun `external audio cache requires the exact provider size`() {
        val target = tempFolder.newFile("sized-import.mp3").apply {
            writeBytes(ByteArray(100))
        }

        assertFalse(shouldCopyExternalAudio(target, 100L))
        assertTrue(shouldCopyExternalAudio(target, 99L))
        assertTrue(shouldCopyExternalAudio(target, 101L))
        assertFalse(shouldCopyExternalAudio(target, null))
    }

    @Test
    fun `external audio copy rejects tolerated short or empty streams`() {
        assertTrue(isExternalAudioCopySizeComplete(100L, 100L))
        assertFalse(isExternalAudioCopySizeComplete(100L, 99L))
        assertFalse(isExternalAudioCopySizeComplete(100L, 0L))
        assertTrue(isExternalAudioCopySizeComplete(null, 100L))
        assertFalse(isExternalAudioCopySizeComplete(null, 0L))
    }

    @Test
    fun `buildNearbySidecarCopyPlans keeps source Covers artwork as track specific target`() {
        val sourceDir = tempFolder.newFolder("source-cover-dir")
        val sourceAudio = File(sourceDir, "song.flac").apply { writeText("audio") }
        File(File(sourceDir, "Covers").apply { mkdirs() }, "song.jpg").writeText("track-cover")
        File(sourceDir, "cover.png").writeText("generic-cover")

        val targetDir = tempFolder.newFolder("imports-cover-dir")
        val targetAudio = File(targetDir, "imported_song.flac").apply { writeText("audio") }

        val plans = buildNearbySidecarCopyPlans(
            sourceFile = sourceAudio,
            targetFile = targetAudio,
            lyricExtensions = listOf("lrc", "txt"),
            imageExtensions = listOf("jpg", "jpeg", "png", "webp"),
            coverNames = listOf("cover", "folder", "front")
        )

        assertTrue(
            plans.any { plan ->
                plan.source.name == "song.jpg" &&
                    plan.target.canonicalPath == File(targetDir, "imported_song.jpg").canonicalPath
            }
        )
        assertTrue(
            plans.any { plan ->
                plan.source.name == "cover.png" &&
                    plan.target.canonicalPath == File(File(targetDir, "Covers"), "imported_song.png").canonicalPath
            }
        )
    }

    @Test
    fun `copyNearbySidecars preserves translated lyric sidecar`() {
        val sourceDir = tempFolder.newFolder("source-translated-lyrics")
        val sourceAudio = File(sourceDir, "song.flac").apply { writeText("audio") }
        File(sourceDir, "song_trans.lrc").writeText("translated")

        val targetDir = tempFolder.newFolder("imports-translated-lyrics")
        val targetAudio = File(targetDir, "imported_song.flac").apply { writeText("audio") }

        LocalAudioImportManager.copyNearbySidecars(sourceAudio, targetAudio)

        val copiedTranslated = File(targetDir, "imported_song_trans.lrc")
        assertTrue(copiedTranslated.exists())
        assertEquals("translated", copiedTranslated.readText())
    }

    @Test
    fun `copyNearbySidecars preserves translated lrc txt suffix`() {
        val sourceDir = tempFolder.newFolder("source-translated-lrc-txt")
        val sourceAudio = File(sourceDir, "song.flac").apply { writeText("audio") }
        File(sourceDir, "song_trans.lrc.txt").writeText("translated")

        val targetDir = tempFolder.newFolder("imports-translated-lrc-txt")
        val targetAudio = File(targetDir, "imported_song.flac").apply { writeText("audio") }

        LocalAudioImportManager.copyNearbySidecars(sourceAudio, targetAudio)

        val copiedTranslated = File(targetDir, "imported_song_trans.lrc.txt")
        assertTrue(copiedTranslated.exists())
        assertEquals("translated", copiedTranslated.readText())
    }

    @Test
    fun `copyNearbySidecars preserves romanized lyric sidecar`() {
        val sourceDir = tempFolder.newFolder("source-romanized-lyrics")
        val sourceAudio = File(sourceDir, "song.flac").apply { writeText("audio") }
        File(File(sourceDir, "Lyrics").apply { mkdirs() }, "song_roma.lrc")
            .writeText("romanized")

        val targetDir = tempFolder.newFolder("imports-romanized-lyrics")
        val targetAudio = File(targetDir, "imported_song.flac").apply { writeText("audio") }

        LocalAudioImportManager.copyNearbySidecars(sourceAudio, targetAudio)

        val copiedRomanized = File(targetDir, "imported_song_roma.lrc")
        assertTrue(copiedRomanized.exists())
        assertEquals("romanized", copiedRomanized.readText())
    }

    @Test
    fun `copyNearbySidecars preserves Lyrics directory lyric selection priority`() {
        val sourceDir = tempFolder.newFolder("source-lyrics-priority")
        val sourceAudio = File(sourceDir, "song.flac").apply { writeText("audio") }
        File(sourceDir, "song.txt").writeText("source original")
        File(sourceDir, "song_trans.txt").writeText("source translation")
        val lyricsDir = File(sourceDir, "Lyrics").apply { mkdirs() }
        File(lyricsDir, "song.lrc").writeText("nested original")
        File(lyricsDir, "song_trans.lrc").writeText("nested translation")

        val targetDir = tempFolder.newFolder("imports-lyrics-priority")
        val targetAudio = File(targetDir, "imported_song.flac").apply { writeText("audio") }

        LocalAudioImportManager.copyNearbySidecars(sourceAudio, targetAudio)

        assertEquals("nested original", File(targetDir, "imported_song.lrc").readText())
        assertFalse(File(targetDir, "imported_song.txt").exists())
        assertEquals(
            "nested translation",
            File(targetDir, "imported_song_trans.lrc").readText()
        )
        assertFalse(File(targetDir, "imported_song_trans.txt").exists())
    }

    @Test
    fun `buildQuickImportedSong falls back to file name and local placeholder metadata`() {
        val importedFile = tempFolder.newFile("001_demo_track.flac")

        val song = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = importedFile.absolutePath,
                displayName = importedFile.name,
                title = "content://provider/audio/42",
                artist = "",
                album = "",
                durationMs = null,
                localFile = importedFile
            ),
            unknownArtistLabel = "Unknown Artist"
        )

        assertEquals("001_demo_track", song.name)
        assertEquals("Unknown Artist", song.artist)
        assertEquals(LocalSongSupport.LOCAL_ALBUM_IDENTITY, song.album)
        assertEquals(0L, song.durationMs)
        assertEquals(importedFile.absolutePath, song.mediaUri)
        assertEquals(importedFile.absolutePath, song.localFilePath)
    }

    @Test
    fun `buildQuickImportedSong prefers reliable filesystem creation time`() {
        val importedFile = tempFolder.newFile("scanned-order.flac")
        val sourceTime = 1_725_000_000_000L
        assertTrue(importedFile.setLastModified(sourceTime))

        val song = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = importedFile.absolutePath,
                displayName = importedFile.name,
                title = null,
                artist = null,
                album = null,
                durationMs = null,
                localFile = importedFile
            ),
            unknownArtistLabel = "Unknown Artist"
        )

        assertEquals(
            resolveFilesystemCreationTime(importedFile) ?: sourceTime,
            song.addedAt
        )
        assertEquals(sourceTime, song.sourceModifiedAtMs)
    }

    @Test
    fun `source modification ordering takes precedence over creation and survives changed uris`() {
        val first = SongItem(1L, "first", "artist", "local", 0L, 1000L, null).copy(
            logicalCreatedAtMs = 900L, createdAtConfidence = "EXACT",
            sourceModifiedAtMs = 100L, mediaUri = "content://new/a"
        )
        val second = first.copy(id = 2L, logicalCreatedAtMs = 200L, sourceModifiedAtMs = 300L)
        val third = first.copy(id = 3L, sourceModifiedAtMs = 300L, mediaUri = "content://new/z")

        assertEquals(
            listOf(second, third, first),
            listOf(first, second, third).sortedWith(localSongSourceModificationComparator())
        )
    }

    @Test
    fun `equal modification times use preserved identity despite reversed provider order`() {
        val first = SongItem(1L, "first", "artist", "local", 0L, 1000L, null).copy(
            sourceModifiedAtMs = 500L, sourceStableKey = "100|netease|", mediaUri = "content://old/z"
        )
        val second = first.copy(id = 2L, sourceStableKey = "200|netease|", mediaUri = "content://old/a")
        val migratedFirst = first.copy(mediaUri = "content://new/z")
        val migratedSecond = second.copy(mediaUri = "content://new/a")
        assertEquals(listOf(first, second),
            listOf(second, first).sortedWith(localSongSourceModificationComparator()))
        assertEquals(listOf(migratedFirst, migratedSecond),
            listOf(migratedSecond, migratedFirst).sortedWith(localSongSourceModificationComparator()))
    }

    @Test
    fun `legacy SAF modification evidence sorts without promoting it to creation evidence`() {
        val first = SongItem(1L, "first", "artist", "local", 0L, 1000L, null).copy(
            addedAt = 100L, createdAtSource = "SAF_LAST_MODIFIED", createdAtConfidence = "INFERRED"
        )
        val second = first.copy(id = 2L, addedAt = 300L)
        assertEquals(
            listOf(second, first),
            listOf(first, second).sortedWith(localSongSourceModificationComparator())
        )
        assertFalse(hasStableSongCreationEvidence(second))
    }

    @Test
    fun `media store timestamps reject invalid and future seconds`() {
        assertEquals(0L, resolveMediaStoreSourceAddedAt(-1L, 0L))
        assertEquals(0L, resolveMediaStoreSourceAddedAt(Long.MAX_VALUE, null))
        assertEquals(
            1_700_000_000_000L,
            resolveMediaStoreSourceAddedAt(1_700_000_000L, null)
        )
    }

    @Test
    fun `filesystem creation observation keeps equal timestamp with lower confidence`() {
        assertEquals(
            "INFERRED",
            resolveFilesystemCreationConfidence(
                creationTimeMs = 100L,
                lastModifiedTimeMs = 100L
            )
        )
        assertEquals(
            "EXACT",
            resolveFilesystemCreationConfidence(
                creationTimeMs = 100L,
                lastModifiedTimeMs = 101L
            )
        )
    }

    @Test
    fun `modification time is never promoted to creation time during a scan`() {
        val base = SongItem(1L, "first", "artist", "local", 0L, 1000L, null).copy(
            addedAt = 900L, logicalCreatedAtMs = 900L,
            createdAtSource = "SAF_LAST_MODIFIED", createdAtConfidence = "INFERRED"
        )
        val other = base.copy(id = 2L, addedAt = 1000L, logicalCreatedAtMs = 1000L)
        assertFalse(hasStableSongCreationEvidence(base))
        assertFalse(hasStableSongCreationEvidence(base.copy(createdAtSource = "MTIME")))
        assertFalse(hasStableSongCreationEvidence(base.copy(
            createdAtSource = "MEDIASTORE_DATE_ADDED", createdAtConfidence = "PROVIDER_REPORTED"
        )))
        assertEquals(listOf(other, base), listOf(base, other).sortedWith(localSongSourceModificationComparator()))
    }

    @Test
    fun `equal creation times retain order when migration changes uris`() {
        val first = SongItem(1L, "first", "artist", "local", 0L, 1000L, null).copy(
            logicalCreatedAtMs = 500L, createdAtConfidence = "EXACT", mediaUri = "content://new/z"
        )
        val second = first.copy(id = 2L, mediaUri = "content://new/a")
        assertEquals(listOf(first, second), listOf(first, second).sortedWith(localSongSourceModificationComparator()))
    }

    @Test
    fun `local song ordering uses stable identity after equal timestamps`() {
        val first = SongItem(
            id = 1L,
            name = "first",
            artist = "artist",
            album = "local",
            albumId = 0L,
            durationMs = 1L,
            coverUrl = null,
            mediaUri = "/music/z.flac",
            sourceStableKey = "z",
            addedAt = 100L
        )
        val second = first.copy(
            id = 2L,
            name = "second",
            mediaUri = "/music/a.flac",
            sourceStableKey = "a"
        )

        assertEquals(
            listOf(second, first),
            listOf(first, second).sortedWith(localSongNewestFirstComparator())
        )
    }

    @Test
    fun `source ordering keeps provider order for unknown timestamps in a mixed batch`() {
        fun song(
            id: Long,
            sourceTime: Long?,
            confidence: String?,
            legacyAddedAt: Long,
            stableKey: String
        ) = SongItem(
            id = id,
            name = "song-$id",
            artist = "artist",
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
            albumId = 0L,
            durationMs = 1_000L,
            coverUrl = null,
            mediaUri = "/music/song-$id.mp3",
            sourceStableKey = stableKey,
            addedAt = legacyAddedAt,
            logicalCreatedAtMs = sourceTime,
            createdAtConfidence = confidence
        )

        val input = buildList {
            repeat(1_000) { index ->
                val known = index % 4 == 0
                add(
                    song(
                        id = index.toLong(),
                        sourceTime = if (known) {
                            2_000_000L - ((index / 4) % 10) * 1_000L
                        } else {
                            null
                        },
                        confidence = if (known) "PROVIDER_REPORTED" else "UNKNOWN",
                        legacyAddedAt = 9_000_000L - index,
                        stableKey = "stable-${index.toString().padStart(4, '0')}"
                    )
                )
            }
        }
        val ordered = input.sortedWith(localSongSourceModificationComparator())
        val knownInput = input.filter { it.logicalCreatedAtMs != null }
        val unknownInput = input.filter { it.createdAtConfidence == "UNKNOWN" }
        val knownExpected = knownInput.sortedWith(
            compareByDescending<SongItem> { it.logicalCreatedAtMs }
                .thenBy { it.sourceStableKey.orEmpty() }
        )

        assertEquals(knownExpected, ordered.take(knownExpected.size))
        assertEquals(
            unknownInput.map { it.id },
            ordered.drop(knownExpected.size).map { it.id }
        )
    }

    @Test
    fun `buildQuickImportedSong preserves legacy stable id calculation`() {
        val sourceRef = "content://provider/audio/legacy-id"
        val song = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = sourceRef,
                displayName = "legacy-id.flac",
                title = null,
                artist = null,
                album = null,
                durationMs = null
            ),
            unknownArtistLabel = "Unknown Artist"
        )
        val expectedId = MessageDigest.getInstance("SHA-256")
            .digest(sourceRef.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(16)
            .toULong(16)
            .toLong()

        assertEquals(expectedId, song.id)
    }

    @Test
    fun `buildQuickImportedSong keeps numeric title metadata`() {
        val importedFile = tempFolder.newFile("fallback_name.flac")

        val song = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = importedFile.absolutePath,
                displayName = importedFile.name,
                title = "88617",
                artist = "Artist",
                album = "Album",
                durationMs = 10_000L,
                localFile = importedFile
            ),
            unknownArtistLabel = "Unknown Artist"
        )

        assertEquals("88617", song.name)
        assertEquals("Artist", song.artist)
        assertEquals("Album", song.album)
    }

    @Test
    fun `buildQuickImportedSong keeps numeric title metadata with spaces`() {
        val importedFile = tempFolder.newFile("fallback_name_with_space.flac")

        val song = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = importedFile.absolutePath,
                displayName = importedFile.name,
                title = "886 17",
                artist = "Artist",
                album = "Album",
                durationMs = 10_000L,
                localFile = importedFile
            ),
            unknownArtistLabel = "Unknown Artist"
        )

        assertEquals("886 17", song.name)
        assertEquals("Artist", song.artist)
        assertEquals("Album", song.album)
    }

    @Test
    fun `buildQuickImportedSong applies custom naming template when query metadata is missing`() {
        val previousTemplate = ManagedDownloadStorage.currentDownloadFileNameTemplate()
        ManagedDownloadStorage.updateDownloadFileNameTemplate("%album% - %title%")
        try {
            val importedFile = tempFolder.newFile("叶惠美 - 晴天.flac")

            val song = LocalAudioImportManager.buildQuickImportedSong(
                seed = QuickImportedSongSeed(
                    sourceRef = importedFile.absolutePath,
                    displayName = importedFile.name,
                    title = "content://provider/audio/42",
                    artist = "",
                    album = "",
                    durationMs = null,
                    localFile = importedFile
                ),
                unknownArtistLabel = "Unknown Artist"
            )

            assertEquals("晴天", song.name)
            assertEquals("叶惠美", song.album)
            assertEquals("Unknown Artist", song.artist)
        } finally {
            ManagedDownloadStorage.updateDownloadFileNameTemplate(previousTemplate)
        }
    }

    @Test
    fun `buildQuickImportedSong cleans legacy source prefix from filename album fallback`() {
        val previousTemplate = ManagedDownloadStorage.currentDownloadFileNameTemplate()
        ManagedDownloadStorage.updateDownloadFileNameTemplate(
            "%title% - %artist% - %album% - %source%"
        )
        try {
            val importedFile = tempFolder.newFile("茫 - 李润祺 - Netease茫 - netease.flac")

            val song = LocalAudioImportManager.buildQuickImportedSong(
                seed = QuickImportedSongSeed(
                    sourceRef = importedFile.absolutePath,
                    displayName = importedFile.name,
                    title = "content://provider/audio/123",
                    artist = "",
                    album = "",
                    durationMs = null,
                    localFile = importedFile
                ),
                unknownArtistLabel = "Unknown Artist"
            )

            assertEquals("茫", song.name)
            assertEquals("李润祺", song.artist)
            assertEquals("茫", song.album)
        } finally {
            ManagedDownloadStorage.updateDownloadFileNameTemplate(previousTemplate)
        }
    }

    @Test
    fun `buildQuickImportedSong does not treat source prefix as artist`() {
        val previousTemplate = ManagedDownloadStorage.currentDownloadFileNameTemplate()
        ManagedDownloadStorage.updateDownloadFileNameTemplate("%source% - %artist% - %title%")
        try {
            val importedFile = tempFolder.newFile("netease - Mrs. GREEN APPLE - lulu..flac")

            val song = LocalAudioImportManager.buildQuickImportedSong(
                seed = QuickImportedSongSeed(
                    sourceRef = importedFile.absolutePath,
                    displayName = importedFile.name,
                    title = "lulu.",
                    artist = "netease",
                    album = "",
                    durationMs = null,
                    localFile = importedFile
                ),
                unknownArtistLabel = "Unknown Artist"
            )

            assertEquals("lulu.", song.name)
            assertEquals("Mrs. GREEN APPLE", song.artist)
        } finally {
            ManagedDownloadStorage.updateDownloadFileNameTemplate(previousTemplate)
        }
    }

    @Test
    fun `buildQuickImportedSong keeps content playback uri when source came from media store`() {
        val importedFile = tempFolder.newFile("media_store_track.flac")

        val song = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = "content://media/external/audio/media/42",
                displayName = importedFile.name,
                title = "MediaStore Title",
                artist = "MediaStore Artist",
                album = "MediaStore Album",
                durationMs = 245_000L,
                localFile = importedFile
            ),
            unknownArtistLabel = "Unknown Artist"
        )

        assertEquals("content://media/external/audio/media/42", song.mediaUri)
        assertEquals(importedFile.absolutePath, song.localFilePath)
    }

    @Test
    fun `buildQuickImportedSong ignores provider unknown placeholders and parses file metadata`() {
        val previousTemplate = ManagedDownloadStorage.currentDownloadFileNameTemplate()
        ManagedDownloadStorage.updateDownloadFileNameTemplate(
            "%title% - %artist% - %album% - %source%"
        )
        try {
            val importedFile = tempFolder.newFile(
                "好想爱这个世界啊 - 华晨宇 - neriplayer-download - netease.mp3"
            )
            val song = LocalAudioImportManager.buildQuickImportedSong(
                seed = QuickImportedSongSeed(
                    sourceRef = "content://media/external/audio/media/834",
                    displayName = importedFile.name,
                    title = "好想爱这个世界啊",
                    artist = "<unknown>",
                    album = "neriplayer-download",
                    durationMs = 258_000L,
                    localFile = importedFile
                ),
                unknownArtistLabel = "Unknown Artist"
            )

            assertEquals("好想爱这个世界啊", song.name)
            assertEquals("华晨宇", song.artist)
            assertEquals("neriplayer-download", song.album)
        } finally {
            ManagedDownloadStorage.updateDownloadFileNameTemplate(previousTemplate)
        }
    }

    @Test
    fun `buildQuickImportedSong does not keep unknown title placeholder`() {
        val importedFile = tempFolder.newFile("real-file-title.mp3")

        val song = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = importedFile.absolutePath,
                displayName = importedFile.name,
                title = "<unknown>",
                artist = "<unknown artist>",
                album = "<unknown album>",
                durationMs = null,
                localFile = importedFile
            ),
            unknownArtistLabel = "Unknown Artist"
        )

        assertEquals("real-file-title", song.name)
        assertEquals("Unknown Artist", song.artist)
        assertEquals(LocalSongSupport.LOCAL_ALBUM_IDENTITY, song.album)
    }

    @Test
    fun `mergeImportedSongMetadata does not replace parsed identity with provider placeholders`() {
        val importedFile = tempFolder.newFile(
            "好想爱这个世界啊 - 华晨宇 - neriplayer-download - netease.mp3"
        )
        val quickSong = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = "content://media/external/audio/media/834",
                displayName = importedFile.name,
                title = "好想爱这个世界啊",
                artist = "<unknown>",
                album = "neriplayer-download",
                durationMs = 258_000L,
                localFile = importedFile
            ),
            unknownArtistLabel = "未知艺术家"
        )
        val detailedSong = quickSong.copy(
            artist = "<unknown>",
            originalArtist = "<unknown>"
        )

        val merged = LocalAudioImportManager.mergeImportedSongMetadata(
            quickSong = quickSong,
            detailedSong = detailedSong
        )

        assertEquals("华晨宇", merged.artist)
        assertEquals("华晨宇", merged.originalArtist)
        assertEquals("neriplayer-download", merged.album)
    }

    @Test
    fun `identity hydration uses download sidecar before opening audio metadata`() {
        val audio = tempFolder.newFile("song.mp3")
        File(audio.parentFile, audio.name + ".npmeta.json").writeText(
            """
                {"name":"好想爱这个世界啊","artist":"华晨宇",
                 "album":"neriplayer-download","channelId":"netease",
                 "audioId":"123"}
            """.trimIndent()
        )
        val quickSong = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = audio.absolutePath,
                displayName = audio.name,
                title = null,
                artist = null,
                album = null,
                durationMs = null,
                localFile = audio
            ),
            unknownArtistLabel = "未知艺术家"
        )

        val hydrated = LocalAudioImportManager.hydrateLocalSongIdentityMetadata(
            context = mock(Context::class.java),
            song = quickSong
        )

        assertEquals("好想爱这个世界啊", hydrated.name)
        assertEquals("华晨宇", hydrated.artist)
        assertEquals("netease", hydrated.channelId)
        assertEquals("123", hydrated.audioId)
    }

    @Test
    fun `identity hydration ignores unknown custom artist and keeps sidecar artist`() {
        val audio = tempFolder.newFile("song.mp3")
        File(audio.parentFile, audio.name + ".npmeta.json").writeText(
            """
                {"name":"好想爱这个世界啊","artist":"华晨宇",
                 "customArtist":"<unknown>","album":"neriplayer-download"}
            """.trimIndent()
        )
        val quickSong = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = audio.absolutePath,
                displayName = audio.name,
                title = null,
                artist = "<unknown>",
                album = "neriplayer-download",
                durationMs = null,
                localFile = audio
            ),
            unknownArtistLabel = "未知艺术家"
        )

        val hydrated = LocalAudioImportManager.hydrateLocalSongIdentityMetadata(
            context = mock(Context::class.java),
            song = quickSong
        )

        assertEquals("华晨宇", hydrated.artist)
        assertNull(hydrated.customArtist)
    }

    @Test
    fun `identity hydration still probes audio when sidecar leaves artist unknown`() {
        val song = SongItem(
            id = 1L,
            name = "好想爱这个世界啊",
            artist = "<unknown>",
            album = "neriplayer-download",
            albumId = 0L,
            durationMs = 258_000L,
            coverUrl = null,
            localFileName = "好想爱这个世界啊 - 华晨宇 - netease.mp3",
            localFilePath = "/storage/emulated/0/neriplayer-download/好想爱这个世界啊 - 华晨宇 - netease.mp3",
            mediaUri = "content://media/external/audio/media/834"
        )

        assertTrue(LocalAudioImportManager.needsLocalIdentityMetadataProbe(song))
        assertFalse(
            LocalAudioImportManager.needsLocalIdentityMetadataProbe(
                song.copy(artist = "华晨宇")
            )
        )
    }

    @Test
    fun `common source suffix filename restores artist without album`() {
        val song = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = "/music/好想爱这个世界啊 - 华晨宇 - netease.mp3",
                displayName = "好想爱这个世界啊 - 华晨宇 - netease.mp3",
                title = "好想爱这个世界啊",
                artist = "<unknown>",
                album = "neriplayer-download",
                durationMs = 258_000L,
                localFile = null
            ),
            unknownArtistLabel = "Unknown Artist"
        )

        assertEquals("华晨宇", song.artist)
    }

    @Test
    fun `quick SAF scan keeps display name metadata without local file resolution`() {
        val previousTemplate = ManagedDownloadStorage.currentDownloadFileNameTemplate()
        ManagedDownloadStorage.updateDownloadFileNameTemplate("%artist% - %title%")
        try {
            val song = LocalAudioImportManager.buildQuickImportedSong(
                seed = QuickImportedSongSeed(
                    sourceRef = "content://tree/music/document/track-42",
                    displayName = "Artist - Track 42.mp3",
                    title = null,
                    artist = null,
                    album = null,
                    durationMs = null
                ),
                unknownArtistLabel = "Unknown Artist"
            )

            assertEquals("Track 42", song.name)
            assertEquals("Artist", song.artist)
            assertEquals("content://tree/music/document/track-42", song.mediaUri)
            assertEquals("Artist - Track 42.mp3", song.localFileName)
        } finally {
            ManagedDownloadStorage.updateDownloadFileNameTemplate(previousTemplate)
        }
    }

    @Test
    fun `buildQuickImportedSong keeps cheap query metadata and nearby cover`() {
        val importedFile = tempFolder.newFile("cover_demo.mp3")
        val nearbyCover = File(importedFile.parentFile, "cover_demo.jpg").apply {
            writeText("cover")
        }

        val song = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = importedFile.absolutePath,
                displayName = importedFile.name,
                title = "Quick Title",
                artist = "Quick Artist",
                album = "Quick Album",
                durationMs = 123_000L,
                localFile = importedFile,
                nearbyCoverUri = nearbyCover.toURI().toString()
            ),
            unknownArtistLabel = "Unknown Artist"
        )

        assertEquals("Quick Title", song.name)
        assertEquals("Quick Artist", song.artist)
        assertEquals("Quick Album", song.album)
        assertEquals(123_000L, song.durationMs)
        assertEquals(nearbyCover.toURI().toString(), song.coverUrl)
        assertEquals(nearbyCover.toURI().toString(), song.originalCoverUrl)
    }

    @Test
    fun `buildQuickImportedSong leaves cover empty when only a shared album thumbnail exists`() {
        val song = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = "content://media/external/audio/media/7",
                displayName = "indexed-cover.mp3",
                title = "Indexed Cover",
                artist = "Artist",
                album = "Album",
                durationMs = 120_000L,
                mediaStoreCoverUri =
                    "content://media/external/audio/albumart/17"
            ),
            unknownArtistLabel = "Unknown Artist"
        )

        assertNull(song.coverUrl)
        assertNull(song.originalCoverUrl)
    }

    @Test
    fun `mergeImportedSongMetadata keeps quick identity while adopting richer metadata`() {
        val quickSong = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = "content://media/external/audio/media/7",
                displayName = "demo.mp3",
                title = "Quick Title",
                artist = "Quick Artist",
                album = null,
                durationMs = 0L
            ),
            unknownArtistLabel = "Unknown Artist"
        )
        val detailedSong = quickSong.copy(
            name = "content://bad-title",
            artist = "Detailed Artist",
            album = "Detailed Album",
            durationMs = 245_000L,
            coverUrl = "file:///covers/demo.jpg",
            matchedLyric = "[00:00.00]demo",
            originalArtist = "Detailed Artist",
            originalCoverUrl = "file:///covers/demo.jpg"
        )

        val merged = LocalAudioImportManager.mergeImportedSongMetadata(quickSong, detailedSong)

        assertEquals(quickSong.id, merged.id)
        assertEquals(quickSong.audioId, merged.audioId)
        assertEquals(quickSong.mediaUri, merged.mediaUri)
        assertEquals(quickSong.localFilePath, merged.localFilePath)
        assertEquals("Quick Title", merged.name)
        assertEquals("Detailed Artist", merged.artist)
        assertEquals("Detailed Album", merged.album)
        assertEquals(245_000L, merged.durationMs)
        assertEquals("file:///covers/demo.jpg", merged.coverUrl)
        assertEquals("[00:00.00]demo", merged.matchedLyric)
    }

    @Test
    fun `mergeImportedSongMetadata keeps quick cover stable during background hydration`() {
        val quickSong = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = "/music/demo.flac",
                displayName = "demo.flac",
                title = "Demo",
                artist = "Artist",
                album = "Album",
                durationMs = 180_000L,
                nearbyCoverUri = "file:///music/demo.jpg"
            ),
            unknownArtistLabel = "Unknown Artist"
        )
        val detailedSong = quickSong.copy(
            coverUrl = "file:///data/local_audio_covers/embedded.jpg"
        )

        val merged = LocalAudioImportManager.mergeImportedSongMetadata(quickSong, detailedSong)

        assertEquals("file:///music/demo.jpg", merged.coverUrl)
    }

    @Test
    fun `mergeImportedSongMetadata adopts cover discovered after a coverless quick scan`() {
        val quickSong = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = "content://tree/music/document/demo.flac",
                displayName = "demo.flac",
                title = "Demo",
                artist = "Artist",
                album = null,
                durationMs = 180_000L
            ),
            unknownArtistLabel = "Unknown Artist"
        )
        val detailedSong = quickSong.copy(
            coverUrl = "file:///data/local_audio_covers/demo.jpg",
            originalCoverUrl = "file:///data/local_audio_covers/demo.jpg"
        )

        val merged = LocalAudioImportManager.mergeImportedSongMetadata(quickSong, detailedSong)

        assertEquals("file:///data/local_audio_covers/demo.jpg", merged.coverUrl)
        assertEquals("file:///data/local_audio_covers/demo.jpg", merged.originalCoverUrl)
    }

    @Test
    fun `mergeImportedSongMetadata adopts resolved local path when quick scan only had content uri`() {
        val resolvedFile = tempFolder.newFile("resolved_demo.mp3")
        val quickSong = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = "content://tree/music/document/resolved_demo.mp3",
                displayName = "resolved_demo.mp3",
                title = "Quick Title",
                artist = "Quick Artist",
                album = null,
                durationMs = 0L
            ),
            unknownArtistLabel = "Unknown Artist"
        )
        val detailedSong = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = resolvedFile.absolutePath,
                displayName = resolvedFile.name,
                title = "Detailed Title",
                artist = "Detailed Artist",
                album = "Detailed Album",
                durationMs = 200_000L,
                localFile = resolvedFile
            ),
            unknownArtistLabel = "Unknown Artist"
        )

        val merged = LocalAudioImportManager.mergeImportedSongMetadata(quickSong, detailedSong)

        assertEquals(detailedSong.id, merged.id)
        assertEquals(detailedSong.audioId, merged.audioId)
        assertEquals(resolvedFile.absolutePath, merged.localFilePath)
        assertEquals("content://tree/music/document/resolved_demo.mp3", merged.mediaUri)
        assertEquals("Detailed Title", merged.name)
        assertEquals("Detailed Artist", merged.artist)
    }

    @Test
    fun `mergeImportedSongMetadata keeps quick original metadata snapshots`() {
        val importedFile = tempFolder.newFile("snapshot_demo.mp3")
        val quickSong = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = importedFile.absolutePath,
                displayName = importedFile.name,
                title = "Current Title",
                artist = "Current Artist",
                album = "Current Album",
                durationMs = 120_000L,
                localFile = importedFile
            ),
            unknownArtistLabel = "Unknown Artist"
        ).copy(
            originalName = "Original Title",
            originalArtist = "Original Artist",
            originalCoverUrl = "file:///private/original-cover.jpg",
            originalLyric = "[00:01.00]original",
            originalTranslatedLyric = "[00:01.00]原文"
        )
        val detailedSong = quickSong.copy(
            name = "Scanned Title",
            artist = "Scanned Artist",
            coverUrl = "file:///cache/new-cover.jpg",
            originalName = "Scanned Original Title",
            originalArtist = "Scanned Original Artist",
            originalCoverUrl = "file:///cache/new-cover.jpg",
            originalLyric = "[00:01.00]scanned",
            originalTranslatedLyric = "[00:01.00]扫描"
        )

        val merged = LocalAudioImportManager.mergeImportedSongMetadata(
            quickSong = quickSong,
            detailedSong = detailedSong
        )

        assertEquals("Original Title", merged.originalName)
        assertEquals("Original Artist", merged.originalArtist)
        assertEquals("file:///private/original-cover.jpg", merged.originalCoverUrl)
        assertEquals("[00:01.00]original", merged.originalLyric)
        assertEquals("[00:01.00]原文", merged.originalTranslatedLyric)
    }

    @Test
    fun `persisted local ordering prefers membership time over old source creation`() {
        fun song(id: Long, sourceTime: Long, membershipTime: Long) = SongItem(
            id = id,
            name = "song-$id",
            artist = "artist",
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
            albumId = 0L,
            durationMs = 1_000L,
            coverUrl = null,
            mediaUri = "/music/song-$id.mp3",
            localFilePath = "/music/song-$id.mp3",
            logicalCreatedAtMs = sourceTime,
            addedAt = sourceTime,
            membershipAddedAtMs = membershipTime
        )
        val old = song(id = 1L, sourceTime = 100L, membershipTime = 100L)
        val newlyAdded = song(id = 2L, sourceTime = 10L, membershipTime = 1_000L)

        assertEquals(
            listOf(newlyAdded, old),
            listOf(old, newlyAdded).sortedWith(localSongNewestFirstComparator())
        )
    }

    private fun managedAudioEntry(
        name: String
    ): StoredEntry {
        return StoredEntry(
            name = name,
            reference = "/storage/emulated/0/neriplayer-download/$name",
            mediaUri = "file:///storage/emulated/0/neriplayer-download/$name",
            localFilePath = "/storage/emulated/0/neriplayer-download/$name",
            sizeBytes = 1L,
            lastModifiedMs = 1L
        )
    }

    private fun songForFolderMerge(
        id: Long,
        name: String,
        reference: String,
        fileName: String
    ): SongItem = SongItem(
        id = id,
        name = name,
        artist = "artist",
        album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
        albumId = 0L,
        durationMs = 1_000L,
        coverUrl = null,
        mediaUri = reference,
        localFileName = fileName,
        channelId = "local",
        audioId = id.toString()
    )
}
