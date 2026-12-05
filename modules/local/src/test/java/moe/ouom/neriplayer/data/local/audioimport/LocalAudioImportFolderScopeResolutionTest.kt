package moe.ouom.neriplayer.data.local.audioimport

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic

class LocalAudioImportFolderScopeResolutionTest {
    private val context: Context = mock(Context::class.java)

    @Test
    fun `primary volume tree folders map to the primary media store relative path`() {
        val folder = documentUri(EXTERNAL_STORAGE_AUTHORITY)

        mockStatic(DocumentsContract::class.java).use { documents ->
            documents.`when`<String> { DocumentsContract.getTreeDocumentId(folder) }
                .thenReturn("primary: /Music/Albums/ ")
            mockStatic(MediaStore::class.java).use { mediaStore ->
                mediaStore.`when`<Set<String>> { MediaStore.getExternalVolumeNames(context) }
                    .thenReturn(setOf("external_primary"))

                assertEquals(
                    ExternalStorageFolderMediaStoreScope(volumeName = "external_primary", relativePath = "Music/Albums/"),
                    resolveExternalStorageFolderMediaStoreScope(context, folder)
                )
            }
        }
    }

    @Test
    fun `plain document folders on removable volumes use the known volume name`() {
        val folder = documentUri(EXTERNAL_STORAGE_AUTHORITY)

        mockStatic(DocumentsContract::class.java).use { documents ->
            documents.`when`<String> { DocumentsContract.getTreeDocumentId(folder) }
                .thenThrow(IllegalArgumentException("not a tree uri"))
            documents.`when`<String> { DocumentsContract.getDocumentId(folder) }
                .thenReturn("1A2B-3C4D:Podcasts")
            mockStatic(MediaStore::class.java).use { mediaStore ->
                mediaStore.`when`<Set<String>> { MediaStore.getExternalVolumeNames(context) }
                    .thenReturn(setOf("external_primary", "1a2b-3c4d"))

                assertEquals(
                    ExternalStorageFolderMediaStoreScope(volumeName = "1a2b-3c4d", relativePath = "Podcasts/"),
                    resolveExternalStorageFolderMediaStoreScope(context, folder)
                )
            }
        }
    }

    @Test
    fun `folders without a resolvable external storage document id have no scope`() {
        val foreign = documentUri("com.android.providers.downloads.documents")
        val unresolvable = documentUri(EXTERNAL_STORAGE_AUTHORITY)
        val missingId = documentUri(EXTERNAL_STORAGE_AUTHORITY)

        mockStatic(DocumentsContract::class.java).use { documents ->
            documents.`when`<String> { DocumentsContract.getTreeDocumentId(unresolvable) }
                .thenThrow(IllegalArgumentException("not a tree uri"))
            documents.`when`<String> { DocumentsContract.getDocumentId(unresolvable) }
                .thenThrow(IllegalArgumentException("not a document uri"))
            documents.`when`<String> { DocumentsContract.getTreeDocumentId(missingId) }
                .thenReturn(null)

            assertNull(resolveExternalStorageFolderMediaStoreScope(context, foreign))
            assertNull(resolveExternalStorageFolderMediaStoreScope(context, unresolvable))
            assertNull(resolveExternalStorageFolderMediaStoreScope(context, missingId))
            documents.verify { DocumentsContract.getTreeDocumentId(unresolvable) }
            documents.verify { DocumentsContract.getDocumentId(unresolvable) }
        }
    }

    @Test
    fun `document ids map known volumes and normalize their folder path`() {
        val volumes = setOf("1234-ABCD")

        assertEquals(
            ExternalStorageFolderMediaStoreScope(volumeName = "1234-ABCD", relativePath = "Music/Live/"),
            parseExternalStorageFolderMediaStoreScope("1234-abcd: /Music/Live// ", volumes)
        )
        assertEquals(
            ExternalStorageFolderMediaStoreScope(volumeName = "external_primary", relativePath = ""),
            parseExternalStorageFolderMediaStoreScope("PRIMARY:/", volumes)
        )
        assertNull(parseExternalStorageFolderMediaStoreScope(":Music", volumes))
        assertNull(parseExternalStorageFolderMediaStoreScope("Music", volumes))
        assertNull(parseExternalStorageFolderMediaStoreScope("  :Music", volumes))
        assertNull(parseExternalStorageFolderMediaStoreScope("9999-0000:Music", volumes))
    }

    @Test
    fun `media store rows belong to the selected folder or its children`() {
        assertTrue(isMediaStoreRowInFolderScope("Music/Live/", "Music/Live"))
        assertTrue(isMediaStoreRowInFolderScope(" Music\\Live\\2024 ", "/Music/Live/"))
        assertFalse(isMediaStoreRowInFolderScope("Music/Lively/", "Music/Live"))
        assertFalse(isMediaStoreRowInFolderScope(null, "Music"))
        assertTrue(isMediaStoreRowInFolderScope(null, " / "))
        assertTrue(isMediaStoreRowInFolderScope("/", ""))
        assertFalse(isMediaStoreRowInFolderScope("Music/", ""))
    }

    private fun documentUri(authority: String): Uri = mock(Uri::class.java).also { uri ->
        doReturn(authority).`when`(uri).authority
    }

    private companion object {
        const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    }
}
