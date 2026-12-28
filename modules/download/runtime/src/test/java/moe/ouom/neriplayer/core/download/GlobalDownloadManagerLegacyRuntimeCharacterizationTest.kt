package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.sourceFamilyFile
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 固定运行时清理前下载管理器调用链的关键行为
 */
class GlobalDownloadManagerLegacyRuntimeCharacterizationTest {
    @Test
    fun `cancel runtime does not retain the legacy cancelled artifact recovery branch`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()

        assertFalse(
            "cancel must use the operation-owned cleanup path only",
            source.contains("recoverCancelledArtifacts") ||
                source.contains("scheduleCancelledArtifactRecovery") ||
                source.contains("recoverUnfinalizedDownloadArtifact")
        )
    }
}
