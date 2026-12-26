package moe.ouom.neriplayer.ui.screen.tab

import android.app.Application
import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.room.Room
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.AndroidDownloadDirectoryApplyGateway
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.DownloadDirectoryApplyGateway
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.DownloadDirectoryApplyOwner
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 换目录期间点的下载会先排队，目录的事一结束就要接着下，不能等到下次联网或重启 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class SettingsDownloadDirectoryWaitingDownloadTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val database by lazy {
        Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).allowMainThreadQueries().build()
    }
    private var previousDatabase: NeriUserDataDatabase? = null
    private var previousHosts: DownloadHostBindings? = null
    private var previousJobs = emptySet<Job>()

    @Before
    fun setUp() = runBlocking {
        previousJobs = managerJobs()
        previousDatabase = NeriUserDataDatabase.replaceForTest(database)
        previousHosts = DownloadHosts.replaceForTest(testHosts())
        endFolderChange()
        ManagedDownloadStorage.updateConfiguredTreeUri(null)
    }

    @After
    fun tearDown() = runBlocking {
        (managerJobs() - previousJobs).forEach { it.cancelAndJoin() }
        ManagedDownloadStorage.updateConfiguredTreeUri(null)
        endFolderChange()
        DownloadHosts.replaceForTest(previousHosts)
        NeriUserDataDatabase.replaceForTest(previousDatabase)
        database.close()
    }

    @Test
    fun `a download asked for during the change goes on once the new folder is ready`() = runBlocking {
        owner(onRefresh = ::parkDownload).apply(null, "Default", FOLDER, false)

        assertWaitingDownloadGoesOn()
    }

    @Test
    fun `a download asked for during the change goes on when the folder stays as it was`() = runBlocking {
        val owner = owner(save = {
            parkDownload()
            throw IOException("no space left")
        })

        runCatching { owner.apply(FOLDER, "New", null, false) }

        assertWaitingDownloadGoesOn()
    }

    private suspend fun assertWaitingDownloadGoesOn() {
        assertEquals(ManagedLibraryProcessingState.Idle, ManagedLibraryProcessingCoordinator.state.value)
        withTimeoutOrNull(WAIT_LIMIT_MS) {
            while (downloadState() == WAITING_STORAGE_MUTATION_OPERATION_STATE) delay(20L)
        }
        assertNotEquals(WAITING_STORAGE_MUTATION_OPERATION_STATE, downloadState())
    }

    private suspend fun parkDownload() = DownloadExecutionRoomStore.upsert(
        context = context,
        request = DownloadExecutionRequest(
            operationId = OPERATION,
            song = SongItem(
                id = 93_001L, name = "Song", artist = "Artist", album = "Album",
                albumId = 7L, durationMs = 180_000L, coverUrl = null
            ),
            requiresWifiNetwork = true,
            attemptId = null,
            artifactLeaseId = "lease",
            userInitiated = true
        ),
        state = WAITING_STORAGE_MUTATION_OPERATION_STATE,
        database = database
    )

    private suspend fun downloadState(): String? = database.downloadOperationDao().findState(OPERATION)

    private fun owner(
        onRefresh: suspend () -> Unit = {},
        save: suspend () -> Unit = {}
    ): DownloadDirectoryApplyOwner {
        val gateway = object : DownloadDirectoryApplyGateway by AndroidDownloadDirectoryApplyGateway(context) {
            override fun refresh(
                operationId: String,
                onResult: suspend (ManagedLibraryRefreshOutcome) -> Unit
            ): Deferred<Unit> {
                runBlocking {
                    onRefresh()
                    onResult(ManagedLibraryRefreshOutcome.Published("folder", 1))
                }
                return CompletableDeferred(Unit)
            }
        }
        return DownloadDirectoryApplyOwner(
            gateway = gateway,
            resources = context.resources,
            onDirectoryUriChange = { _, _ -> runBlocking { save() } },
            onInlineMessageChange = {},
            isPreparingState = mutableStateOf(false),
            permissionLostState = mutableStateOf(false)
        )
    }

    private suspend fun endFolderChange() {
        ManagedLibraryProcessingCoordinator.restore(context).operationId?.let { operationId ->
            ManagedLibraryProcessingCoordinator.complete(context, operationId)
        }
    }

    private fun managerJobs(): Set<Job> =
        checkNotNull(GlobalDownloadManager.scope.coroutineContext[Job]).children.toSet()

    private fun testHosts() = DownloadHostBindings(
        environment = object : DownloadEnvironment {
            override val applicationContext: Context get() = context
            override val sharedOkHttpClient = OkHttpClient()
            override val instrumentationTestActive = true
            override fun recordDownloadBytes(networkType: TrafficNetworkType, bytes: Long) = Unit
            override suspend fun mobileDataHighRiskPromptEnabled(): Boolean = false
            override suspend fun awaitInteractiveContent() = Unit
            override fun scheduleQuarantineRecovery(context: Context) = Unit
        },
        sources = mock(DownloadSourceServices::class.java),
        lyrics = mock(DownloadLyricServices::class.java),
        credentials = mock(DownloadCredentials::class.java),
        playback = mock(DownloadedPlaybackHost::class.java)
    )

    private companion object {
        const val OPERATION = "waiting-download"
        const val FOLDER = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        const val WAIT_LIMIT_MS = 10_000L
    }
}
