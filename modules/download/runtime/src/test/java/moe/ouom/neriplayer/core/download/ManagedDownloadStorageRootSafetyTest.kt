package moe.ouom.neriplayer.core.download

import android.content.Context
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootProviderException
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootUnavailableException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.emptyDownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.storage.operation.resolveUsesDocumentTreeSafely

class ManagedDownloadStorageRootSafetyTest {

    @Test
    fun `storage owner hooks return the shared instances`() {
        val settings = ManagedDownloadStorage.settingsForTest()
        val directories = ManagedDownloadStorage.treeDirectoriesForTest()
        val resolver = ManagedDownloadStorage.rootResolverForTest()
        val progress = ManagedDownloadStorage.migrationProgressSessionForTest()

        assertSame(settings, ManagedDownloadStorage.settingsForTest())
        assertSame(directories, ManagedDownloadStorage.treeDirectoriesForTest())
        assertSame(resolver, ManagedDownloadStorage.rootResolverForTest())
        assertSame(progress, ManagedDownloadStorage.migrationProgressSessionForTest())
    }

    @Test
    fun `persisting the selected directory again preserves its rebuilt snapshot`() {
        val previousUri = ManagedDownloadStorage.configuredDirectoryUri()
        val context = mock(Context::class.java).apply {
            `when`(applicationContext).thenReturn(this)
        }
        val selectedUri = "content://provider/tree/selected"
        val snapshot = emptyDownloadLibrarySnapshot()

        try {
            ManagedDownloadStorage.updateConfiguredTreeUri(selectedUri)
            assertTrue(ManagedDownloadStorage.isConfiguredDirectoryUri(selectedUri))
            assertFalse(ManagedDownloadStorage.isConfiguredDirectoryUri("content://provider/tree/other"))
            ManagedDownloadStorage.snapshotCacheStoreForTest().putSnapshot(context, "tree:selected", snapshot)

            ManagedDownloadStorage.updateConfiguredTreeUri(selectedUri)
            ManagedDownloadStorage.updateCustomDirectoryUri(selectedUri)

            assertSame(snapshot, ManagedDownloadStorage.snapshotCacheStoreForTest().peekSnapshot())

            ManagedDownloadStorage.updateCustomDirectoryUri("content://provider/tree/other")
            assertNull(ManagedDownloadStorage.snapshotCacheStoreForTest().peekSnapshot())
        } finally {
            ManagedDownloadStorage.updateConfiguredTreeUri(previousUri)
            ManagedDownloadStorage.snapshotCacheStoreForTest().invalidate()
        }
    }

    @Test
    fun `unconfigured root does not probe and stays on private root`() {
        var probed = false

        val usesTree = resolveUsesDocumentTreeSafely(null) {
            probed = true
            true
        }

        assertFalse(usesTree)
        assertFalse(probed)
    }

    @Test
    fun `resolved tree root keeps the SAF sidecar path`() {
        assertTrue(
            resolveUsesDocumentTreeSafely(
                configuredDirectoryUri = "content://provider/tree/root",
                resolveRoot = { true }
            )
        )
    }

    @Test
    fun `provider failure keeps SAF mode instead of falling back to private root`() {
        val providerFailure = ManagedDownloadRootProviderException(
            reference = "content://provider/tree/root",
            cause = IllegalStateException("provider returned null document cursor")
        )

        assertTrue(
            resolveUsesDocumentTreeSafely(
                configuredDirectoryUri = "content://provider/tree/root",
                resolveRoot = { throw providerFailure }
            )
        )
    }

    @Test
    fun `ordinary root failure keeps SAF mode instead of falling back to private root`() {
        assertTrue(
            resolveUsesDocumentTreeSafely(
                configuredDirectoryUri = "content://provider/tree/root",
                resolveRoot = { throw IllegalStateException("root unavailable") }
            )
        )
    }

    @Test
    fun `permission loss keeps SAF mode so writes do not switch roots`() {
        assertTrue(
            resolveUsesDocumentTreeSafely(
                configuredDirectoryUri = "content://provider/tree/root",
                resolveRoot = {
                    throw ManagedDownloadRootUnavailableException(
                        "content://provider/tree/root"
                    )
                }
            )
        )
    }

    @Test
    fun `cancellation is propagated to the caller`() {
        val cancellation = CancellationException("cancelled")

        val thrown = assertThrows(CancellationException::class.java) {
            resolveUsesDocumentTreeSafely(
                configuredDirectoryUri = "content://provider/tree/root",
                resolveRoot = { throw cancellation }
            )
        }

        assertSame(cancellation, thrown)
    }
}
