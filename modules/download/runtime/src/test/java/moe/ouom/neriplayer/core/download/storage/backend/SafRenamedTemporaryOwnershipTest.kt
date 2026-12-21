package moe.ouom.neriplayer.core.download.storage.backend

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 替换失败后，自己的文档删掉以后才看目标名：空着才把备份改回原名，
 * 被占或列不完整时备份另存，并告诉上层这个目标归属不明
 */
class SafRenamedTemporaryOwnershipTest {
    @Test
    fun `a free target name gets the backup back`() {
        assertEquals(
            SafReplacementRestorePlan(restoreBackup = true, quarantineBackup = false, unresolved = false),
            planSafReplacementRestore(hasBackup = true, targetName = SafTargetNameState.Free)
        )
    }

    @Test
    fun `a taken or unknown target name never gets the backup renamed onto it`() {
        listOf(SafTargetNameState.Taken, SafTargetNameState.Unknown).forEach { state ->
            val plan = planSafReplacementRestore(hasBackup = true, targetName = state)
            assertFalse(plan.restoreBackup)
            assertTrue(plan.quarantineBackup)
            assertTrue(plan.unresolved)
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
