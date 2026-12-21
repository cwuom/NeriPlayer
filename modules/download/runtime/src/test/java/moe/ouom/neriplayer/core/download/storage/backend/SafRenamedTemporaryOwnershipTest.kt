package moe.ouom.neriplayer.core.download.storage.backend

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 替换失败后，自己的文档删掉以后才看目标名：空着才把备份改回原名，
 * 被占或列不完整时备份另存，并告诉上层这个目标归属不明
 */
@RunWith(RobolectricTestRunner::class)
class SafRenamedTemporaryOwnershipTest {
    @Test
    fun `a free target name gets the backup back`() {
        assertEquals(
            SafReplacementRestorePlan(restoreBackup = true, quarantineBackup = false, unresolved = false),
            planSafReplacementRestore(hasBackup = true, targetName = SafTargetNameState.Free)
        )
    }

    @Test
    fun `a taken target name never gets the backup renamed onto it`() {
        val plan = planSafReplacementRestore(hasBackup = true, targetName = SafTargetNameState.Taken)
        assertFalse(plan.restoreBackup)
        assertTrue(plan.quarantineBackup)
        assertFalse(plan.protectBackup)
        assertTrue(plan.unresolved)
    }

    @Test
    fun `an unreadable listing keeps the backup under its name and protects it for a later restore`() {
        val plan = planSafReplacementRestore(hasBackup = true, targetName = SafTargetNameState.Unknown)
        assertFalse(plan.restoreBackup)
        assertFalse(plan.quarantineBackup)
        assertTrue(plan.protectBackup)
        assertTrue(plan.unresolved)
    }

    @Test
    fun `protected backups survive a restart and are released after restore`() {
        val dir = java.nio.file.Files.createTempDirectory("saf-protected").toFile()
        try {
            val file = java.io.File(dir, "saf-protected-backups.txt")
            val uri = android.net.Uri.parse("content://p/tree/t/document/.song.mp3.backup")
            val other = android.net.Uri.parse("content://p/tree/t/document/.b.mp3.backup")
            SafProtectedBackupStore(file).apply { protect(uri); protect(other); protect(uri) }
            val reopened = SafProtectedBackupStore(file)
            assertTrue(reopened.isProtected(uri))
            assertTrue(reopened.isProtected(other))
            reopened.release(uri)
            assertFalse(SafProtectedBackupStore(file).isProtected(uri))
            assertTrue(SafProtectedBackupStore(file).isProtected(other))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a new file whose name got taken is still reported as unresolved`() {
        val plan = planSafReplacementRestore(hasBackup = false, targetName = SafTargetNameState.Taken)
        assertFalse(plan.restoreBackup)
        assertFalse(plan.quarantineBackup)
        assertTrue(plan.unresolved)
    }

    @Test
    fun `unresolved replacement is found through wrapped causes`() {
        val wrapped = IOException("文件写入失败", SafReplacementUnresolvedException("x"))
        val outer = IllegalStateException("outer", wrapped)
        assertTrue(outer.hasUnresolvedSafReplacement())
        val suppressed = IllegalStateException("other").apply { addSuppressed(wrapped) }
        assertTrue(suppressed.hasUnresolvedSafReplacement())
        assertFalse(IOException("plain").hasUnresolvedSafReplacement())
    }
}
