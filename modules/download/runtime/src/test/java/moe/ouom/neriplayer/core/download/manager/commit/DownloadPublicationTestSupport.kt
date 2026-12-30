package moe.ouom.neriplayer.core.download.manager.commit

import android.content.Context
import java.io.File
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadReferenceOwnership
import moe.ouom.neriplayer.core.download.storage.recovery.PersistentTerminalTemporaryWriteCleanupJournal
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferenceRegistry
import moe.ouom.neriplayer.core.player.download.ownership.AudioDownloadReferences
import moe.ouom.neriplayer.data.identity.stableKey
import org.junit.rules.TemporaryFolder

internal fun clearTemporaryWriteJournal(context: Context, directory: File) {
    temporaryWriteEntries(context).filter { it.root.identity == directory.absolutePath }.forEach {
        check(PersistentTerminalTemporaryWriteCleanupJournal.consume(context, it))
    }
}

internal class DownloadPublicationTestSupport(directory: TemporaryFolder) {
    private val harness = DownloadClearTestHarness(directory)
    private val settings = ManagedDownloadStorage.settingsForTest()
    private val previousDirectory = settings.configuredDirectoryUri
    private val previousJobs = ManagedDownloadStorage.snapshotJobsForTest()
    val manager get() = harness.manager
    val context get() = harness.context
    val fixture get() = harness.fixture
    val artifacts get() = fixture.database.managedDownloadArtifactDao()
    val song = testSong(8241L).copy(durationMs = 2_000L)
    val key = song.stableKey()
    val operation = request(song)
    val operations = AudioDownloadOperationRegistry(AudioDownloadReferenceOwnership())
    val registry = AudioDownloadReferenceRegistry(retentionMs = 60_000L, maxEntries = 8)
    val references = AudioDownloadReferences(operations, registry)
    val playbackAudio get() = registry.peekCompletedAudioReference(song)

    fun setUp() {
        harness.setUp()
        settings.updateDirectoryUri(null)
    }

    fun audioFile(name: String): File =
        File(ManagedDownloadStorage.rootResolverForTest().createDefaultRoot(context).dir, name)

    fun tearDown() {
        try {
            clearTemporaryWriteJournal(context, ManagedDownloadStorage.rootResolverForTest().createDefaultRoot(context).dir)
            ManagedDownloadStorage.invalidateSnapshotForTest()
            runBlocking {
                (ManagedDownloadStorage.snapshotJobsForTest() - previousJobs).forEach { it.cancelAndJoin() }
            }
        } finally {
            settings.updateDirectoryUri(previousDirectory)
            ManagedDownloadStorage.directoryAccessForTest().clearTreeDirectoryCache()
            harness.tearDown()
        }
    }
}
