package moe.ouom.neriplayer.ui.screen

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadProgressClearActionContractTest {

    @Test
    fun `clear action stays disabled while durable fence is active`() {
        val source = projectFile(
            "app/src/main/java/moe/ouom/neriplayer/ui/screen/download/DownloadProgressScreen.kt"
        ).readText()
        val topBar = source.substringAfter("TopAppBar(")
            .substringBefore("when (pagePresentation)")

        assertTrue(topBar.contains("enabled = !clearFenceActive"))
        assertFalse(topBar.contains("enabled = !effectiveIsClearing"))
    }
}
