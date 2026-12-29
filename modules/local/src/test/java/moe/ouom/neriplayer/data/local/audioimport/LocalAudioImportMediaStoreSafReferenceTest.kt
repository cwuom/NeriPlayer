package moe.ouom.neriplayer.data.local.audioimport

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaCoverAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaDownloadAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.testing.FakeLibrarySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalAudioImportMediaStoreSafReferenceTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun `bounded directory caches reuse consecutive and interleaved rows after eviction`() {
        for (count in listOf(513, 1_000)) {
            val queries = mutableMapOf<String, Int>()
            val resolver = sidecarResolver { id, cursor ->
                queries[id] = queries.getOrDefault(id, 0) + 1
                fun child(name: String, type: String) = cursor.addRow(arrayOf("$id/$name", name, type))
                when (id) {
                    "primary:Music" -> {
                        repeat(count) { child("disc$it", DocumentsContract.Document.MIME_TYPE_DIR) }
                        child("Lyrics", DocumentsContract.Document.MIME_TYPE_DIR)
                        child("Covers", DocumentsContract.Document.MIME_TYPE_DIR)
                    }
                    "primary:Music/Lyrics" -> child("song.lrc", "text/plain")
                    "primary:Music/Covers" -> child("song.jpg", "image/jpeg")
                    else -> {
                        child("song.flac", "audio/flac")
                        child("song.lrc", "text/plain")
                        child("cover.jpg", "image/jpeg")
                    }
                }
            }
            val groupSize = if (count == 513) 1 else 10
            (0 until count).chunked(groupSize).forEach { group ->
                repeat(10) {
                    for (disc in group) {
                        val row = requireNotNull(resolver.resolveRow("Music/disc$disc", "song.flac"))
                        assertEquals("primary:Music/disc$disc/song.flac", Uri.parse(requireNotNull(row.audio)).lastPathSegment)
                        val lyric = requireNotNull(row.sidecars?.lyrics?.original)
                        assertEquals("primary:Music/Lyrics/song.lrc", Uri.parse(lyric).lastPathSegment)
                        assertEquals("primary:Music/Covers/song.jpg", Uri.parse(requireNotNull(row.cover)).lastPathSegment)
                    }
                }
            }
            assertEquals(count + 3, queries.values.sum())
            assertEquals(512, resolver.directoryCache.size)
            assertEquals(512, resolver.childrenCache.size)
            assertEquals(resolver.childrenCache.values.sumOf { it.children.size }, resolver.cachedChildrenCount)
            assertTrue("disc0" !in resolver.directoryCache)
            assertTrue("disc${count - 1}" in resolver.directoryCache)
        }
    }

    @Test
    fun `the child budget evicts the least recently queried directory and accounts for its rows`() {
        var queries = 0
        val resolver = sidecarResolver { id, cursor ->
            queries++
            repeat(8_192) { cursor.addRow(arrayOf("$id/$it.flac", "$it.flac", "audio/flac")) }
        }
        val folder = DocumentsContract.buildTreeDocumentUri(EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY, "primary:Music")
        val discs = (0..8).map { DocumentsContract.buildDocumentUriUsingTree(folder, "primary:Music/disc$it") }
        for (uri in discs.take(8)) assertEquals(8_192, resolver.children(uri)?.children?.size)
        assertEquals(65_536, resolver.cachedChildrenCount)
        assertEquals(false, resolver.children(discs.first())?.truncated)
        assertEquals(8_192, resolver.children(discs.last())?.children?.size)

        assertEquals(9, queries)
        assertEquals(8, resolver.childrenCache.size)
        assertEquals(65_536, resolver.cachedChildrenCount)
        assertTrue(discs.first().toString() in resolver.childrenCache)
        assertTrue(discs[1].toString() !in resolver.childrenCache)
    }

    @Test
    fun `failed queries retry and truncated snapshots never confirm missing sidecars`() {
        var queries = 0
        val resolver = sidecarResolver { id, cursor ->
            if (++queries == 1) throw SecurityException("temporary failure")
            repeat(8_193) { cursor.addRow(arrayOf("$id/$it.flac", "$it.flac", "audio/flac")) }
        }
        assertNull(resolver.resolveRow("Music", "0.flac"))
        assertTrue(resolver.directoryCache.isEmpty())
        assertTrue(resolver.resolveRow("Music", "0.flac")?.audio != null)
        assertNull(resolver.resolveRow("Music", "8192.flac")?.sidecars)
        assertEquals(2, queries)
        assertEquals(8_192, resolver.cachedChildrenCount)
        assertTrue(resolver.childrenCache.values.single().truncated)
    }

    @Test
    fun `a folder that never opens is asked eight times and not once per song`() {
        var queries = 0
        val resolver = sidecarResolver { _, _ ->
            queries++
            throw SecurityException("revoked")
        }
        repeat(1_000) { assertNull(resolver.resolveRow("Music", "$it.flac")) }
        assertEquals(8, queries)
    }

    @Test
    fun `folders that never open do not keep songs in the other folders from being found`() {
        val queries = mutableMapOf<String, Int>()
        val resolver = sidecarResolver { id, cursor ->
            queries[id] = queries.getOrDefault(id, 0) + 1
            fun child(name: String, type: String) = cursor.addRow(arrayOf("$id/$name", name, type))
            when {
                id == "primary:Music" -> {
                    repeat(20) { child("broken$it", DocumentsContract.Document.MIME_TYPE_DIR) }
                    child("healthy", DocumentsContract.Document.MIME_TYPE_DIR)
                }
                "broken" in id -> throw SecurityException("revoked")
                else -> child("song.flac", "audio/flac")
            }
        }
        repeat(20) { disc ->
            repeat(50) { assertNull(resolver.resolveRow("Music/broken$disc", "$it.flac")) }
        }

        val audio = resolver.resolveRow("Music/healthy", "song.flac")?.audio

        assertEquals("primary:Music/healthy/song.flac", Uri.parse(requireNotNull(audio)).lastPathSegment)
        // 第一个坏目录用完 8 次重试，后面的各问一次；根目录和正常目录各一次
        assertEquals(8 + 19 + 2, queries.values.sum())
    }

    @Test
    fun `a folder missing from a truncated listing is looked up once`() {
        var queries = 0
        val resolver = sidecarResolver { id, cursor ->
            queries++
            repeat(8_193) { cursor.addRow(arrayOf("$id/$it.flac", "$it.flac", "audio/flac")) }
        }
        repeat(3) { assertNull(resolver.resolveRow("Music/Later", "$it.flac")) }
        assertEquals(1, queries)
        assertTrue("later" in resolver.directoryCache)
    }

    private fun sidecarResolver(fill: (String, MatrixCursor) -> Unit): MediaStoreSidecarResolver {
        val resolver = mock(ContentResolver::class.java)
        val context = mock(Context::class.java)
        doReturn(resolver).`when`(context).contentResolver
        val folder = DocumentsContract.buildTreeDocumentUri(EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY, "primary:Music")
        doAnswer { invocation ->
            val id = DocumentsContract.getDocumentId(invocation.getArgument<Uri>(0))
            MatrixCursor(invocation.getArgument<Array<String>>(1)).also { fill(id, it) }
        }.`when`(resolver).query(any(), any(), any(), any(), any())
        return MediaStoreSidecarResolver(context, folder, "Music")
    }

    @Test
    fun `resolved paths skip descriptor opens and missing paths keep the 4096 row probe limit`() {
        val resolver = mock(ContentResolver::class.java)
        val context = mock(Context::class.java)
        doReturn(resolver).`when`(context).contentResolver
        val uri = Uri.parse("content://media/external/audio/media/7")
        var opens = 0
        doAnswer {
            opens++
            throw SecurityException("stale")
        }.`when`(resolver).openAssetFileDescriptor(uri, "r")
        val file = directory.newFile("readable.flac")

        for (row in 1..10_000) assertTrue(usableMediaStoreReference(context, uri, row, file))
        assertEquals(0, opens)
        assertFalse(usableMediaStoreReference(context, uri, 4_096, null))
        assertEquals(1, opens)
        assertTrue(usableMediaStoreReference(context, uri, 4_097, null))
        assertEquals(1, opens)
    }

    @Test
    fun `folder grants keep indexed SAF audio even when data paths exist and MediaStore opens are denied`() = runBlocking {
        assertAuthorizedReferences(songCount = 3)
    }

    @Test
    fun `large folder scans reuse known empty sidecar indexes for complete non MP3 identities`() = runBlocking {
        assertAuthorizedReferences(songCount = 257, requireBoundedProviderQueries = true)
    }

    @Test
    fun `large folder scans still probe missing identity metadata`() = runBlocking {
        assertAuthorizedReferences(songCount = 257, metadataComplete = false)
    }

    private suspend fun assertAuthorizedReferences(
        songCount: Int,
        requireBoundedProviderQueries: Boolean = false,
        metadataComplete: Boolean = true
    ) {
        val resolver = mock(ContentResolver::class.java)
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver(): ContentResolver = resolver
            override fun getCacheDir(): File = directory.root
        }
        val downloads = mock(LocalMediaDownloadAccess::class.java)
        doReturn(FakeLibrarySnapshot()).`when`(downloads).cachedDownloadLibrarySnapshot(context, true)
        doReturn(emptyList<String>()).`when`(downloads).candidateFileNameTemplates(null)
        LocalMediaHostAccess.bind(downloads, mock(LocalMediaCoverAccess::class.java), CrashLogCleanup { false })

        val authority = "com.android.externalstorage.documents"
        val folderId = "primary:Music/SafOnly"
        val folder = DocumentsContract.buildTreeDocumentUri(authority, folderId)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, folderId)
        val files = (1..songCount).map { directory.newFile("song-$it.flac").apply { writeBytes(byteArrayOf(1)) } }
        val treeReferences = files.map { file ->
            DocumentsContract.buildDocumentUriUsingTree(folder, "$folderId/${file.name}").toString()
        }
        val directoryQueries = AtomicInteger()
        val individualDocumentQueries = AtomicInteger()
        val mediaStoreOpenAttempts = AtomicInteger()
        doAnswer { invocation ->
            val projection = invocation.getArgument<Array<String>>(1)
            MatrixCursor(projection).apply {
                files.forEachIndexed { index, file ->
                    addRow(projection.map { column ->
                        when (column) {
                            MediaStore.Audio.Media._ID -> index + 1L
                            MediaStore.Audio.Media.TITLE -> "Song ${index + 1}"
                            MediaStore.Audio.Media.ARTIST -> "Artist"
                            MediaStore.Audio.Media.ALBUM -> "Named album".takeIf { metadataComplete }
                            MediaStore.Audio.Media.DURATION -> 180_000L
                            MediaStore.MediaColumns.DISPLAY_NAME -> file.name
                            MediaStore.MediaColumns.RELATIVE_PATH -> "Music/SafOnly/"
                            "_data" -> file.absolutePath
                            else -> null
                        }
                    })
                }
            }
        }.`when`(resolver).query(any(), any(), any(), any(), any(), any())
        doAnswer { invocation ->
            val uri = invocation.getArgument<Uri>(0)
            val projection = invocation.getArgument<Array<String>>(1)
            MatrixCursor(projection).apply {
                if (uri == children) {
                    directoryQueries.incrementAndGet()
                    files.forEach { file ->
                        addRow(projection.map { column ->
                            when (column) {
                                DocumentsContract.Document.COLUMN_DOCUMENT_ID -> "$folderId/${file.name}"
                                DocumentsContract.Document.COLUMN_DISPLAY_NAME -> file.name
                                DocumentsContract.Document.COLUMN_MIME_TYPE -> "audio/flac"
                                else -> null
                            }
                        })
                    }
                } else if (uri.authority == authority && uri.toString().contains("/document/")) {
                    individualDocumentQueries.incrementAndGet()
                }
            }
        }.`when`(resolver).query(any(), any(), any(), any(), any())
        doAnswer { invocation ->
            if (invocation.getArgument<Uri>(0).authority == "media") mediaStoreOpenAttempts.incrementAndGet()
            throw SecurityException("READ_MEDIA_AUDIO is not granted")
        }.`when`(resolver).openAssetFileDescriptor(any(), eq("r"))
        doThrow(SecurityException("READ_MEDIA_AUDIO is not granted"))
            .`when`(resolver).openFileDescriptor(any(), eq("r"))

        mockStatic(MediaStore::class.java).use { mediaStore ->
            mediaStore.`when`<Set<String>> { MediaStore.getExternalVolumeNames(context) }
                .thenReturn(setOf(MediaStore.VOLUME_EXTERNAL_PRIMARY))

            val result = requireNotNull(
                scanExternalStorageFolderWithMediaStore(
                    context,
                    folder,
                    LocalAudioScanProgressEmitter(scanId = 1L, startedAt = 0L) {}
                )
            )

            assertEquals(treeReferences.toSet(), result.songs.map { it.mediaUri }.toSet())
            assertEquals(files.map(File::getAbsolutePath).toSet(), result.songs.map { it.localFilePath }.toSet())
            val mediaStoreCollection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val expectedIds = files.mapIndexed { index, file ->
                file.name to computeStableSongId(
                    Uri.withAppendedPath(mediaStoreCollection, (index + 1).toString()).toString()
                )
            }.toMap()
            assertEquals(expectedIds, result.songs.associate { it.localFileName to it.id })
            assertTrue(result.songs.all { it.channelId == "local" })
            assertEquals(0, mediaStoreOpenAttempts.get())
            if (requireBoundedProviderQueries) {
                assertEquals(
                    "the folder index confirms absent sidecars; directory queries=${directoryQueries.get()}",
                    0,
                    individualDocumentQueries.get()
                )
                assertTrue("directory queries stay bounded", directoryQueries.get() <= 3)
            }
            if (!metadataComplete) {
                assertTrue("missing identity still needs metadata probing", individualDocumentQueries.get() > 0)
            }
        }
    }
}
