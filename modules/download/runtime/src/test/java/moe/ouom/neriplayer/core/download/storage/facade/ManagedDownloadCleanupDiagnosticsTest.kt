package moe.ouom.neriplayer.core.download.storage.facade

import android.content.Context
import android.util.Log
import java.io.IOException
import moe.ouom.neriplayer.core.download.ManagedDownloadStartupRecovery
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.content.ManagedDownloadStorageDeletion
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTemporaryRoot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageTerminalCleanup
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootProviderException
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeDirectories
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ManagedDownloadCleanupDiagnosticsTest {
    @Test
    fun `failed cleanup reports the provider error type without its document or cause`() {
        val context = mock(Context::class.java)
        val access = mock(ManagedDownloadStorageDirectoryAccess::class.java)
        val reference = "content://provider/tree/music/document/private.m4a.npmeta.json"
        `when`(access.resolveRootBlocking(context)).thenAnswer {
            throw ManagedDownloadRootProviderException(reference, IOException(reference))
        }
        val recovery = ManagedDownloadStorageArtifactRecovery(
            ManagedDownloadStartupRecovery(),
            mock(ManagedDownloadTreeDirectories::class.java),
            mock(ManagedDownloadStorageDeletion::class.java),
            access,
            mock(ManagedDownloadStorageTemporaryRoot::class.java),
            mock(ManagedDownloadStorageTerminalCleanup::class.java),
            mock(ManagedDownloadSnapshotCacheStore::class.java)
        )

        ShadowLog.clear()
        val failure = StartupRecoveryResult(failedCount = 1)
        assertEquals(failure, recovery.cleanupUnfinalizedDownloadArtifacts(context))
        assertEquals(failure, recovery.cleanupPendingAudioWrites(context))

        val warnings = ShadowLog.getLogs().filter { it.type == Log.WARN && it.msg.contains("清理") }
        assertEquals(2, warnings.size)
        warnings.forEach { warning ->
            assertFalse(warning.msg.contains(reference))
            assertNull(warning.throwable)
            assertTrue(warning.msg.contains(ManagedDownloadRootProviderException::class.java.simpleName))
        }
    }
}
