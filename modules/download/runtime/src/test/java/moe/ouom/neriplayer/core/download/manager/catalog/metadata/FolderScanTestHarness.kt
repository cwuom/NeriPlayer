package moe.ouom.neriplayer.core.download.manager.catalog.metadata

import android.content.Context
import android.content.Intent
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublicationPort
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogRefreshState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.reconcile.ManagedLibraryReconciler
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.backend.PieDocumentsProvider
import moe.ouom.neriplayer.core.download.storage.migration.MigrationProcessingContext
import moe.ouom.neriplayer.data.local.database.entity.ManagedDownloadArtifactEntity
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import org.json.JSONObject
import org.junit.rules.TemporaryFolder

/**
 * 用真实目录跑真实的整库扫描：默认下载目录和一张授权过的 SD 卡，两边可以随时切换
 *
 * 下载列表和合并状态都是自己的一份，不会带到别的测试里
 */
internal class FolderScanTestHarness(directory: TemporaryFolder) {
    private val clearHarness = DownloadClearTestHarness(directory)
    private val temporary = directory
    private val previousDirectory = ManagedDownloadStorage.settingsForTest().configuredDirectoryUri
    private val previousJobs = ManagedDownloadStorage.snapshotJobsForTest()
    private val manager get() = clearHarness.manager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val afterListing = AtomicReference<(() -> Unit)?>()
    private val beforeScanEnds = AtomicReference<(() -> Unit)?>()
    private val refresh = DownloadCatalogRefreshState()
    private var previousGrant = 0

    val catalog = DownloadedSongCatalogState()
    val context: Context get() = clearHarness.context
    private val processing = lazy { MigrationProcessingContext(context) }
    val migrationContext by processing
    val fixture get() = clearHarness.fixture

    lateinit var card: PieDocumentsProvider
        private set

    val defaultFolder: File
        get() = ManagedDownloadStorage.rootResolverForTest().createDefaultRoot(context).dir

    val songNames: List<String> get() = catalog.songs.value.map(DownloadedSong::name)

    val publication by lazy {
        DownloadCatalogPublication(
            scope = scope,
            downloadedSongCatalog = catalog,
            downloadedSongDeletes = manager.downloadedSongDeletes,
            catalogPersistence = DownloadCatalogPersistenceState(),
            downloadedSongCatalogStore = manager.downloadedSongCatalogStore,
            port = PublicationPort()
        )
    }

    private val scan by lazy {
        DownloadCatalogScan(
            scope = scope,
            catalogPersistence = DownloadCatalogPersistenceState(),
            catalogPublication = publication,
            catalogRefresh = refresh,
            downloadedSongBuildDispatcher = manager.downloadedSongBuildDispatcher,
            downloadedSongBuilder = manager.downloadedSongBuilder,
            downloadedSongCatalog = catalog,
            downloadedSongCatalogStore = manager.downloadedSongCatalogStore,
            downloadedSongDeletes = manager.downloadedSongDeletes,
            managedDownloadArtifactCoordinator = manager.managedDownloadArtifactCoordinator,
            managedLibraryReconciler = ManagedLibraryReconciler(),
            port = ScanPort()
        )
    }

    fun setUp() {
        clearHarness.setUp()
        card = PieDocumentsProvider.insert(temporary.newFolder("card"))
        context.contentResolver.persistedUriPermissions.firstOrNull { it.uri == card.tree }?.let {
            if (it.isReadPermission) previousGrant = previousGrant or Intent.FLAG_GRANT_READ_URI_PERMISSION
            if (it.isWritePermission) previousGrant = previousGrant or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        }
        context.contentResolver.takePersistableUriPermission(
            card.tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        useDefaultFolder()
        ManagedDownloadStorage.invalidateSnapshotForTest()
    }

    fun tearDown() {
        try {
            runBlocking {
                scope.coroutineContext.job.cancelAndJoin()
                ManagedDownloadStorage.updateConfiguredTreeUri(previousDirectory)
                ManagedDownloadStorage.invalidateSnapshotForTest()
                (ManagedDownloadStorage.snapshotJobsForTest() - previousJobs).forEach { it.cancelAndJoin() }
            }
            card.afterListing = {}
            card.beforeCreate = {}
            revokeCardPermission()
            if (previousGrant != 0) context.contentResolver.takePersistableUriPermission(card.tree, previousGrant)
            ManagedDownloadStorage.directoryAccessForTest().clearTreeDirectoryCache()
            ManagedDownloadStorage.invalidateSnapshotForTest()
        } finally {
            try {
                clearHarness.tearDown()
            } finally {
                if (processing.isInitialized()) runBlocking { migrationContext.clearProcessing() }
            }
        }
    }

    fun beginTaskClear() = clearHarness.beginTaskClear()

    fun useDefaultFolder() = ManagedDownloadStorage.updateConfiguredTreeUri(null)

    fun useCard() = ManagedDownloadStorage.updateConfiguredTreeUri(card.tree.toString())

    fun revokeCardPermission() {
        val resolver = context.contentResolver
        if (resolver.persistedUriPermissions.any { it.uri == card.tree }) {
            resolver.releasePersistableUriPermission(
                card.tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
    }

    suspend fun rootKey(): String = ManagedDownloadStorage.currentSnapshotRootKey(context)

    suspend fun scan(forceRefresh: Boolean = true): ManagedLibraryRefreshOutcome =
        scan.scanLocalFilesAwaitImpl(context, forceRefresh)

    /** 立刻登记这次扫描请求，结果以后再取 */
    fun requestScan(): Deferred<ManagedLibraryRefreshOutcome> =
        scope.async(start = CoroutineStart.UNDISPATCHED) { scan() }

    /** 下一遍扫描列完目录、还没发布结果时执行一次 */
    fun onceListed(action: () -> Unit) = afterListing.set(action)

    /** 下一遍扫描已经得出结果、任务还没退出时执行一次 */
    fun beforeNextScanEnds(action: () -> Unit) = onceListed { beforeScanEnds.set(action) }

    fun storeSong(folder: File, name: String) {
        folder.mkdirs()
        songFiles(folder, name).let { (audio, metadata) ->
            audio.writeBytes(ByteArray(64))
            metadata.writeText(
                JSONObject()
                    .put("stableKey", "$name|netease|")
                    .put("name", name)
                    .put("artist", "Artist")
                    .put("downloadFinalized", true)
                    .toString()
            )
        }
    }

    fun songFiles(folder: File, name: String): List<File> =
        listOf(File(folder, "$name.mp3"), File(folder, "$name.mp3$METADATA_SUFFIX"))

    suspend fun recordArtifact(rootKey: String, stableKey: String) {
        clearHarness.fixture.database.managedDownloadArtifactDao().upsertAll(
            listOf(
                ManagedDownloadArtifactEntity(
                    rootKey = rootKey,
                    stableKey = stableKey,
                    artifactId = "managed:$stableKey",
                    state = ManagedDownloadArtifactState.FINALIZED.name,
                    leaseId = null,
                    audioReference = null,
                    audioName = null,
                    fileSize = null,
                    contentHash = null,
                    libraryAddedAtMs = null,
                    sourceCreatedAtMs = null,
                    sourceModifiedAtMs = null,
                    downloadedAtMs = null,
                    migratedAtMs = null,
                    finalizedAtMs = null,
                    updatedAtMs = 1L,
                    needsReconcile = false,
                    lastErrorCode = null
                )
            )
        )
    }

    suspend fun recordedArtifacts(rootKey: String): Set<String> =
        clearHarness.fixture.database.managedDownloadArtifactDao().findAllByRootKey(rootKey)
            .mapTo(hashSetOf(), ManagedDownloadArtifactEntity::stableKey)

    private inner class ScanPort : DownloadCatalogScanPort by GlobalDownloadManagerCatalogScanPort {
        private val monitor = Any()

        override suspend fun awaitAllDownloadedSongDeletions(): Boolean = true

        override fun isDownloadedSongDeletionActive(): Boolean {
            // 开扫前也会问一次，那时还没进入刷新状态
            if (refresh.isRefreshing.value) afterListing.getAndSet(null)?.invoke()
            return false
        }

        override fun <T> withCatalogRefreshMonitor(block: () -> T): T {
            beforeScanEnds.getAndSet(null)?.invoke()
            return synchronized(monitor, block)
        }
    }

    private inner class PublicationPort : DownloadCatalogPublicationPort {
        override suspend fun awaitAllDownloadedSongDeletions(): Boolean = true

        override fun persistDownloadedSongsCatalog(context: Context, songs: List<DownloadedSong>): Boolean = true

        // 延后的重扫由测试自己发起，次数才数得清
        override fun scanLocalFiles(context: Context, forceRefresh: Boolean) = Unit
    }
}
