package moe.ouom.neriplayer.core.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ManagedDownloadMigrationBackupProgressTest : ManagedDownloadStorageMigrationCompatTestSupport() {
    @get:Rule
    val directory = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val updates = mutableListOf<MigrationProgress>()

    @Test
    fun `cleanup counts a backup that is already gone`() = runBlocking {
        val backup = File(directory.root, "old.mp3")

        val result = cleanReplacementBackup(context, directory.root, backup, updates)

        assertEquals(0, result.failedFiles)
        assertEquals(backup.name, updates.first().currentFileName)
        assertEquals(1, updates.first().cleanupFilesTotal)
        assertEquals(0, updates.first().cleanupFilesProcessed)
        assertEquals(1, updates.last().cleanupFilesProcessed)
    }

    @Test
    fun `deleting a backup finishes its cleanup progress`() = runBlocking {
        val backup = directory.newFile("old.mp3").apply { writeText("original") }

        val result = cleanReplacementBackup(context, directory.root, backup, updates)

        assertEquals(0, result.failedFiles)
        assertFalse(backup.exists())
        assertEquals(1, updates.last().cleanupFilesTotal)
        assertEquals(1, updates.last().cleanupFilesProcessed)
        assertEquals(backup.absolutePath, updates.last().currentFileName)
    }

    @Test
    fun `an unreadable folder keeps the backup and reports the failed cleanup`() = runBlocking {
        val backup = directory.newFile("old.mp3")
        val unreadable = object : File(directory.root.absolutePath) {
            override fun listFiles(): Array<File>? = null
        }

        val result = cleanReplacementBackup(context, unreadable, backup, updates)

        assertEquals(1, result.failedFiles)
        assertEquals(1, result.retryableFailedFiles)
        assertTrue(backup.exists())
        assertTrue(updates.isNotEmpty())
        assertEquals(backup.name, updates.first().currentFileName)
        assertEquals(0, updates.first().cleanupFilesProcessed)
        assertEquals(1, updates.last().cleanupFilesTotal)
        assertEquals(1, updates.last().cleanupFilesProcessed)
    }
}
