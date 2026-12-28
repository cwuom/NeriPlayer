package moe.ouom.neriplayer.core.download.manager.commit

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.DownloadExecutionHostTestSupport.StatefulSharedPreferences
import moe.ouom.neriplayer.core.download.manager.state.TerminalTemporaryWriteCleanupState
import moe.ouom.neriplayer.core.download.manager.wiring.buildDownloadExistingAudio
import moe.ouom.neriplayer.core.download.storage.recovery.PersistentTerminalTemporaryWriteCleanupJournal
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupJournalSnapshot
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupRoot
import moe.ouom.neriplayer.core.download.storage.recovery.TerminalTemporaryWriteCleanupRootType
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators

internal fun temporaryWriteEntries(context: Context) =
    when (val snapshot = PersistentTerminalTemporaryWriteCleanupJournal.snapshot(context)) {
        is TerminalTemporaryWriteCleanupJournalSnapshot.Available -> snapshot.entries
        is TerminalTemporaryWriteCleanupJournalSnapshot.Unavailable -> error(snapshot.reason)
    }

internal class TerminalCleanupFixture(base: Context, scope: CoroutineScope) {
    private val rejectWrite = AtomicBoolean()
    private val storage = StatefulSharedPreferences()
    private val preferences = object : SharedPreferences by storage {
        override fun edit(): SharedPreferences.Editor {
            val editor = storage.edit()
            return object : SharedPreferences.Editor by editor {
                override fun commit() = !rejectWrite.getAndSet(false) && editor.commit()
            }
        }
    }
    val context: Context = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            if (name == "terminal_temporary_write_cleanup_v1") preferences else super.getSharedPreferences(name, mode)
    }
    val state = TerminalTemporaryWriteCleanupState()
    private val audio = buildAudioDownloadCollaborators()
    private val manager = GlobalDownloadManager
    val artifacts = DownloadCommitArtifacts(
        scope, audio.references, manager.cancellationRecovery, manager.downloadCancellation,
        manager.downloadedAudioMetadataStore, manager.executionState, manager.managedDownloadArtifactCoordinator,
        manager.taskStore, state, buildDownloadExistingAudio(audio, manager.catalogPlayback)
    )

    fun record(root: String = context.filesDir.absolutePath, failFirstCommit: Boolean = false) {
        val directory = TerminalTemporaryWriteCleanupRoot(TerminalTemporaryWriteCleanupRootType.FILE, root)
        check(PersistentTerminalTemporaryWriteCleanupJournal.enqueue(context, directory, listOf("song.mp3")))
        rejectWrite.set(failFirstCommit)
    }

    fun pendingNames(): List<String> = temporaryWriteEntries(context).flatMap { it.targetNames }

    suspend fun awaitCleanup() {
        yield()
        state.currentJob?.join()
    }
}
