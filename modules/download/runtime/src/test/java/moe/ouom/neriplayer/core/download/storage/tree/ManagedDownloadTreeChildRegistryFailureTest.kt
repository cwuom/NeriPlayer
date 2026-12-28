package moe.ouom.neriplayer.core.download.storage.tree

import moe.ouom.neriplayer.core.download.storage.tree.cache.QueriedTreeChild
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock

class ManagedDownloadTreeChildRegistryFailureTest {
    @Test
    fun `tree child resolution does not synthesize a wrapper from a name`() {
        val child = QueriedTreeChild(
            name = "Covers",
            documentUri = mock(android.net.Uri::class.java),
            sizeBytes = 0L,
            lastModifiedMs = 0L,
            isDirectory = true
        )

        assertNull(
            resolveTreeChildDocumentFile(
                child = child,
                treeDocumentFile = { null },
                singleDocumentFile = { null }
            )
        )
    }
}
