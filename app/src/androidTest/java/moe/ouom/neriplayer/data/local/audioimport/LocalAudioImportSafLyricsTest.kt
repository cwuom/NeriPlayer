package moe.ouom.neriplayer.data.local.audioimport

import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.LocalMediaMetadataWriteOutcome
import moe.ouom.neriplayer.data.local.media.Issue339LyricsTestDocumentProvider
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import moe.ouom.neriplayer.core.download.StoredEntry

@RunWith(AndroidJUnit4::class)
class LocalAudioImportSafLyricsTest {
    private val baseContext = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var recoveryDirectory: File
    private val targetContext = object : ContextWrapper(baseContext) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = recoveryDirectory
    }

    @Before
    fun resetProviderLyricsFixtures() {
        // provider 会重置内容，旧测试的恢复意图不能指向新 fixture
        recoveryDirectory = File(baseContext.cacheDir, "saf-import-recovery-${UUID.randomUUID()}")
        check(recoveryDirectory.mkdirs())
        val providerUri = DocumentsContract.buildDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.ROOT_ID
        )
        targetContext.contentResolver.call(
            providerUri,
            Issue339LyricsTestDocumentProvider.RESET_LYRICS,
            null,
            null
        )
    }

    @After
    fun removeOwnedRecoveryFixture() {
        if (::recoveryDirectory.isInitialized) {
            check(recoveryDirectory.deleteRecursively())
        }
    }

    @Test
    fun importExternalDocumentCopiesLyricsDirectorySidecars() = runBlocking {
        val audioUri = DocumentsContract.buildDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            "opaque/audio-issue339"
        )

        val result = LocalAudioImportManager.importExternalSongs(targetContext, listOf(audioUri))

        assertEquals(0, result.failedCount)
        val importedFile = File(requireNotNull(result.songs.single().localFilePath))
        try {
            val details = LocalMediaSupport.inspect(targetContext, Uri.fromFile(importedFile))
            assertEquals("[00:00.10]original from Lyrics", details.lyricContent)
            assertEquals("[00:00.10]translated from Lyrics", details.translatedLyricContent)
            assertEquals("[00:00.10]romanized from Lyrics", details.romanizedLyricContent)
            assertNotNull(details.lyricPath)
        } finally {
            importedFile.delete()
            File(importedFile.parentFile, "${importedFile.nameWithoutExtension}.lrc").delete()
            File(importedFile.parentFile, "${importedFile.nameWithoutExtension}_trans.lrc").delete()
            File(importedFile.parentFile, "${importedFile.nameWithoutExtension}_roma.lrc").delete()
        }
    }

    @Test
    fun scanFolderReturnsCompleteEntriesWithLyrics() = runBlocking {
        val treeUri = DocumentsContract.buildTreeDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.ROOT_ID
        )

        val result = LocalAudioImportManager.scanFolderSongs(targetContext, treeUri)

        assertEquals(0, result.failedCount)
        assertFalse(result.metadataDeferred)
        val song = result.songs.single()
        assertEquals("[00:00.10]original from Lyrics", song.matchedLyric)
        assertEquals("[00:00.10]translated from Lyrics", song.matchedTranslatedLyric)
        assertEquals("[00:00.10]romanized from Lyrics", song.matchedRomanizedLyric)
    }

    @Test
    fun emptyMediaStoreResultRunsTheSafFallbackScan() = runBlocking {
        val treeUri = DocumentsContract.buildTreeDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.ROOT_ID
        )

        val result = LocalAudioImportTestSupport.scanWithMediaStoreResult(
            context = targetContext,
            folderUri = treeUri,
            mediaStoreResult = LocalAudioImportResult(
                songs = emptyList(),
                failedCount = 0,
                completed = true
            )
        )

        assertEquals(0, result.failedCount)
        assertEquals(1, result.songs.size)
        assertEquals(
            Issue339LyricsTestDocumentProvider.AUDIO_NAME,
            result.songs.single().localFileName
        )
    }

    @Test
    fun missingSafDocumentIsRecognizedWithoutProviderFalseNegative() {
        val rootUri = DocumentsContract.buildDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.ROOT_ID
        )
        targetContext.contentResolver.call(
            rootUri,
            Issue339LyricsTestDocumentProvider.CREATE_EMPTY_METADATA,
            null,
            null
        )
        val metadataUri = DocumentsContract.buildDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.METADATA_ID
        )

        assertTrue(
            DocumentsContract.deleteDocument(
                targetContext.contentResolver,
                metadataUri
            )
        )
        assertEquals(
            ManagedDownloadReferenceIo.AccessResult.Missing,
            ManagedDownloadReferenceIo.inspect(targetContext, metadataUri.toString())
        )
        assertTrue(
            ManagedDownloadReferenceIo.isContentReferenceGone(
                context = targetContext,
                uri = metadataUri
            )
        )
    }

    @Test
    fun safPermissionFailureIsNotReportedAsMissing() {
        val providerUri = DocumentsContract.buildDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.ROOT_ID
        )
        val childUri = DocumentsContract.buildChildDocumentsUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.ROOT_ID
        )
        targetContext.contentResolver.call(
            providerUri,
            Issue339LyricsTestDocumentProvider.FAIL_WITH_SECURITY_EXCEPTION,
            null,
            null
        )
        try {
            assertEquals(
                ManagedDownloadReferenceIo.AccessResult.PermissionLost,
                ManagedDownloadReferenceIo.inspect(targetContext, childUri.toString())
            )
        } finally {
            targetContext.contentResolver.call(
                providerUri,
                Issue339LyricsTestDocumentProvider.RESET_SECURITY_EXCEPTION,
                null,
                null
            )
        }
    }

    @Test
    fun safProviderFailureIsNotReportedAsMissing() {
        val providerUri = DocumentsContract.buildDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.ROOT_ID
        )
        val childUri = DocumentsContract.buildChildDocumentsUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.ROOT_ID
        )
        targetContext.contentResolver.call(
            providerUri,
            Issue339LyricsTestDocumentProvider.FAIL_CHILD_DOCUMENT_QUERIES,
            null,
            null
        )
        try {
            val result = ManagedDownloadReferenceIo.inspect(targetContext, childUri.toString())
            assertTrue(result is ManagedDownloadReferenceIo.AccessResult.ProviderFailure)
        } finally {
            targetContext.contentResolver.call(
                providerUri,
                Issue339LyricsTestDocumentProvider.RESET_CHILD_DOCUMENT_QUERY_FAILURE,
                null,
                null
            )
        }
    }

    @Test
    fun safAudioWithUnknownSizeIsStillReadable() = runBlocking {
        val audioUri = DocumentsContract.buildDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.AUDIO_ID
        )
        val entry = StoredEntry(
            name = Issue339LyricsTestDocumentProvider.AUDIO_NAME,
            reference = audioUri.toString(),
            mediaUri = audioUri.toString(),
            localFilePath = null,
            sizeBytes = 0L,
            lastModifiedMs = 0L,
            isDirectory = false
        )

        assertTrue(ManagedDownloadStorage.hasReadableContent(targetContext, entry))

        val emptyFile = File.createTempFile("empty-audio", ".wav", targetContext.cacheDir)
        try {
            assertEquals(0L, emptyFile.length())
            assertFalse(
                ManagedDownloadStorage.hasReadableContent(
                    targetContext,
                    entry.copy(
                        name = emptyFile.name,
                        reference = emptyFile.absolutePath,
                        mediaUri = emptyFile.toURI().toString(),
                        localFilePath = emptyFile.absolutePath
                    )
                )
            )
        } finally {
            emptyFile.delete()
        }
    }

    @Test
    fun cancelledSafScanPropagatesCancellation() = runBlocking {
        val treeUri = DocumentsContract.buildTreeDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.ROOT_ID
        )
        var cancelled = false
        try {
            LocalAudioImportTestSupport.scanWithMediaStoreResult(
                context = targetContext,
                folderUri = treeUri,
                mediaStoreResult = LocalAudioImportResult(
                    songs = emptyList(),
                    failedCount = 0,
                    completed = true
                ),
                onProgress = { throw CancellationException("scan cancelled") }
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    @Test
    fun largeFolderScanUsesDirectoryRowsWithoutPerAudioQueries() = runBlocking {
        val providerUri = DocumentsContract.buildDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.ROOT_ID
        )
        val audioCount = 2_000
        targetContext.contentResolver.call(
            providerUri,
            "test:configureLargeScan",
            null,
            Bundle().apply { putInt("count", audioCount) }
        )

        val startedAt = SystemClock.elapsedRealtime()
        try {
            val result = LocalAudioImportManager.scanFolderSongs(
                targetContext,
                DocumentsContract.buildTreeDocumentUri(
                    Issue339LyricsTestDocumentProvider.AUTHORITY,
                    Issue339LyricsTestDocumentProvider.ROOT_ID
                )
            )
            val elapsedMs = SystemClock.elapsedRealtime() - startedAt
            val queryCount = targetContext.contentResolver.call(
                providerUri,
                "test:queryLargeScanCount",
                null,
                null
            )?.getInt("result", -1)

            assertEquals(0, result.failedCount)
            assertEquals(audioCount, result.songs.size)
            assertTrue(result.metadataDeferred)
            assertEquals(0, queryCount)
            assertTrue(
                "large SAF scan took ${elapsedMs}ms",
                elapsedMs < 3_000L
            )
        } finally {
            targetContext.contentResolver.call(providerUri, "test:resetLargeScan", null, null)
        }
    }

    @Test
    fun quickSafSongHydratesLyricsAfterImport() {
        val audioUri = DocumentsContract.buildDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.AUDIO_ID
        )
        val quickSong = LocalAudioImportManager.buildQuickImportedSong(
            seed = QuickImportedSongSeed(
                sourceRef = audioUri.toString(),
                displayName = Issue339LyricsTestDocumentProvider.AUDIO_NAME,
                title = null,
                artist = null,
                album = null,
                durationMs = null
            ),
            unknownArtistLabel = "Unknown Artist"
        )

        val hydratedSong = LocalAudioImportManager.hydrateLocalSongTextMetadata(
            context = targetContext,
            song = quickSong
        )

        assertEquals(
            "[00:00.10]original from Lyrics",
            hydratedSong.matchedLyric
        )
        assertEquals(
            "[00:00.10]translated from Lyrics",
            hydratedSong.matchedTranslatedLyric
        )
    }

    @Test
    fun importExternalDocumentCopiesLocalMetadataSidecar() = runBlocking {
        val audioUri = DocumentsContract.buildDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            "opaque/audio-issue339"
        )
        val sourceSong = SongItem(
            id = 339L,
            name = "Issue 339",
            artist = "Artist",
            album = "Local",
            albumId = 0L,
            durationMs = 1_000L,
            coverUrl = null,
            mediaUri = audioUri.toString(),
            matchedLyric = "[00:01.00]saved original",
            matchedTranslatedLyric = "[00:01.00]saved translation",
            localFileName = Issue339LyricsTestDocumentProvider.AUDIO_NAME
        )
        val writeOutcome = LocalMediaSupport.writeEditableMetadata(
            context = targetContext,
            song = sourceSong,
            writeCover = false,
            writeLyrics = true
        )
        assertEquals(LocalMediaMetadataWriteOutcome.SIDECAR_ONLY, writeOutcome)
        val sourceMetadataUri = DocumentsContract.buildDocumentUri(
            Issue339LyricsTestDocumentProvider.AUTHORITY,
            Issue339LyricsTestDocumentProvider.METADATA_ID
        )
        val sourceMetadata = LocalMediaSupport.readTextContent(
            targetContext,
            sourceMetadataUri.toString()
        )
        assertNotNull(sourceMetadata)
        assertTrue(sourceMetadata.orEmpty().contains("saved original"))

        val result = LocalAudioImportManager.importExternalSongs(targetContext, listOf(audioUri))
        val importedFile = File(requireNotNull(result.songs.single().localFilePath))
        val metadata = File(importedFile.parentFile, importedFile.name + ".npmeta.json")
        try {
            assertEquals(0, result.failedCount)
            assertTrue(metadata.isFile)
            val details = LocalMediaSupport.inspect(targetContext, Uri.fromFile(importedFile))
            assertEquals("[00:01.00]saved original", details.lyricContent)
            assertEquals("[00:01.00]saved translation", details.translatedLyricContent)
        } finally {
            DocumentsContract.deleteDocument(
                targetContext.contentResolver,
                DocumentsContract.buildDocumentUri(
                    Issue339LyricsTestDocumentProvider.AUTHORITY,
                    "opaque/metadata-issue339"
                )
            )
            metadata.delete()
            importedFile.delete()
            File(importedFile.parentFile, "${importedFile.nameWithoutExtension}.lrc").delete()
            File(importedFile.parentFile, "${importedFile.nameWithoutExtension}_trans.lrc").delete()
            File(importedFile.parentFile, "${importedFile.nameWithoutExtension}_roma.lrc").delete()
        }
    }
}
