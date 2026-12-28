package moe.ouom.neriplayer.core.player.download.runtime

import android.content.Context
import java.io.File
import kotlinx.coroutines.cancelAndJoin
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

internal inline fun <T> withDownloadTestContext(context: Context, block: () -> T): T {
    val environment = mock(DownloadEnvironment::class.java)
    `when`(environment.applicationContext).thenReturn(context)
    `when`(environment.instrumentationTestActive).thenReturn(true)
    val previous = DownloadHosts.replaceForTest(
        DownloadHostBindings(
            environment, mock(DownloadSourceServices::class.java), mock(DownloadLyricServices::class.java),
            mock(DownloadCredentials::class.java), mock(DownloadedPlaybackHost::class.java)
        )
    )
    return try {
        block()
    } finally {
        DownloadHosts.replaceForTest(previous)
    }
}

internal suspend fun withDefaultDownloadRoot(directory: TemporaryFolder, block: suspend (Context, File) -> Unit) {
    val harness = DownloadClearTestHarness(directory)
    val storage = ManagedDownloadStorage
    val previousUri = storage.configuredDirectoryUri()
    val previousJobs = storage.snapshotJobsForTest()
    harness.setUp()
    try {
        storage.settingsForTest().updateDirectoryUri(null)
        val root = storage.rootResolverForTest().createDefaultRoot(harness.context).dir
        block(harness.context, root)
    } finally {
        storage.snapshotCacheStoreForTest().invalidate()
        (storage.snapshotJobsForTest() - previousJobs).forEach { it.cancelAndJoin() }
        storage.settingsForTest().updateDirectoryUri(previousUri)
        harness.tearDown()
    }
}
