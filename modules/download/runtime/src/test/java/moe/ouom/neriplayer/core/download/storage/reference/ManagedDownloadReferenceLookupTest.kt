package moe.ouom.neriplayer.core.download.storage.reference

import android.content.Context
import java.io.FileNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

class ManagedDownloadReferenceLookupTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `only an explicit missing provider failure can mark reference missing`() {
        assertTrue(
            ManagedDownloadReferenceLookup.canMarkMissing(
                ManagedDownloadReferenceLookup.Result.Missing
            )
        )
        assertFalse(
            ManagedDownloadReferenceLookup.canMarkMissing(
                ManagedDownloadReferenceLookup.Result.ProviderFailure(
                    IllegalStateException("provider unavailable")
                )
            )
        )
        assertFalse(
            ManagedDownloadReferenceLookup.canMarkMissing(
                ManagedDownloadReferenceLookup.Result.PermissionLost(
                    SecurityException("permission revoked")
                )
            )
        )
    }

    @Test
    fun `file not found is missing while an arbitrary io failure is not`() {
        assertTrue(
            ManagedDownloadReferenceLookup.isMissingFailure(
                FileNotFoundException("missing document")
            )
        )
        assertFalse(
            ManagedDownloadReferenceLookup.isMissingFailure(
                IllegalStateException("provider returned an empty cursor")
            )
        )
    }

    @Test
    fun `permission file not found remains permission lost`() {
        val error = FileNotFoundException("provider permission denied")
        val result = ManagedDownloadReferenceLookup.classifyFailure(error)

        assertTrue(result is ManagedDownloadReferenceLookup.Result.PermissionLost)
        assertEquals(error, (result as ManagedDownloadReferenceLookup.Result.PermissionLost)
            .cause.cause)
    }

    @Test
    fun `arbitrary file not found remains provider failure`() {
        val error = FileNotFoundException("provider temporarily unavailable")
        val result = ManagedDownloadReferenceLookup.classifyFailure(error)

        assertTrue(result is ManagedDownloadReferenceLookup.Result.ProviderFailure)
        assertEquals(error, (result as ManagedDownloadReferenceLookup.Result.ProviderFailure)
            .cause)
    }

    @Test
    fun `media store no item file not found is missing evidence`() {
        val error = FileNotFoundException(
            "No item at content://media/external_primary/file/77447"
        )

        assertTrue(ManagedDownloadReferenceLookup.isMissingFailure(error))
        assertEquals(
            ManagedDownloadReferenceLookup.Result.Missing,
            ManagedDownloadReferenceLookup.classifyFailure(error)
        )
    }

    @Test
    fun `a readable file is present with its size and a deleted one is missing without a size`() {
        val context = mock(Context::class.java)
        val audio = temporaryFolder.newFile("song.flac").apply { writeBytes(ByteArray(128)) }
        val present = ManagedDownloadReferenceLookup.inspectWithSize(context, audio.absolutePath)
        assertEquals(ManagedDownloadReferenceLookup.Observation(ManagedDownloadReferenceLookup.Result.Present, 128L), present)

        assertTrue(audio.delete())
        val missing = ManagedDownloadReferenceLookup.inspectWithSize(context, audio.absolutePath)
        assertEquals(ManagedDownloadReferenceLookup.Observation(ManagedDownloadReferenceLookup.Result.Missing, null), missing)
    }

    @Test
    fun `an empty reference says nothing about the song file`() {
        val result = ManagedDownloadReferenceLookup.inspect(mock(Context::class.java), " ")

        assertEquals(ManagedDownloadReferenceLookup.Result.OutOfScope, result)
        assertFalse(ManagedDownloadReferenceLookup.canMarkMissing(result))
    }
}
