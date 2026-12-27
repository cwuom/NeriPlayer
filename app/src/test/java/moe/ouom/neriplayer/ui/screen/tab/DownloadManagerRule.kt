package moe.ouom.neriplayer.ui.screen.tab

import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import okhttp3.OkHttpClient
import org.junit.rules.ExternalResource
import org.mockito.Mockito.mock
import org.robolectric.RuntimeEnvironment

/**
 * 用真的下载管理器换目录时要套上这个规则
 *
 * 换完目录它会在后台接着处理下载。这里给它内存里的数据库，测试结束就把后台任务停掉，
 * 否则它出的错会算到后面不相干的测试头上
 */
class DownloadManagerRule : ExternalResource() {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private var previousDatabase: NeriUserDataDatabase? = null
    private var previousHosts: DownloadHostBindings? = null
    private var previousJobs = emptySet<Job>()

    val database: NeriUserDataDatabase by lazy {
        Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).allowMainThreadQueries().build()
    }

    override fun before() = runBlocking {
        previousJobs = managerJobs()
        previousDatabase = NeriUserDataDatabase.replaceForTest(database)
        previousHosts = DownloadHosts.replaceForTest(testHosts())
        backToDefaultFolder()
    }

    override fun after() = runBlocking {
        (managerJobs() - previousJobs).forEach { it.cancelAndJoin() }
        backToDefaultFolder()
        DownloadHosts.replaceForTest(previousHosts)
        NeriUserDataDatabase.replaceForTest(previousDatabase)
        database.close()
    }

    private suspend fun backToDefaultFolder() {
        ManagedDownloadStorage.updateConfiguredTreeUri(null)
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
}
