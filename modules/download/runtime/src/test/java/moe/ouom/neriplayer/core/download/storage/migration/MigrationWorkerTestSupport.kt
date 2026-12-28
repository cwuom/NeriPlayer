package moe.ouom.neriplayer.core.download.storage.migration

import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.work.Data
import androidx.work.ProgressUpdater
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.FolderScanTestHarness
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationRequest
import moe.ouom.neriplayer.core.download.storage.migration.recovery.ManagedDownloadMigrationCheckpointStore
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

internal fun migrationWorker(
    context: Context,
    id: UUID,
    input: Data,
    attempts: Int = 0,
    onForeground: () -> Unit = {}
): ManagedDownloadMigrationWorker {
    val params = mock(WorkerParameters::class.java)
    `when`(params.id).thenReturn(id)
    `when`(params.inputData).thenReturn(input)
    `when`(params.runAttemptCount).thenReturn(attempts)
    val progress = mock<ListenableFuture<Void>>()
    `when`(progress.isDone).thenReturn(true)
    `when`(params.progressUpdater).thenReturn(ProgressUpdater { _, _, _ -> progress })
    `when`(params.foregroundUpdater).thenAnswer {
        onForeground()
        throw IllegalStateException("background only")
    }
    return ManagedDownloadMigrationWorker(context, params)
}

// 目录恢复可能在不可取消的清理阶段等待租约，调用方需要独立的截止时间
internal fun <T> runMigrationStep(block: suspend () -> T): T {
    val task = FutureTask<T> { runBlocking { block() } }
    val thread = Thread(task, "migration test").apply { isDaemon = true }
    thread.start()
    return try {
        task.get(10, TimeUnit.SECONDS)
    } catch (error: ExecutionException) {
        throw error.cause ?: error
    } finally {
        task.cancel(true)
    }
}

private fun captureWorkerEnvironment(context: Context): () -> Unit {
    val notifications = requireNotNull(context.getSystemService(NotificationManager::class.java))
    val locale = Locale.getDefault()
    val channel = ManagedDownloadMigrationWorker.WORK_NAME
    val existed = notifications.getNotificationChannel(channel) != null
    return {
        Locale.setDefault(locale)
        if (!existed) notifications.deleteNotificationChannel(channel)
    }
}

internal class MigrationWorkerTestSupport(directory: TemporaryFolder) {
    private lateinit var restoreEnvironment: () -> Unit
    private val harness = DownloadClearTestHarness(directory)
    private val previousDirectory = ManagedDownloadStorage.configuredDirectoryUri()
    private val previousProgress = ManagedDownloadStorage.migrationProgressFlow.value
    private val catalog = harness.manager.downloadedSongCatalog
    private val restoreIndex = catalog.captureIndexStateForTest()
    private val previousSongs = catalog.songs.value
    private val previousClips = catalog.legacyPreviewClips.value
    private val previousRevision = catalog.persistenceRevision()
    private val previousMetadata = catalog.metadataRevision()
    private val previousPresence = catalog.presenceVersion.value
    private val previousScan = harness.manager.catalogRefresh.scanSequence()
    private val previousGeneration = harness.manager.catalogPersistence.persistGeneration()
    private val restoreScheduledWork = harness.manager.catalogPersistence.captureScheduledWorkForTest()
    private val id = UUID.randomUUID()
    val workerId = id.toString()
    val otherId = UUID.randomUUID().toString()
    val context get() = harness.context
    val scannedCatalog get() = harness.manager.catalogRefresh.scanSequence() > previousScan
    val checkpoints by lazy { ManagedDownloadMigrationCheckpointStore(context) }

    fun setUp() {
        harness.setUp()
        restoreEnvironment = captureWorkerEnvironment(context)
        ManagedDownloadStorage.invalidateSnapshotForTest()
    }

    fun worker(input: Data = Data.EMPTY, attempts: Int = 0) =
        migrationWorker(context, id, input, attempts)

    fun beginTaskClear() = harness.beginTaskClear()

    fun tearDown() {
        try {
            harness.tearDown()
        } finally {
            restoreEnvironment()
            synchronized(catalog.mutationLock) {
                restoreIndex()
                catalog.publishSongs(previousSongs)
                catalog.updateLegacyPreviewClips(previousClips)
                catalog.restoreCountersForTest(previousRevision, previousMetadata, previousPresence)
            }
            harness.manager.catalogRefresh.restoreScanSequenceForTest(previousScan)
            harness.manager.catalogPersistence.restorePersistGenerationForTest(previousGeneration)
            restoreScheduledWork()
            ManagedDownloadStorage.endMigrationProgressSession(workerId)
            ManagedDownloadStorage.endMigrationProgressSession(otherId)
            previousProgress?.let { ManagedDownloadStorage.migrationProgressSessionForTest().restoreIfIdle(it) }
            ManagedDownloadStorage.updateConfiguredTreeUri(previousDirectory)
            checkpoints.clearCompleted(listOf(workerId, otherId))
            ManagedLibraryProcessingCoordinator.state.value.operationId?.let { operationId ->
                runBlocking { ManagedLibraryProcessingCoordinator.complete(context, operationId) }
            }
            ManagedDownloadStorage.directoryAccessForTest().clearTreeDirectoryCache()
            ManagedDownloadStorage.invalidateSnapshotForTest()
        }
    }
}

internal suspend fun FolderScanTestHarness.withMigrationWorker(
    workerContext: Context = ContextWrapper(context),
    sourceDirectory: String? = card.tree.toString(),
    targetDirectory: String? = null,
    onForeground: () -> Unit = {},
    block: suspend CoroutineScope.(ManagedDownloadMigrationWorker, ManagedDownloadMigrationCheckpointStore) -> Unit
) {
    val input = workDataOf(*listOfNotNull(
        ManagedDownloadMigrationWorker.KEY_FROM_DIRECTORY_URI to sourceDirectory,
        // 带着空的目标目录会被当成改回默认目录，和已存的请求冲突
        targetDirectory?.let { ManagedDownloadMigrationWorker.KEY_TO_DIRECTORY_URI to it }
    ).toTypedArray())
    val worker = migrationWorker(workerContext, UUID.randomUUID(), input, onForeground = onForeground)
    val store = ManagedDownloadMigrationCheckpointStore(context)
    val restoreEnvironment = captureWorkerEnvironment(context)
    val processing = ManagedLibraryProcessingCoordinator
    val scope = GlobalDownloadManager.scope.coroutineContext.job
    val previous = scope.children.toSet()
    check(store.readRequest() == null && processing.state.value.operationId == null)
    try {
        withTimeout(10_000L) { block(worker, store) }
    } finally {
        restoreEnvironment()
        scope.children.filterNot { it in previous }.toList().forEach { it.cancelAndJoin() }
        processing.state.value.operationId?.let { processing.complete(context, it) }
        store.clearRequest()
        store.clear(worker.id.toString())
    }
}

internal fun ManagedDownloadMigrationWorker.sourceRequest() = ManagedMigrationRequest(
    workId = id.toString(),
    fromDirectoryUri = inputData.getString(ManagedDownloadMigrationWorker.KEY_FROM_DIRECTORY_URI),
    toDirectoryUri = null,
    targetLabel = "",
    releasePreviousPermission = false,
    minimumSourceEntryCount = 0
)

internal class MigrationWorkerContext(base: Context) : ContextWrapper(base) {
    var onApplicationContext: () -> Unit = {}
    var onProcessingAccess: () -> Unit = {}
    var readCheckpoint: (String, String?) -> String? = { _, value -> value }

    override fun getApplicationContext(): Context {
        onApplicationContext()
        return this
    }

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        val preferences = super.getSharedPreferences(name, mode)
        if (name == "managed_library_processing") onProcessingAccess()
        if (name != ManagedDownloadMigrationCheckpointStore.PREFERENCES_NAME) return preferences
        return object : SharedPreferences by preferences {
            override fun getString(key: String, defValue: String?): String? =
                readCheckpoint(key, preferences.getString(key, defValue))
        }
    }
}
