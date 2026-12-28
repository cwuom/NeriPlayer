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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.catalog.captureCatalogForTest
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

internal suspend fun <T> runMigrationStep(block: suspend () -> T): T = supervisorScope {
    val worker = async(Dispatchers.IO) { block() }
    try {
        withTimeout(10_000L) { worker.await() }
    } finally {
        // 迁移退出时仍要刷盘和释放目录租约，必须等它结束才能关闭数据库
        withContext(NonCancellable) { worker.cancelAndJoin() }
    }
}

internal class MigrationProcessingContext(base: Context) : ContextWrapper(base) {
    private val preferencesName = "managed_library_processing_${UUID.randomUUID()}"

    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        super.getSharedPreferences(if (name == "managed_library_processing") preferencesName else name, mode)

    suspend fun clearProcessing() {
        val owned = getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        try {
            owned.getString("operation_id", null)?.let { ManagedLibraryProcessingCoordinator.complete(this, it) }
        } finally {
            deleteSharedPreferences(preferencesName)
        }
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
    private val restoreCatalog = captureCatalogForTest()
    private val previousScan = harness.manager.catalogRefresh.scanSequence()
    private val id = UUID.randomUUID()
    val workerId = id.toString()
    val otherId = UUID.randomUUID().toString()
    val context by lazy { MigrationProcessingContext(harness.context) }
    val scannedCatalog get() = harness.manager.catalogRefresh.scanSequence() > previousScan
    val checkpoints by lazy { ManagedDownloadMigrationCheckpointStore(context) }

    fun setUp() {
        harness.setUp()
        restoreEnvironment = captureWorkerEnvironment(context)
        check(ManagedLibraryProcessingCoordinator.state.value.operationId == null)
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
            restoreCatalog()
            ManagedDownloadStorage.endMigrationProgressSession(workerId)
            ManagedDownloadStorage.endMigrationProgressSession(otherId)
            previousProgress?.let { ManagedDownloadStorage.migrationProgressSessionForTest().restoreIfIdle(it) }
            ManagedDownloadStorage.updateConfiguredTreeUri(previousDirectory)
            checkpoints.clearCompleted(listOf(workerId, otherId))
            runBlocking { context.clearProcessing() }
            ManagedDownloadStorage.directoryAccessForTest().clearTreeDirectoryCache()
            ManagedDownloadStorage.invalidateSnapshotForTest()
        }
    }
}

internal suspend fun FolderScanTestHarness.withMigrationWorker(
    workerContext: Context = migrationContext,
    pausePendingRecovery: Boolean = false,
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
    val slot = GlobalDownloadManager.startupRecoveryState.pendingDownloadRecoverySlot
    if (pausePendingRecovery) check(slot.tryLock())
    try {
        withTimeout(10_000L) { block(worker, store) }
    } finally {
        val jobs = scope.children.filterNot { it in previous }.toList()
        try {
            jobs.forEach { it.cancel() }
        } finally {
            if (pausePendingRecovery) slot.unlock()
        }
        withContext(NonCancellable) {
            jobs.forEach { it.join() }
            restoreEnvironment()
            migrationContext.clearProcessing()
            store.clearRequest()
            store.clear(worker.id.toString())
        }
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
