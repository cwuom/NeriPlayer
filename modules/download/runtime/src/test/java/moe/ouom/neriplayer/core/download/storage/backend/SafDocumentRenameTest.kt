package moe.ouom.neriplayer.core.download.storage.backend

import android.app.Application
import android.provider.DocumentsContract
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import moe.ouom.neriplayer.data.model.download.storage.StorageTarget
import moe.ouom.neriplayer.data.model.download.storage.StorageWriteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 安卓 9 改名成功却报文件不存在时，下载到自选目录也要能完成 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class SafDocumentRenameTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var card: PieDocumentsProvider

    @Before
    fun insertCard() {
        card = PieDocumentsProvider.insert(temporary.newFolder("card"))
    }

    private fun rename(path: String, displayName: String) =
        SafDocumentRename.rename(context.contentResolver, card.document(path), displayName)

    @Test
    fun `the system reports a finished rename as a missing file`() {
        card.file("song.tmp").writeText("music")

        assertThrows(FileNotFoundException::class.java) {
            DocumentsContract.renameDocument(context.contentResolver, card.document("song.tmp"), "song.flac")
        }

        assertEquals(listOf("song.flac"), card.file("").list().orEmpty().toList())
    }

    @Test
    fun `a finished rename returns the new document`() {
        card.file("song.tmp").writeText("music")

        assertEquals(card.document("lulu. - Mrs. GREEN APPLE.flac"), rename("song.tmp", "lulu. - Mrs. GREEN APPLE.flac"))

        assertEquals("music", card.file("lulu. - Mrs. GREEN APPLE.flac").readText())
    }

    @Test
    fun `a finished rename on a drive apps cannot see returns the new document`() {
        card.visible = false
        card.file("song.tmp").writeText("music")

        assertEquals(card.document("song.flac"), rename("song.tmp", "song.flac"))

        assertEquals("music", card.file("song.flac").readText())
    }

    @Test
    fun `a taken name returns the numbered document the system created`() {
        card.file("song.flac").writeText("other")
        card.file("song (1).flac").writeText("another")
        card.file("song.tmp").writeText("music")

        assertEquals(card.document("song (2).flac"), rename("song.tmp", "song.flac"))

        assertEquals("other", card.file("song.flac").readText())
        assertEquals("music", card.file("song (2).flac").readText())
    }

    @Test
    fun `the last number the system allows is accepted`() {
        card.file("song.flac").writeText("other")
        (1..31).forEach { card.file("song ($it).flac").writeText("other") }
        card.file("song.tmp").writeText("music")

        assertEquals(card.document("song (32).flac"), rename("song.tmp", "song.flac"))

        assertEquals("music", card.file("song (32).flac").readText())
    }

    @Test
    fun `names without extension and hidden names are found again`() {
        card.file("a.tmp").writeText("a")
        card.file("b.tmp").writeText("b")

        assertEquals(card.document(".nomedia"), rename("a.tmp", ".nomedia"))
        assertEquals(card.document("cover"), rename("b.tmp", "cover"))
    }

    @Test
    fun `a rename that never happened stays a failure`() {
        card.file("song.tmp").writeText("music")
        card.renameFails = true

        assertThrows(FileNotFoundException::class.java) { rename("song.tmp", "song.flac") }

        assertEquals("music", card.file("song.tmp").readText())
    }

    @Test
    fun `a foreign file under the expected name is not taken for the renamed one`() {
        card.file("song.tmp").writeText("music")
        // 推算之后卡被别的程序动过：原文件没了，目标名字下是别人的文件
        card.beforeRename = {
            card.file("song.tmp").delete()
            card.file("song.flac").writeText("someone else's file")
        }

        assertThrows(FileNotFoundException::class.java) { rename("song.tmp", "song.flac") }

        assertEquals("someone else's file", card.file("song.flac").readText())
    }

    @Test
    fun `an equal file that takes the name at the last moment is not mistaken for ours`() {
        card.file("song.tmp").writeText("music")
        card.beforeRename = {
            card.file("song.flac").writeText("other")
            card.file("song.flac").setLastModified(card.file("song.tmp").lastModified())
        }

        assertThrows(FileNotFoundException::class.java) { rename("song.tmp", "song.flac") }

        assertEquals("music", card.file("song (1).flac").readText())
        assertEquals("other", card.file("song.flac").readText())
    }

    @Test
    fun `a permission problem while checking keeps the answer of the system`() {
        card.file("song.tmp").writeText("music")
        card.beforeRename = { card.queriesDenied = true }

        assertThrows(FileNotFoundException::class.java) { rename("song.tmp", "song.flac") }
    }

    @Test
    fun `a file is left alone when the system would store another name`() {
        card.file("song.tmp").writeText("music")
        var asked = false
        card.beforeRename = { asked = true }

        assertThrows(IllegalStateException::class.java) { rename("song.tmp", "a\tb.flac") }
        assertThrows(IllegalStateException::class.java) { rename("song.tmp", "长".repeat(100) + ".flac") }

        assertFalse("系统不该收到这次改名", asked)
        assertEquals(listOf("song.tmp"), card.file("").list().orEmpty().toList())
    }

    @Test
    @Config(sdk = [29])
    fun `other Android versions keep the answer of the system`() {
        card.file("song.tmp").writeText("music")

        assertThrows(FileNotFoundException::class.java) { rename("song.tmp", "song.flac") }
    }

    @Test
    fun `writing and replacing a file in the chosen folder works`() {
        writeAndReplace("song.flac.npmeta.json")
    }

    @Test
    fun `a song whose name sounds like an error message is written and replaced too`() {
        writeAndReplace("Access Denied.flac.npmeta.json")
    }

    @Test
    @Config(sdk = [29])
    fun `a song whose name sounds like an error message is replaced on other Android versions too`() {
        card.renameWorks = true
        writeAndReplace("Permission Denied.flac.npmeta.json")
    }

    @Test
    fun `a failed temporary rename restores the original file from its backup`() = runBlocking {
        val target = StorageTarget.SafTarget(StorageReference.SafRef(card.folder), "song.mp3", "audio/mpeg")
        card.file("song.mp3").writeText("original")
        card.renameWorks = true
        var failedAfterBackup = false
        card.beforeRename = {
            if (card.file(".song.mp3.backup").exists()) {
                failedAfterBackup = true
                card.beforeRename = {}
                throw FileNotFoundException("temporary rename failed")
            }
        }

        val result = SafStorageBackend(context, Dispatchers.Unconfined).writeRecoverable(target) {
            it.write("replacement".toByteArray())
        }

        assertTrue(failedAfterBackup)
        assertTrue("$result", result is StorageWriteResult.ProviderFailure)
        assertEquals(listOf("song.mp3"), card.file("").list().orEmpty().toList())
        assertEquals("original", card.file("song.mp3").readText())
    }

    @Test
    fun `the next write restores a lone backup before replacing the target`() = runBlocking {
        val target = StorageTarget.SafTarget(StorageReference.SafRef(card.folder), "song.mp3", "audio/mpeg")
        card.file(".song.mp3.backup").writeText("original")
        card.renameWorks = true
        var restoredContent: String? = null
        card.beforeRename = {
            val current = card.file("song.mp3")
            if (current.isFile) restoredContent = current.readText()
        }

        val result = SafStorageBackend(context, Dispatchers.Unconfined).writeRecoverable(target) {
            it.write("replacement".toByteArray())
        }

        assertEquals("original", restoredContent)
        assertTrue("$result", result is StorageWriteResult.Written)
        assertEquals(listOf("song.mp3"), card.file("").list().orEmpty().toList())
        assertEquals("replacement", card.file("song.mp3").readText())
    }

    private fun writeAndReplace(name: String) = runBlocking {
        val backend = SafStorageBackend(context, Dispatchers.Unconfined)
        val target = StorageTarget.SafTarget(StorageReference.SafRef(card.folder), name, "application/json")

        val created = backend.writeRecoverable(target) { it.write("first".toByteArray()) }
        val replaced = backend.writeRecoverable(target) { it.write("second".toByteArray()) }

        assertTrue("$created", created is StorageWriteResult.Written)
        assertTrue("$replaced", replaced is StorageWriteResult.Written)
        assertEquals(listOf(name), card.file("").list().orEmpty().toList())
        assertEquals("second", card.file(name).readText())
    }
}
