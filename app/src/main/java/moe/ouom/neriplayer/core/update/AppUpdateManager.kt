package moe.ouom.neriplayer.core.update

import android.content.Context
import android.content.Intent
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.BuildConfig
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.update.download.AppUpdateDownloader
import moe.ouom.neriplayer.core.update.download.AppUpdatePackageSource
import moe.ouom.neriplayer.core.update.download.AppUpdateProgress
import moe.ouom.neriplayer.core.update.download.InstalledApkInspector
import moe.ouom.neriplayer.core.update.install.AppUpdateInstallStatus
import moe.ouom.neriplayer.core.update.install.AppUpdateInstaller
import moe.ouom.neriplayer.core.update.install.AppUpdatePackageInstaller
import moe.ouom.neriplayer.core.update.release.AppUpdateCiRunSource
import moe.ouom.neriplayer.core.update.release.AppUpdateResolver
import moe.ouom.neriplayer.core.update.release.AppUpdateSource
import moe.ouom.neriplayer.core.update.release.GitHubAppUpdateSource
import moe.ouom.neriplayer.core.update.route.AppUpdateNetwork
import moe.ouom.neriplayer.core.update.route.DeviceUpdateNetwork
import moe.ouom.neriplayer.core.update.route.GitHubAccess
import moe.ouom.neriplayer.core.update.route.refine
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.update.gitHubProxyPreferenceFlow
import moe.ouom.neriplayer.network.proxy.GitHubProxy
import moe.ouom.neriplayer.network.proxy.GitHubProxyPreference

internal data class AppUpdatePreferences(
    /** 只控制启动时的自动检查与提醒；手动检查、通道和增量设置都不受它影响 */
    val enabled: Boolean,
    val channel: AppUpdateChannel,
    val deltaEnabled: Boolean,
    val proxy: GitHubProxyPreference = GitHubProxyPreference()
)

/** 启动检查的结果。[offersProxy] 表示这次检查到不了 GitHub，可以向用户提议开启代理 */
internal data class StartupUpdateCheck(
    val candidate: AppUpdateCandidate? = null,
    val offersProxy: Boolean = false,
    val error: AppUpdateError? = null
)

/**
 * Owns the whole update flow — check, download or patch, install — so that leaving the
 * settings page or closing the prompt never interrupts a download in progress.
 */
internal class AppUpdateManager(
    private val scope: CoroutineScope,
    private val preferences: Flow<AppUpdatePreferences>,
    private val memory: AppUpdateMemory,
    private val source: AppUpdateSource,
    private val ciRuns: AppUpdateCiRunSource = AppUpdateCiRunSource { null },
    private val installedApk: () -> InstalledApk,
    private val packages: AppUpdatePackageSource,
    private val installer: AppUpdatePackageInstaller,
    private val localBuild: LocalBuild,
    private val network: AppUpdateNetwork,
    private val clock: () -> Long = System::currentTimeMillis,
    private val clearStaleDownloads: () -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO
) {
    private val mutableState = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = mutableState.asStateFlow()

    private val mutableConfirmation = MutableStateFlow<Intent?>(null)

    /** 系统安装确认页由前台 Activity 启动，避免后台启动 Activity 被拦截 */
    val pendingConfirmation: StateFlow<Intent?> = mutableConfirmation.asStateFlow()

    private var checkJob: Job? = null

    // 设置页和启动提醒的检查都登记在这里，作废时才能把正在进行的请求一起停掉
    @Volatile
    private var checkRequest: Job? = null
    private var downloadJob: Job? = null
    private var offeredFailure: AppUpdateState.Failed? = null

    // 启动检查要提议代理时，等这一次失败的提示真正显示出来再记检查时间
    @Volatile
    private var unseenStartupCheck: Pair<AppUpdateState, Long>? = null

    // 每次检查或丢弃结果都换一代，被取消或过期的检查不能再改写状态
    private val checkGeneration = AtomicInteger()

    // 下载途中换了通道：下载不打断，但没装成的话不再拿出来
    private var outdated: AppUpdateCandidate? = null

    // 下载和启动清理共用：清理拿不到锁说明有下载在用这些文件
    private val fileLock = Mutex()

    init {
        scope.launch {
            var allowed = emptyList<GitHubProxy>()
            preferences.map { it.proxy.proxies }.collect { current ->
                if (!current.containsAll(allowed)) stopNetworkWork()
                allowed = current
            }
        }
    }

    /** 关掉或换掉代理后，可能正经过旧代理的检查和下载马上停下；安装不受影响 */
    private fun stopNetworkWork() {
        when (state.value) {
            AppUpdateState.Checking -> discardResult()
            is AppUpdateState.Downloading -> cancelDownload()
            else -> Unit
        }
    }

    fun check() {
        // 状态在协程内才切到 Checking，连点时靠 Job 判断避免重复请求
        if (state.value.isBusy || checkJob?.isActive == true) return
        checkJob = scope.launch { runCheck() }
    }

    /** 换通道后旧通道的检查结果不再成立：进行中的检查直接取消，下载和安装不打断 */
    fun discardResult() {
        checkGeneration.incrementAndGet()
        checkJob?.cancel()
        checkRequest?.cancel()
        val current = state.value
        current.candidate?.let { outdated = it }
        if (!current.isBusy || current is AppUpdateState.Checking) mutableState.value = AppUpdateState.Idle
    }

    /** 启动时调用：只在正式版通道、开启检测且距上次自动检查足够久时联网 */
    suspend fun checkForStartupPrompt(): StartupUpdateCheck {
        // Activity 重建时会再次调用；下载或安装进行中不能清掉它正在用的临时文件
        if (!state.value.isBusy && fileLock.tryLock()) {
            try {
                withContext(io) { clearStaleDownloads() }
            } finally {
                fileLock.unlock()
            }
        }
        val settings = preferences.first()
        if (!AppUpdatePolicy.shouldCheckAutomatically(settings.enabled, settings.channel, memory.lastAutomaticCheckAt(), clock())) {
            NPLogger.d(TAG, "启动时不检查更新: enabled=${settings.enabled}, channel=${settings.channel}")
            return StartupUpdateCheck()
        }
        return if (state.value.isBusy) StartupUpdateCheck() else runStartupCheck()
    }

    private suspend fun runStartupCheck(): StartupUpdateCheck {
        val now = clock()
        // 中途取消或换了通道时没有结果，不占用检查间隔
        val outcome = runCheck() ?: return StartupUpdateCheck()
        val failed = outcome as? AppUpdateState.Failed
        val offersProxy = failed != null && isProxyWorthOffering(failed)
        unseenStartupCheck = (outcome to now).takeIf { offersProxy }
        // 没有联网、或 Wi-Fi 上不了外网时等于没检查，下次启动再试，不必等满间隔
        if (!offersProxy && (failed?.error !in CONNECTION_ERRORS || network.isConfirmed())) rememberCheckedAt(now)
        return StartupUpdateCheck(
            candidate = outcome.candidate.takeUnlessSkipped(),
            offersProxy = offersProxy,
            error = failed?.error
        )
    }

    private suspend fun isProxyWorthOffering(failed: AppUpdateState.Failed): Boolean =
        failed.isBlockedFromGitHub && network.isConfirmed() && !preferences.first().proxy.enabled && !memory.isGitHubProxyOffered()

    /** 启动提醒和更新页可能在等同一次检查：同一次失败只由先来的一处弹出代理提示。只在主线程调用 */
    fun claimProxyOffer(): Boolean {
        val failed = state.value as? AppUpdateState.Failed ?: return false
        if (!failed.isBlockedFromGitHub || failed === offeredFailure) return false
        offeredFailure = failed
        return true
    }

    /** 启动时只主动提议一次代理。真正显示出来才算，之前应用就退到后台的话下次再提 */
    suspend fun onProxyOfferShown() {
        memory.setGitHubProxyOffered()
        unseenStartupCheck?.let { (failure, time) -> if (failure === state.value) rememberCheckedAt(time) }
        unseenStartupCheck = null
    }

    /** 启动时答应开启代理后马上重查一次，有新版本照常提醒 */
    suspend fun recheckForStartupPrompt(): StartupUpdateCheck {
        if (state.value.isBusy) return StartupUpdateCheck()
        // 刚才那次没查成；重查途中退出应用的话，下次启动还要再查
        rememberCheckedAt(0L)
        return runStartupCheck()
    }

    /** 记不下检查时间只会让下次启动多查一次，不能因此丢掉已经查到的结果 */
    private suspend fun rememberCheckedAt(time: Long) = try {
        memory.setLastAutomaticCheckAt(time)
    } catch (error: IOException) {
        NPLogger.w(TAG, "检查时间没有保存: ${error.message}", error)
    }

    private suspend fun AppUpdateCandidate?.takeUnlessSkipped(): AppUpdateCandidate? {
        val skipped = memory.skippedBuildUuid()
        return this?.takeIf { AppUpdatePolicy.shouldPrompt(it, skipped) }
    }

    /** 重做刚才失败的那一步：检查失败或安装包已下架就重查，下载失败就重下 */
    fun retryFailed() {
        val failed = state.value as? AppUpdateState.Failed ?: return
        if (failed.candidate == null) check() else retryInstall()
    }

    suspend fun skip(candidate: AppUpdateCandidate) {
        NPLogger.i(TAG, "用户跳过版本: ${candidate.version}")
        memory.setSkippedBuildUuid(candidate.buildUuid)
    }

    fun downloadAndInstall() {
        val candidate = state.value.candidate ?: return
        if (state.value is AppUpdateState.Installing || downloadJob?.isActive == true) return
        downloadJob = scope.launch {
            val settings = preferences.first()
            val installed = withContext(io) { installedApk() }
            // 刚点下载就换了通道
            if (candidate.current() == null) return@launch
            NPLogger.i(
                TAG,
                "开始下载更新: version=${candidate.version}, channel=${candidate.channel}, apk=${candidate.apk.name}, size=${candidate.apk.size}, " +
                    "hasDelta=${candidate.delta != null}, deltaEnabled=${settings.deltaEnabled}, baseAvailable=${installed.file != null}"
            )
            mutableState.value = AppUpdateState.Downloading(candidate, initialProgress(candidate, settings, installed))
            var apk: File? = null
            try {
                val job = coroutineContext.job
                apk = fileLock.withLock {
                    packages.obtain(candidate, installed.file, settings.deltaEnabled) { progress ->
                        // 取消后迟到的进度不能把状态改回“下载中”
                        if (job.isActive) mutableState.value = AppUpdateState.Downloading(candidate, progress)
                    }
                }
                beginInstall(candidate, apk)
                installer.install(apk)
            } catch (error: CancellationException) {
                NPLogger.i(TAG, "下载更新已取消: version=${candidate.version}")
                mutableState.value = candidate.stillOffered()?.let { AppUpdateState.Available(it) } ?: AppUpdateState.Idle
                throw error
            } catch (error: Exception) {
                ensureActive()
                // 安装会话提交失败时保留已校验的安装包，重试不必重新下载；
                // 资源已下架、发布信息不对或换过通道时丢弃候选版本，重试会重新检查
                val stale = (error as? AppUpdateException)?.error in OUTDATED_CANDIDATE
                mutableState.value = failure(error, candidate.stillOffered().takeUnless { stale }, apk)
            }
        }
    }

    /** 下载期间可能换过通道，旧通道的安装包不能再留给用户安装。读设置要等，等完再看结果有没有作废 */
    private suspend fun AppUpdateCandidate.stillOffered(): AppUpdateCandidate? =
        takeIf { withContext(NonCancellable) { preferences.first().channel == channel } }?.current()

    fun cancelDownload() {
        downloadJob?.cancel()
    }

    /** 系统安装被取消或失败后重试；安装包还在就不重新下载 */
    fun retryInstall() {
        val current = state.value as? AppUpdateState.Failed ?: return
        val candidate = current.candidate ?: return
        val apk = current.apk
        NPLogger.i(TAG, "重试安装更新: version=${candidate.version}, hasPackage=${apk?.isFile == true}")
        if (apk == null || !apk.isFile) {
            downloadAndInstall()
            return
        }
        // 先同步切到安装中，重复点击不会各提交一次安装会话
        beginInstall(candidate, apk)
        scope.launch {
            try {
                // 部分系统会立即中止后续会话，仅在用户点重试后改用系统的 APK 文件入口
                if (current.error == AppUpdateError.InstallAborted) {
                    val intent = installer.prepareApkIntent(apk, candidate.apk)
                    if (intent != null) {
                        mutableState.value = AppUpdateState.Installing(candidate, apk, AppUpdateConfirmation.Apk)
                        mutableConfirmation.value = intent
                        return@launch
                    }
                }
                installer.install(apk)
            } catch (error: Exception) {
                ensureActive()
                val invalid = error is AppUpdateException && error.error == AppUpdateError.Verification
                mutableState.value = failure(error, candidate.current(), apk.takeUnless { invalid })
            }
        }
    }

    fun onInstallStatus(status: AppUpdateInstallStatus, message: String?, confirmation: Intent?) {
        val installing = state.value as? AppUpdateState.Installing
        NPLogger.i(TAG, "安装会话状态: $status, message=$message, hasConfirmation=${confirmation != null}, installing=${installing != null}")
        if (installing?.confirmation == AppUpdateConfirmation.Apk) return
        if (status != AppUpdateInstallStatus.PendingUserAction) mutableConfirmation.value = null
        when (status) {
            AppUpdateInstallStatus.PendingUserAction -> mutableConfirmation.value = confirmation
            // 自更新成功时进程通常已被系统结束，能收到说明安装器保留了旧进程
            AppUpdateInstallStatus.Success -> mutableState.value = AppUpdateState.Idle
            AppUpdateInstallStatus.Aborted -> installing?.let {
                mutableState.value = AppUpdateState.Failed(AppUpdateError.InstallAborted, it.candidate.current(), it.apk, message)
            }
            AppUpdateInstallStatus.Failed -> mutableState.value = AppUpdateState.Failed(
                AppUpdateError.Install, installing?.candidate?.current(), installing?.apk, message
            )
        }
    }

    fun consumeConfirmation(intent: Intent): AppUpdateConfirmation? {
        if (!mutableConfirmation.compareAndSet(intent, null)) return null
        return (state.value as? AppUpdateState.Installing)?.confirmation ?: AppUpdateConfirmation.Session
    }

    // 打开 APK 不会再收到原会话的广播，返回时要允许再次重试
    fun onApkInstallerResult(success: Boolean) {
        val installing = state.value as? AppUpdateState.Installing ?: return
        if (installing.confirmation != AppUpdateConfirmation.Apk) return
        mutableState.value = if (success) AppUpdateState.Idle else {
            AppUpdateState.Failed(AppUpdateError.InstallAborted, installing.candidate.current(), installing.apk)
        }
    }

    /** 确认页拉不起来时会话不会再回调，转为安装失败让用户重试，而不是一直停在安装中 */
    fun onConfirmationUnavailable() {
        val installing = state.value as? AppUpdateState.Installing ?: return
        NPLogger.w(TAG, "系统安装确认页无法打开: version=${installing.candidate.version}")
        mutableState.value = AppUpdateState.Failed(AppUpdateError.Install, installing.candidate.current(), installing.apk, null)
    }

    /** 返回这一次检查自己的结果；被换通道或更新的检查作废时返回 null */
    private suspend fun runCheck(): AppUpdateState? {
        val settings = preferences.first()
        val generation = checkGeneration.incrementAndGet()
        fun publish(next: AppUpdateState): AppUpdateState? =
            next.takeIf { checkGeneration.get() == generation }?.also { mutableState.value = it }
        publish(AppUpdateState.Checking)
        return try {
            val result = request(settings.channel, generation)
            // 请求期间用户换了通道：丢弃旧通道的结果，避免在新通道名下提供旧通道的安装包
            if (preferences.first().channel != settings.channel) {
                NPLogger.i(TAG, "检查期间更新通道已改变，丢弃结果: channel=${settings.channel}")
                publish(AppUpdateState.Idle)
                return null
            }
            NPLogger.i(TAG, "检查更新完成: channel=${settings.channel}, current=${localBuild.versionName}, ${describe(result)}")
            publish(
                when (result) {
                    is AppUpdateCheckResult.Available -> AppUpdateState.Available(result.candidate)
                    is AppUpdateCheckResult.AvailableExternally -> AppUpdateState.AvailableExternally(result.build)
                    is AppUpdateCheckResult.UpToDate -> AppUpdateState.UpToDate(result.latestVersion, result.currentIsNewer, clock())
                    is AppUpdateCheckResult.NoCompatibleBuild -> AppUpdateState.NoCompatibleBuild(result.latestVersion)
                }
            )
        } catch (error: CancellationException) {
            publish(AppUpdateState.Idle)
            // 自己没被取消，说明只是这次检查作废了
            currentCoroutineContext().ensureActive()
            null
        } catch (error: Exception) {
            publish(failure(error, null, null))
        }
    }

    private suspend fun request(channel: AppUpdateChannel, generation: Int): AppUpdateCheckResult = supervisorScope {
        // 先登记再开始：登记之前就已经作废的检查，一个请求也不发
        val request = async(start = CoroutineStart.LAZY) { resolve(channel) }
        checkRequest = request
        if (checkGeneration.get() != generation) request.cancel()
        request.await()
    }

    private fun describe(result: AppUpdateCheckResult): String = when (result) {
        is AppUpdateCheckResult.Available -> "发现新版本 ${result.candidate.version}, delta=${result.candidate.delta != null}"
        is AppUpdateCheckResult.AvailableExternally -> "发现外部构建 ${result.build.version}"
        is AppUpdateCheckResult.UpToDate -> "无需更新, latest=${result.latestVersion}, currentIsNewer=${result.currentIsNewer}"
        is AppUpdateCheckResult.NoCompatibleBuild -> "没有适合此设备的安装包, latest=${result.latestVersion}"
    }

    private suspend fun resolve(channel: AppUpdateChannel): AppUpdateCheckResult {
        val feed = try {
            source.fetch(channel)
        } catch (error: AppUpdateException) {
            // ci-build 由合并后的 master 推送创建；在那之前直接读 master 的 CI 运行
            if (channel != AppUpdateChannel.Ci || error.error != AppUpdateError.NoRelease) throw error
            NPLogger.fallback(TAG, "ci-build 尚未发布，改查 CI 运行", error)
            val run = ciRuns.latestSuccessfulRun() ?: throw error
            return AppUpdateResolver.resolveCiRun(run, localBuild)
        }
        return AppUpdateResolver.resolve(channel, feed, localBuild, withContext(io) { installedApk() })
    }

    /**
     * 不预先检查“安装未知应用”授权：Android 17 默认“每次询问”时预检查会误拦，
     * 系统安装器会在确认页里自行处理来源授权
     */
    private fun beginInstall(candidate: AppUpdateCandidate, apk: File) {
        mutableState.value = AppUpdateState.Installing(candidate, apk)
    }

    private fun initialProgress(
        candidate: AppUpdateCandidate,
        settings: AppUpdatePreferences,
        installed: InstalledApk
    ): AppUpdateProgress {
        val delta = candidate.delta?.takeIf { settings.deltaEnabled && installed.file != null }
        return AppUpdateProgress(
            stage = AppUpdateProgress.Stage.Download,
            completedBytes = 0,
            totalBytes = delta?.size ?: candidate.apk.size,
            usingDelta = delta != null
        )
    }

    /** 换过通道的不再拿出来，界面会引导重新检查 */
    private fun AppUpdateCandidate.current(): AppUpdateCandidate? = takeUnless { it === outdated }

    private fun failure(error: Exception, candidate: AppUpdateCandidate?, apk: File?): AppUpdateState.Failed {
        NPLogger.w(TAG, "更新流程失败: ${error.message}", error)
        val kind = when (error) {
            is AppUpdateException -> error.error
            is IOException -> AppUpdateError.Network
            // 系统安装器等平台异常不应让应用崩溃，统一作为未知错误展示
            else -> AppUpdateError.Unknown
        }.refine(error, network.isConnected())
        return AppUpdateState.Failed(kind, candidate, apk, error.message)
    }

    companion object {
        private const val TAG = "AppUpdate"
        private val OUTDATED_CANDIDATE = setOf(AppUpdateError.NoRelease, AppUpdateError.InvalidMetadata)
        private val CONNECTION_ERRORS = setOf(AppUpdateError.Offline, AppUpdateError.Network, AppUpdateError.ProxyUnreachable)

        @Volatile
        private var instance: AppUpdateManager? = null

        fun get(context: Context): AppUpdateManager =
            instance ?: synchronized(this) {
                instance ?: create(context.applicationContext).also { instance = it }
            }

        private fun create(context: Context): AppUpdateManager {
            val repository = AppContainer.settingsRepo
            val client = AppContainer.sharedOkHttpClient
            val userAgent = "NeriPlayer/${BuildConfig.VERSION_NAME} (+https://github.com/${GitHubAppUpdateSource.DEFAULT_REPOSITORY})"
            val schema = AutoSettingsSchema.appUpdate
            val preferences = combine(
                repository.settingFlow(schema.updateCheckEnabled),
                repository.settingFlow(schema.updateChannel).map(AppUpdateChannel::fromStorage),
                repository.settingFlow(schema.deltaUpdateEnabled),
                repository.gitHubProxyPreferenceFlow,
                ::AppUpdatePreferences
            )
            val access = GitHubAccess { preferences.first().proxy.proxies }
            val downloader = AppUpdateDownloader(client, File(context.cacheDir, "app-update"), userAgent, access = access)
            val inspector = InstalledApkInspector(context)
            val gitHub = GitHubAppUpdateSource(client, userAgent, access = access)
            return AppUpdateManager(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
                preferences = preferences,
                memory = AppUpdateStateStore(context),
                source = gitHub,
                ciRuns = gitHub,
                installedApk = inspector::inspect,
                packages = downloader,
                installer = AppUpdateInstaller(context),
                localBuild = LocalBuild(BuildConfig.BUILD_UUID, BuildConfig.BUILD_TIMESTAMP, BuildConfig.VERSION_NAME),
                network = DeviceUpdateNetwork(context),
                clearStaleDownloads = downloader::clearStale
            )
        }
    }
}
