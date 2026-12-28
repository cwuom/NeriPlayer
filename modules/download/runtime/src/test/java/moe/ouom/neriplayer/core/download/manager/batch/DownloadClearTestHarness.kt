package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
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
internal class DownloadClearTestHarness(
    private val directory: TemporaryFolder,
    private val playback: DownloadedPlaybackHost = mock(DownloadedPlaybackHost::class.java)
) {
    val fixture = DownloadExecutionRoomFixture()
    val manager = GlobalDownloadManager
    lateinit var context: Context
        private set
    private lateinit var workingDirectory: File
    var fencePreferences: SharedPreferences? = null

    private var previousDatabase: NeriUserDataDatabase? = null
    private var previousHosts: DownloadHostBindings? = null
    private var previousManagerJobs = emptySet<Job>()
    private var previousSnapshotJobs = emptySet<Job>()

    fun setUp() {
        previousManagerJobs = checkNotNull(manager.scope.coroutineContext[Job]).children.toSet()
        previousSnapshotJobs = ManagedDownloadStorage.snapshotJobsForTest()
        previousDatabase = NeriUserDataDatabase.replaceForTest(fixture.database)
        val files = directory.newFolder("files")
        val external = directory.newFolder("external")
        workingDirectory = directory.newFolder("working")
        context = object : ContextWrapper(fixture.context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getExternalFilesDir(type: String?): File = external
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                if (name == FENCE_PREFERENCES) fencePreferences?.let { return it }
                return super.getSharedPreferences(name, mode)
            }
        }
        previousHosts = DownloadHosts.replaceForTest(DownloadHostBindings(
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
            playback = playback
        ))
        resetClearState()
    }

    fun tearDown() = runBlocking {
        try {
            withTimeout(5_000L) {
                checkNotNull(manager.scope.coroutineContext[Job]).children
                    .filterNot { it in previousManagerJobs }.toList().forEach { it.cancelAndJoin() }
                (ManagedDownloadStorage.snapshotJobsForTest() - previousSnapshotJobs).forEach { it.cancelAndJoin() }
            }
            manager.downloadClear.providerCleanupCoordinator.activeOrNull()
                ?.let(manager.downloadClear.providerCleanupCoordinator::acknowledge)
            resetClearState()
        } finally {
            DownloadHosts.replaceForTest(previousHosts)
            NeriUserDataDatabase.replaceForTest(previousDatabase)
            fixture.close()
        }
    }

    /** 开始一轮只存在于内存的任务清空，isTaskClearActive 随之为 true */
    fun beginTaskClear(): Long = PersistentDownloadClearFenceStore.beginClear()

    /** 模拟清空循环已经接管的歌曲：标记取消并失效请求代次，返回对应的取消代次 */
    fun captureCancellation(songKey: String): Map<String, Long?> {
        manager.downloadCancellation.markCancelled(songKey)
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
