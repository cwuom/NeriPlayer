package moe.ouom.neriplayer.core.download.storage.recovery

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootProviderException
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootUnavailableException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ManagedDownloadBackgroundRecoveryTest {
    @Test
    fun `one unreadable sidecar does not cancel other cover repairs`() = runTest {
        val failures = listOf(
            SecurityException("storage permission lost"),
            ManagedDownloadRootUnavailableException("tree"),
            ManagedDownloadRootProviderException("tree", IOException())
        )
        for (failure in failures) {
            val results = listOf("denied", "readable").map { file ->
                async {
                    tryDownloadStorageRecovery("修复下载封面") {
                        yield()
                        if (file == "denied") throw failure
                        file
                    }
                }
            }.awaitAll()

            assertEquals(listOf(null, "readable"), results)
        }
    }

    @Test
    fun `cancellation and unexpected failures still propagate`() {
        for (failure in listOf(CancellationException(), IllegalStateException())) {
            val thrown = assertThrows(failure.javaClass) {
                tryDownloadStorageRecovery<Unit>("清理未完成下载") { throw failure }
            }
            assertSame(failure, thrown)
        }
    }
}
