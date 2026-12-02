package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHostRegistry
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import okhttp3.OkHttpClient
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

/**
 * 清空流程特征测试共用的 Robolectric 环境
 *
 * GlobalDownloadManager 与持久 fence 都是进程级单例，每个用例结束时要取消本用例
 * 启动的后台协程并回收 fence 请求，避免状态泄漏到同一沙箱里的其他测试
 */
internal class DownloadClearTestHarness(private val directory: TemporaryFolder) {
    val fixture = DownloadExecutionRoomFixture()
    val manager = GlobalDownloadManager
    lateinit var context: Context
        private set
    private lateinit var workingDirectory: File

    private val databaseInstance = NeriUserDataDatabase::class.java.getDeclaredField("instance")
        .apply { isAccessible = true }
    private val hostRegistry = DownloadHosts::class.java.getDeclaredField("registry")
        .apply { isAccessible = true }.get(null)
    private val installedHosts = DownloadHostRegistry::class.java.getDeclaredField("installed")
        .apply { isAccessible = true }
    private var previousDatabase: NeriUserDataDatabase? = null
    private var previousHosts: DownloadHostBindings? = null
    private var previousManagerJobs = emptySet<Job>()

    fun setUp() {
        previousDatabase = databaseInstance.get(null) as NeriUserDataDatabase?
        previousHosts = installedHosts.get(hostRegistry) as DownloadHostBindings?
        previousManagerJobs = checkNotNull(manager.scope.coroutineContext[Job]).children.toSet()
        databaseInstance.set(null, fixture.database)
        val files = directory.newFolder("files")
        val external = directory.newFolder("external")
        workingDirectory = directory.newFolder("working")
        context = object : ContextWrapper(fixture.context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getExternalFilesDir(type: String?): File = external
        }
        DownloadHosts.install(DownloadHostBindings(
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
        ))
        resetClearState()
    }

    fun tearDown() = runBlocking {
        try {
            withTimeout(5_000L) {
                checkNotNull(manager.scope.coroutineContext[Job]).children
                    .filterNot { it in previousManagerJobs }.toList().forEach { it.cancelAndJoin() }
            }
            manager.downloadClearProviderCleanupCoordinator.activeOrNull()
                ?.let(manager.downloadClearProviderCleanupCoordinator::acknowledge)
            resetClearState()
        } finally {
            installedHosts.set(hostRegistry, previousHosts)
            databaseInstance.set(null, previousDatabase)
            fixture.close()
        }
    }

    /** 开始一轮只存在于内存的任务清空，isTaskClearActive 随之为 true */
    fun beginTaskClear(): Long = PersistentDownloadClearFenceStore.beginClear()

    /** 模拟清空循环已经接管的歌曲：标记取消并失效请求代次，返回对应的取消代次 */
    fun captureCancellation(songKey: String): Map<String, Long?> {
        manager.markSongCancelled(songKey)
        return manager.invalidateDownloadRequestGenerations(setOf(songKey)).generationsBySongKey
    }

    fun workingFile(name: String): File = File(workingDirectory, "$name.part").apply {
        writeText("partial")
    }

    private fun resetClearState() {
        listOf(FENCE_PREFERENCES, PROGRESS_PREFERENCES).forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        val fence = PersistentDownloadClearFenceStore
        fence.abandonUnpersistedRequestIfCurrent(context, fence.currentEpoch(context))
    }

    companion object {
        const val FENCE_PREFERENCES = "download_clear_fence_v1"
        const val PROGRESS_PREFERENCES = "download_clear_progress_v1"
    }
}
