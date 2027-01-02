package moe.ouom.neriplayer.core.player.karaoke

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.assets.BackgroundDownload
import moe.ouom.neriplayer.core.player.assets.ModelDownloadRequest
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAcceleratorGuard
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstallException
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstaller
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeManifest
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeManifestModel
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeHeat
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.core.player.karaoke.device.adviseKaraoke
import moe.ouom.neriplayer.core.player.karaoke.device.modelFitsDevice
import moe.ouom.neriplayer.core.player.karaoke.device.recommendedTier
import moe.ouom.neriplayer.core.player.karaoke.engine.MixGains
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAcceleratorIssue
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAcceleratorState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelInfo
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokePerformanceMode
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeRuntimeStats
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettings
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettingsCodec
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState

private const val TAG = "NERI-Karaoke"
private const val SAVE_DELAY_MS = 400L
private const val ACCELERATOR_WAIT_MS = 2_000L

/** 总控对外部的全部依赖 */
internal class KaraokeEnvironment(
    val scope: CoroutineScope,
    val ioDispatcher: CoroutineDispatcher,
    val runtime: KaraokeRuntimePort,
    val runtimeStats: Flow<KaraokeRuntimeStats>,
    val installer: KaraokeInstaller,
    val background: BackgroundDownload,
    val profile: KaraokeDeviceProfile,
    val guards: Map<KaraokeAccelerator, KaraokeAcceleratorGuard>,
    val powerCondition: StateFlow<KaraokePowerCondition>,
    val storedSettings: Flow<String>,
    val saveSettings: suspend (String) -> Unit,
    /** 开关变化：决定是否监听温度和省电模式 */
    val onEnabledChanged: (Boolean) -> Unit,
    /** 新状态发布之后调用：播放链路据此决定要不要保持 PCM 输出 */
    val onPcmDemandChanged: () -> Unit
)

private data class ControllerState(
    val enabled: Boolean = false,
    val settings: KaraokeSettings = KaraokeSettings(),
    val manifest: KaraokeManifest? = null,
    /** 装了 CPU 版的模型；加速处理器用的记在 [accelerators] 里 */
    val installedIds: Set<String> = emptySet(),
    val install: KaraokeInstallState = KaraokeInstallState.Unknown,
    /** 选中的模型装好 CPU 版还差多少字节 */
    val cpuPendingBytes: Long = 0L,
    /** 每个档位实际占用的空间，包括还没换掉的旧版 */
    val tierBytes: Map<KaraokeModelTier, Long> = emptyMap(),
    /** 载入失败的模型；失败通知可能晚到，换了模型之后不能再算到新模型头上 */
    val failedModelId: String? = null,
    val tooSlowIds: Set<String> = emptySet(),
    val shortOfMemoryIds: Set<String> = emptySet(),
    val heat: KaraokeHeat = KaraokeHeat(),
    val condition: KaraokePowerCondition = KaraokePowerCondition(),
    val tuning: KaraokeTuning = KaraokeTuning(),
    /** 这台设备能用的加速处理器；一个都没有时留一个空的 NPU，省得处处判断 */
    val accelerators: Map<KaraokeAccelerator, KaraokeAcceleratorStatus>
) {
    /** 用户选的计算方式，这台没有的芯片按自动处理 */
    val compute: KaraokeCompute get() = settings.compute.on(accelerators.keys)

    /** 现在的设置说的是哪个加速处理器 */
    val accelerated: KaraokeAcceleratorStatus
        get() = accelerators.getValue(compute.accelerator(accelerators.keys))

    fun withAccelerator(
        accelerator: KaraokeAccelerator = accelerated.accelerator,
        transform: (KaraokeAcceleratorStatus) -> KaraokeAcceleratorStatus
    ): ControllerState = copy(accelerators = accelerators + (accelerator to transform(accelerators.getValue(accelerator))))

    companion object {
        fun forDevice(installer: KaraokeInstaller) = ControllerState(
            accelerators = installer.supportedAccelerators.associateWith { KaraokeAcceleratorStatus(it, installer.usesAutomatically(it)) }
                .ifEmpty { mapOf(KaraokeAccelerator.NPU to KaraokeAcceleratorStatus()) }
        )
    }
}

/**
 * 卡拉 OK 的总控：保存设置、管理模型安装，并把当前决定发布给播放线程和推理线程
 * 所有公开方法都在主线程调用，状态只在主线程修改
 */
class KaraokeController internal constructor(private val environment: KaraokeEnvironment) {
    private val scope = environment.scope
    private val advice = adviseKaraoke(environment.profile)
    private val installer = environment.installer
    private val tuner = KaraokeAutoTuner()
    private val local = MutableStateFlow(ControllerState.forDevice(installer))
    private var catalogJob: Job? = null
    private var installJob: Job? = null

    /** [installJob] 正在给哪个加速处理器下载；null 是 CPU 版、导入或还没确定 */
    private var installingFor: KaraokeAccelerator? = null

    /** [installJob] 是在替预处理补标准档，用户自己要装别的时给他让路 */
    private var addingLight = false
    private var lightFailures = 0
    private val userInstalling: Boolean get() = installJob?.isActive == true && !addingLight
    private var saveJob: Job? = null
    private val acceleratorRetryJobs = mutableMapOf<KaraokeAccelerator, Job>()
    private var lastSaved: String? = null
    private var enableWhenInstalled = false
    private var neededPcm = false

    val state: StateFlow<KaraokeUiState> = combine(local, environment.runtimeStats, ::toUiState)
        .stateIn(scope, SharingStarted.Eagerly, toUiState(local.value, KaraokeRuntimeStats()))

    /** 后台任务要跟着的那次下载；单独补下加速处理器的文件时，已经装好的 CPU 版不算完成 */
    internal fun downloads(request: ModelDownloadRequest): Flow<KaraokeInstallState> =
        local.map { state ->
            state.accelerators[request.accelerator]?.install?.takeIf { state.install != KaraokeInstallState.Unknown } ?: state.install
        }

    internal fun start() {
        environment.runtime.setEvents(RuntimeEvents())
        val settingsRead = Job()
        scope.launch {
            environment.storedSettings.collect {
                applyStored(it)
                settingsRead.complete()
            }
        }
        scope.launch { environment.powerCondition.collect(::applyCondition) }
        scope.launch {
            val (manifest, blocked) = withContext(environment.ioDispatcher) {
                installer.clearLeftovers()
                installer.cachedManifest()?.also(installer::deleteUnusedNetworks) to
                    installer.supportedAccelerators.filter { environment.guards[it]?.blocked == true || installer.isRejected(it) }
            }
            for (accelerator in blocked) markFailed(accelerator, KaraokeAcceleratorIssue.FAILED)
            // 状态一确定，后台任务就会接着下载，那时必须已经知道用户选的是哪个处理器
            settingsRead.join()
            if (manifest == null) change("no_manifest") { it.copy(install = KaraokeInstallState.NotInstalled) }
            else adoptManifest(manifest)
        }
    }

    /** 没有可用模型时不会开启，返回 false，界面据此引导安装 */
    fun setEnabled(enabled: Boolean): Boolean {
        if (enabled && (!advice.supported || activeModel(local.value) == null)) return false
        if (local.value.enabled == enabled) return true
        tuner.reset()
        // 正在下载时关掉，装好以后就不再自动开启
        if (!enabled) enableWhenInstalled = false
        if (enabled) {
            environment.runtime.retryLoading()
            environment.onEnabledChanged(true)
        }
        // 开启时同步读最新温度，停用监听时的重置值不能解除冷却限制
        change("enabled=$enabled") {
            val current = if (enabled) it.withCondition(environment.powerCondition.value) else it
            current.copy(enabled = enabled, failedModelId = null).withoutLimits()
        }
        if (!enabled) environment.onEnabledChanged(false)
        environment.onPcmDemandChanged()
        return true
    }

    fun updateSettings(transform: (KaraokeSettings) -> KaraokeSettings) {
        val before = local.value.settings
        val next = transform(before).normalized()
        if (next == before) return
        val modelChanged = next.preferredModelId != before.preferredModelId
        val computeChanged = next.compute != before.compute
        if (modelChanged || next.performanceMode != before.performanceMode || computeChanged) {
            // 用户重新选过，之前测出的限制不再适用，按新的选择重新试；加速处理器出过错时，只有改选了它才算要求再试一次
            // 载入失败只记了模型，换了处理器载入的就是另一份文件，同一个模型也要重新试
            retryChoice(retryAccelerator = computeChanged && next.compute != KaraokeCompute.CPU) {
                val chosen = it.copy(settings = next, failedModelId = it.failedModelId.takeUnless { computeChanged })
                if (computeChanged) chosen.withoutInstallFailure() else chosen
            }
        } else {
            change(reason = null) { it.copy(settings = next) }
        }
        stopUnwantedDownload()
        if (modelChanged || computeChanged) dropWaitingDownload()
        if (modelChanged) scope.launch { refreshInstalled() }
        if (before.reuseResults) deleteUnwantedResults(next)
        scheduleSave(next)
    }

    // 改用别的处理器以后，正在给原来那个下载的文件不再是用户要的
    private fun stopUnwantedDownload() {
        val downloading = installingFor.takeIf { installJob?.isActive == true } ?: return
        if (!local.value.accelerators.getValue(downloading).wantedBy(local.value.compute)) cancelInstall()
    }

    /** 加速处理器出过错之后，用户要求再试一次 */
    fun retryAccelerator() = retryChoice(retryAccelerator = true) { it.withoutInstallFailure() }

    private fun retryChoice(retryAccelerator: Boolean, transform: (ControllerState) -> ControllerState) {
        tuner.reset()
        environment.runtime.retryLoading()
        change("choice") { transform(it).withoutLimits() }
        if (retryAccelerator) clearAcceleratorIssue(local.value.accelerated.accelerator)
    }

    // 先擦掉以前的记录再改用它；反过来的话，擦掉的可能是推理线程刚为这次尝试记下的那一笔
    private fun clearAcceleratorIssue(accelerator: KaraokeAccelerator) {
        if (local.value.accelerators.getValue(accelerator).issue == null || acceleratorRetryJobs[accelerator]?.isActive == true) return
        acceleratorRetryJobs[accelerator] = scope.launch {
            withContext(environment.ioDispatcher) {
                environment.guards[accelerator]?.passed()
                installer.forgetRejection(accelerator)
            }
            change("${accelerator}_retry") { state -> state.withAccelerator(accelerator) { it.copy(issue = null, retries = it.retries + 1) } }
        }
    }

    private fun markFailed(accelerator: KaraokeAccelerator, issue: KaraokeAcceleratorIssue) =
        change("$accelerator=$issue") { state -> state.withAccelerator(accelerator) { it.copy(issue = issue) } }

    /**
     * 给没在播放的歌分离用哪个模型。空间音频只取人声在哪、有多响，标准档和极致档算出来听不出差别，
     * 而标准档的计算量只有十几分之一，所以装了就用它，比在加速处理器上算极致档还快
     *
     * 没装标准档时，加速处理器正闲着就用它，否则用装好的 CPU 版
     * 只装了加速处理器那一版、播放又正用着它时，等它空出来；没有能用的时为空
     */
    @OptIn(UnstableApi::class)
    internal suspend fun backgroundModel(): KaraokeModelSpec? {
        val state = settled()
        val onCpu = lightestOnCpu(state)
        val spec = onCpu?.let { installer.specOf(it) }
        if (onCpu?.tier == KaraokeModelTier.STANDARD) return spec
        val accelerated = acceleratedInBackground(state) ?: return spec
        while (KaraokeRuntime.separatesPlayback) {
            if (spec != null) return spec
            delay(ACCELERATOR_WAIT_MS)
        }
        return accelerated
    }

    /** 调试页比速度用：后台能用的各种算法 */
    internal suspend fun backgroundChoices(): List<KaraokeModelSpec> {
        val state = settled()
        return listOfNotNull(lightestOnCpu(state)?.let { installer.specOf(it) }, acceleratedInBackground(state))
    }

    /**
     * 只装了更重的模型时补上标准档，以后每首歌能快几倍。一个都没装的不替用户下载，用户正在装别的也不插队
     *
     * 装好、装不上都会返回；装不上时先用现有的，下一首歌再试
     */
    internal suspend fun addLightModel() = withContext(scope.coroutineContext.minusKey(Job)) {
        val state = settled()
        val manifest = state.manifest ?: return@withContext
        val light = manifest.latestModels.firstOrNull { it.tier == KaraokeModelTier.STANDARD } ?: return@withContext
        if (activeModel(state) == null || lightestOnCpu(state)?.tier == light.tier) return@withContext
        if (installJob?.isActive == true || lightFailures >= MAX_LIGHT_FAILURES) return@withContext
        addingLight = true
        installingFor = null
        val job = scope.launch {
            try {
                installer.install(manifest, light) { _, _, _ -> }
                refreshInstalled()
            } catch (error: KaraokeInstallException) {
                lightFailures++
                NPLogger.w(TAG, "standard model not added: ${error.failure} cause=${error.cause}")
            }
        }
        installJob = job
        // 预处理停下来时不再接着下载，下次从断开的地方继续
        try {
            job.join()
        } finally {
            job.cancel()
        }
    }

    private suspend fun settled(): ControllerState = local.first { it.install != KaraokeInstallState.Unknown }

    private fun lightestOnCpu(state: ControllerState): KaraokeManifestModel? =
        state.manifest?.models.orEmpty().filter { it.id in state.installedIds }.minByOrNull { it.gigaMacsPerSecond }

    /** 还没在手机上编译好的不在后台编译，那要占很多内存 */
    private fun acceleratedInBackground(state: ControllerState): KaraokeModelSpec? {
        val inUse = acceleratorInUse(state) ?: return null
        return activeModel(state)?.let { installer.specOf(it, inUse) }?.takeIf { it.accelerated?.needsSetup == false }
    }

    /** 打开面板时向发布页查询有哪些模型；用户还没有点下载，失败时不提示 */
    fun refreshCatalog() {
        if (installJob?.isActive == true || catalogJob?.isActive == true) return
        catalogJob = scope.launch {
            runInstallStep(onFailure = {}) { adoptManifest(installer.refreshManifest()) }
        }
    }

    /**
     * 下载选中的模型（需要时连同运行库）；thenEnable 为 true 时装好后直接开启
     * 要用加速处理器的设备只下载它的那一版，选了 CPU 或加速处理器用不了时才下载 CPU 版
     */
    fun install(thenEnable: Boolean) =
        // 本来就开着时不用记：记下来的话，下载途中关掉，断网续传完又会打开
        install(environment.background.newRequest(thenEnable = thenEnable && !local.value.enabled))

    private fun install(request: ModelDownloadRequest) {
        if (userInstalling || !advice.supported) return
        enableWhenInstalled = request.thenEnable
        environment.background.start(request)
        startInstall(Preparing, ::showInstall) {
            val manifest = latestManifest()
            val target = installTarget(manifest)
            val status = local.value.accelerated
            val available = withContext(environment.ioDispatcher) { installer.canInstall(status.accelerator, manifest, target) }
            if (status.isPreferred(local.value.compute, available)) {
                installingFor = status.accelerator
                installer.installFor(status.accelerator, manifest, target, ::showProgress)
            } else {
                installer.install(manifest, target, ::showProgress)
            }
            finishInstall(manifest)
        }
    }

    /** 已经有 CPU 版时，再下载用加速处理器算选中的模型要的文件；期间继续用 CPU */
    fun installAccelerator() = local.value.accelerated.accelerator.let { installFor(it, environment.background.newRequest(accelerator = it)) }

    private fun installFor(accelerator: KaraokeAccelerator, request: ModelDownloadRequest) {
        if (userInstalling || accelerator !in local.value.accelerators) return
        environment.background.start(request)
        startInstall(Preparing, { showInstall(accelerator, it) }, target = accelerator) {
            val manifest = latestManifest()
            installer.installFor(accelerator, manifest, installTarget(manifest), ::showProgress)
            finishInstall(manifest, retried = accelerator)
        }
    }

    /** 后台任务从断开的地方接着下，还是用户当时要的那一次 */
    internal fun download(request: ModelDownloadRequest) = request.accelerator?.let { installFor(it, request) } ?: install(request)

    // 改选或删掉模型以后，还在等网络的那次下载不再是用户想要的；正在进行的由取消按钮结束
    private fun dropWaitingDownload() {
        if (!userInstalling) environment.background.drop()
    }

    private fun showInstall(next: KaraokeInstallState) = change(reason = null) { it.copy(install = next) }

    private fun showInstall(accelerator: KaraokeAccelerator, next: KaraokeInstallState) =
        change(reason = null) { state -> state.withAccelerator(accelerator) { it.copy(install = next) } }

    fun cancelInstall() {
        enableWhenInstalled = false
        environment.background.drop()
        val cancelled = installJob
        cancelled?.cancel()
        scope.launch {
            refreshInstalled()
            // 取消时可能正在换文件：新的已经放好、旧的已经删掉，等它退出后再核对一遍
            cancelled?.join()
            refreshInstalled()
        }
    }

    /** 导入用户选中的文件，代替还在等网络的下载；thenEnable 只在之前没有可用模型时起作用 */
    internal fun importFiles(sources: List<KaraokeImportSource>, thenEnable: Boolean) {
        if (userInstalling || sources.isEmpty()) return
        environment.background.drop()
        enableWhenInstalled = thenEnable && activeModel(local.value) == null
        startInstall(KaraokeInstallState.Importing, ::showInstall) {
            installer.importFiles(sources)
            withContext(environment.ioDispatcher) { installer.cachedManifest() }?.let { finishInstall(it) }
                ?: change("imported") { it.copy(install = KaraokeInstallState.NotInstalled) }
        }
    }

    // 上一个任务取消后可能还在收尾，它用的是同一批临时文件，等它退出再开始
    private fun startInstall(
        first: KaraokeInstallState,
        show: (KaraokeInstallState) -> Unit,
        target: KaraokeAccelerator? = null,
        block: suspend () -> Unit
    ) {
        val previous = listOfNotNull(installJob, catalogJob)
        previous.forEach { it.cancel() }
        addingLight = false
        // 后台任务叫起下载之后马上会看状态，不能等协程真正开始才改
        show(first)
        installingFor = target
        installJob = scope.launch {
            previous.joinAll()
            show(first)
            runInstallStep(onFailure = { show(KaraokeInstallState.Failed(it)) }, block)
        }
    }

    fun deleteModel(id: String) {
        val model = local.value.manifest?.model(id) ?: return
        if (model.tier == selectedModel(local.value)?.tier) dropWaitingDownload()
        scope.launch {
            if (activeModel(local.value)?.tier == model.tier) setEnabled(false)
            withContext(environment.ioDispatcher) { local.value.manifest?.let { installer.delete(it, model) } }
            refreshInstalled()
        }
    }

    // 优先用最新清单；连不上时退回上次保存的，已经下载过清单的用户不受影响
    private suspend fun latestManifest(): KaraokeManifest = try {
        installer.refreshManifest()
    } catch (error: KaraokeInstallException) {
        local.value.manifest ?: throw error
    }

    private suspend fun finishInstall(manifest: KaraokeManifest, retried: KaraokeAccelerator? = null) {
        environment.runtime.retryLoading()
        adoptManifest(manifest, finishing = true)
        val enable = enableWhenInstalled
        enableWhenInstalled = false
        // 换了计算方式或模型，以前测出的速度和内存限制不再适用
        change("installed") { it.copy(failedModelId = null).withoutLimits() }
        // 加速处理器出过的问题，只有重新装了它要的文件才再试；普通安装不能解除崩溃保护
        retried?.let(::clearAcceleratorIssue)
        if (enable) setEnabled(true)
    }

    private suspend fun runInstallStep(onFailure: (KaraokeInstallFailure) -> Unit, block: suspend () -> Unit) {
        try {
            block()
        } catch (error: KaraokeInstallException) {
            NPLogger.w(TAG, "install step failed: ${error.failure} cause=${error.cause}")
            enableWhenInstalled = false
            onFailure(error.failure)
        }
    }

    /** finishing 为 true 表示安装刚结束，这时由刷新写出安装结果 */
    private suspend fun adoptManifest(manifest: KaraokeManifest, finishing: Boolean = false) {
        keepChosenTier(manifest)
        change(reason = null) { it.copy(manifest = manifest) }
        refreshInstalled(finishing)
    }

    // 先接管新清单再决定装哪个：中途取消或下载失败时，界面上的状态才和磁盘一致，也才知道有没有 NPU 版可以换成 CPU 版
    private suspend fun installTarget(manifest: KaraokeManifest): KaraokeManifestModel {
        adoptManifest(manifest)
        return checkNotNull(selectedModel(local.value))
    }

    // 选过的模型出了新版，旧版已经删掉：改选同一档位的新版，否则会退回设备推荐的档位
    private fun keepChosenTier(next: KaraokeManifest) {
        val chosen = local.value.manifest?.model(local.value.settings.preferredModelId) ?: return
        if (next.model(chosen.id) != null) return
        val successor = next.models.firstOrNull { it.tier == chosen.tier } ?: return
        val updated = local.value.settings.copy(preferredModelId = successor.id)
        change("successor=${successor.id}") { it.copy(settings = updated) }
        scheduleSave(updated)
    }

    private suspend fun refreshInstalled(finishing: Boolean = false) {
        val current = local.value
        val manifest = current.manifest
        if (manifest == null) {
            change(reason = null) { it.copy(install = KaraokeInstallState.NotInstalled) }
            return
        }
        val target = selectedModel(current)
        val files = withContext(environment.ioDispatcher) { installer.installedFiles(manifest, target) }
        // 进行中的安装由它自己结束，刷新不覆盖，否则进度和取消按钮会消失
        val installing = !finishing && userInstalling
        change("models=${files.cpuIds} accelerated=${files.accelerators.mapValues { it.value.installedIds }}") {
            it.copy(
                installedIds = files.cpuIds,
                cpuPendingBytes = files.cpuPendingBytes,
                tierBytes = files.tierBytes,
                accelerators = it.accelerators.mapValues { (accelerator, status) ->
                    status.refreshed(files.accelerators[accelerator] ?: KaraokeAcceleratorFiles(), target?.id, keepRunning = installing)
                },
                install = it.install.refreshed(installed = false, keepRunning = installing)
            )
        }
    }

    // 编译期间可能删掉了模型，编译结果就没用了；下载失败的提示要留着，所以只更新占用
    private suspend fun refreshNetworks() {
        val manifest = local.value.manifest ?: return
        val target = selectedModel(local.value)
        val asked = local.value.accelerators
        val (sizes, rejected) = withContext(environment.ioDispatcher) {
            installer.deleteUnusedNetworks(manifest)
            installer.installedFiles(manifest, target).tierBytes to installer.supportedAccelerators.filter(installer::isRejected)
        }
        change(reason = null) { it.copy(tierBytes = sizes) }
        // 等不及换走以后才核对完的，推理线程不会来报告；读的时候用户重试过，读到的就是旧记录，不算
        for (accelerator in rejected) {
            val status = local.value.accelerators.getValue(accelerator)
            if (status.issue == null && status.retries == asked.getValue(accelerator).retries) markFailed(accelerator, KaraokeAcceleratorIssue.FAILED)
        }
    }

    // 选中的模型按现在的计算方式是不是已经能用；换处理器或加速处理器出错都会改变结论，所以每次都重新算
    private fun isCovered(state: ControllerState): Boolean =
        selectedModel(state)?.let { state.accelerated.covers(it.id, state.compute, state.installedIds) } == true

    // 进行中和失败的状态要留给用户看，由下一次刷新结束
    private fun settledInstall(state: ControllerState): KaraokeInstallState = when (state.install) {
        KaraokeInstallState.Installed, KaraokeInstallState.NotInstalled ->
            if (isCovered(state)) KaraokeInstallState.Installed else KaraokeInstallState.NotInstalled
        else -> state.install
    }

    private fun pendingBytesOf(state: ControllerState): Long {
        val available = selectedModel(state)?.id in state.accelerated.availableIds
        return when {
            isCovered(state) -> 0L
            state.accelerated.isPreferred(state.compute, available) -> state.accelerated.pendingBytes
            else -> state.cpuPendingBytes
        }
    }

    private fun showProgress(stage: KaraokeDownloadStage, downloadedBytes: Long, totalBytes: Long) {
        scope.launch { reportProgress(KaraokeInstallState.Downloading(stage, downloadedBytes, totalBytes)) }
    }

    private fun reportProgress(progress: KaraokeInstallState.Downloading) {
        // 取消或完成之后才到的进度不再显示
        if (installJob?.isActive != true) return
        val current = local.value
        if (current.install is KaraokeInstallState.Downloading) {
            local.value = current.copy(install = progress)
        } else {
            val running = current.accelerators.values.firstOrNull { it.install is KaraokeInstallState.Downloading } ?: return
            local.value = current.withAccelerator(running.accelerator) { it.copy(install = progress) }
        }
    }

    private fun applyStored(raw: String) {
        if (raw == lastSaved || saveJob?.isActive == true) return
        lastSaved = raw
        val before = local.value
        val settings = KaraokeSettingsCodec.decode(raw)
        change(reason = null) { it.copy(settings = settings) }
        stopUnwantedDownload()
        if (before.manifest != null) {
            if (settings.compute != before.settings.compute) dropWaitingDownload()
            if (settings.preferredModelId != before.settings.preferredModelId) scope.launch { refreshInstalled() }
        }
        // 设置可能来自备份；上次关闭时也可能没删完进程就结束了，这里补上
        deleteUnwantedResults(settings)
    }

    private fun deleteUnwantedResults(settings: KaraokeSettings) {
        if (settings.reuseResults) return
        scope.launch(environment.ioDispatcher) { environment.runtime.clearResults() }
    }

    private fun scheduleSave(settings: KaraokeSettings) {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SAVE_DELAY_MS)
            val raw = KaraokeSettingsCodec.encode(settings)
            lastSaved = raw
            environment.saveSettings(raw)
        }
    }

    private fun applyCondition(condition: KaraokePowerCondition) {
        if (!local.value.enabled) return
        change("power=$condition") { it.withCondition(condition) }
    }

    private fun ControllerState.withCondition(next: KaraokePowerCondition) = copy(condition = next, heat = heat.next(next))

    private val ControllerState.isShortOfMemory: Boolean
        get() = shortOfMemoryIds.isNotEmpty() || accelerators.values.any { it.issue == KaraokeAcceleratorIssue.LOW_MEMORY }

    private fun ControllerState.withoutMemoryShortage() = copy(
        shortOfMemoryIds = emptySet(),
        accelerators = accelerators.mapValues { (_, status) -> if (status.issue == KaraokeAcceleratorIssue.LOW_MEMORY) status.copy(issue = null) else status }
    )

    private fun ControllerState.withoutLimits() = copy(tooSlowIds = emptySet(), shortOfMemoryIds = emptySet())

    // 换了处理器或要求重试之后，需要的可能是另一个版本，上一次下载失败的提示不再适用
    private fun ControllerState.withoutInstallFailure() = copy(
        install = install.withoutFailure(),
        accelerators = accelerators.mapValues { (_, status) -> status.copy(install = status.install.withoutFailure()) }
    )

    private inner class RuntimeEvents : KaraokeRuntimeEvents {
        override fun onWindowMeasured(modelId: String, audioSeconds: Double, computeSeconds: Double, bufferedSeconds: Float) {
            scope.launch {
                val current = local.value
                if (!current.enabled || activeModel(current)?.id != modelId) return@launch
                if (!tuner.onWindow(audioSeconds, computeSeconds, bufferedSeconds)) return@launch
                change("speed") { if (tuner.exhausted) it.copy(tooSlowIds = it.tooSlowIds + modelId) else it }
            }
        }

        override fun onLoadFailed(model: KaraokeModelSpec) = whileUsing(model) {
            change("load_failed=${model.id}") { it.copy(failedModelId = model.id) }
        }

        override fun onMemoryShort(model: KaraokeModelSpec) = whileUsing(model) { markShortOfMemory(model.id) }

        override fun onAcceleratorUnavailable(model: KaraokeModelSpec, issue: KaraokeAcceleratorIssue) {
            // 要读盘，在推理线程上先问好
            val compiling = model.accelerated?.needsSetup == true
            whileUsing(model) {
                // CPU 版要的内存差不多，没装的话不值得为此去下载：按内存不足处理，先换更轻的模型；现场编译要的多得多，不算
                val cpuNeedsAsMuch = !compiling && model.id !in local.value.installedIds
                if (issue == KaraokeAcceleratorIssue.LOW_MEMORY && cpuNeedsAsMuch) markShortOfMemory(model.id)
                else model.accelerated?.let { markFailed(it.runtime.accelerator, issue) }
            }
        }

        override fun onSetupEnded() {
            scope.launch {
                // 编译占了很多内存，这段时间因为内存不够停用的现在可以再试
                if (local.value.isShortOfMemory) {
                    environment.runtime.retryLoading()
                    change("setup_ended") { it.withoutMemoryShortage() }
                }
                refreshNetworks()
            }
        }

        private fun markShortOfMemory(id: String) = change("memory=$id") { it.copy(shortOfMemoryIds = it.shortOfMemoryIds + id) }

        // 换模型、换处理器或换上新权重之后才到的失败不算，否则好的那份也会被停用；新旧权重可能同一个 id，所以比对整份规格
        private fun whileUsing(model: KaraokeModelSpec, record: () -> Unit) {
            scope.launch {
                if (specInUse(local.value) == model) {
                    record()
                } else {
                    // 文件可能刚换掉还没有重新发布，先发布现在该用的；再让推理线程忘掉那次失败，以后换回来时才会重新试
                    change(reason = null) { it }
                    environment.runtime.retryLoading()
                }
            }
        }
    }

    private fun recommendation(state: ControllerState): KaraokeModelTier {
        val manifest = state.manifest ?: return advice.recommendedTier
        val ultra = manifest.models.firstOrNull { it.tier == KaraokeModelTier.ULTRA } ?: return KaraokeModelTier.STANDARD
        return environment.profile.recommendedTier(ultra.memoryMb)
    }

    private fun selectedModel(state: ControllerState): KaraokeManifestModel? =
        state.manifest?.choose(state.settings.preferredModelId, recommendation(state))

    private fun choiceOf(state: ControllerState): KaraokeModelChoice = chooseKaraokeModel(
        selected = selectedModel(state),
        installed = state.accelerated.usableIds(state.compute, state.installedIds).let { ids -> state.manifest?.models.orEmpty().filter { it.id in ids } },
        conditions = KaraokeModelConditions(
            adaptive = state.heat.forced || state.settings.performanceMode == KaraokePerformanceMode.AUTO,
            powerSave = state.condition.powerSave,
            coolingDown = state.heat.easing,
            tooSlowIds = state.tooSlowIds,
            shortOfMemoryIds = state.shortOfMemoryIds
        )
    )

    private fun activeModel(state: ControllerState): KaraokeManifestModel? = choiceOf(state).model

    /** 现在的决定是用哪个加速处理器，null 是 CPU */
    private fun acceleratorInUse(state: ControllerState): KaraokeAccelerator? =
        state.accelerated.takeIf { it.runs(activeModel(state)?.id, state.compute, state.installedIds) }?.accelerator

    private fun specInUse(state: ControllerState): KaraokeModelSpec? =
        activeModel(state)?.let { installer.specOf(it, acceleratorInUse(state)) }

    private fun blockerOf(state: ControllerState): KaraokeBlocker? = when {
        !advice.supported -> KaraokeBlocker.UNSUPPORTED_DEVICE
        activeModel(state) == null -> KaraokeBlocker.NOT_INSTALLED
        activeModel(state)?.id == state.failedModelId -> KaraokeBlocker.LOAD_FAILED
        activeModel(state)?.id in state.shortOfMemoryIds -> KaraokeBlocker.LOW_MEMORY
        state.heat.stopped -> KaraokeBlocker.THERMAL
        else -> null
    }

    private fun change(reason: String?, transform: (ControllerState) -> ControllerState) {
        val previous = local.value
        val changed = transform(previous).let { it.copy(install = settledInstall(it)) }
        // 之前测到的速度是另一个模型或另一个处理器的
        val switched = acceleratorInUse(changed) != acceleratorInUse(previous)
        if (switched || activeModel(changed)?.id != activeModel(previous)?.id) tuner.reset()
        val next = changed.copy(tuning = tuner.resolve(changed.settings, advice, changed.condition, changed.heat))
        local.value = next
        if (reason != null) NPLogger.d(TAG, "state change: $reason enabled=${next.enabled} tuning=${next.tuning}")
        val snapshot = KaraokeRuntimeSnapshot(
            enabled = next.enabled,
            gains = MixGains(next.settings.vocalLevel, next.settings.accompanimentLevel),
            model = specInUse(next),
            tuning = next.tuning,
            blocker = blockerOf(next),
            reuseResults = next.settings.reuseResults,
            powerLimited = tuner.powerLimited
        )
        environment.runtime.publish(snapshot)
        // 开关没动，模型来了或没了、音量改了，播放器也要知道还要不要解码后的声音
        val pcmChanged = snapshot.needsPcm != neededPcm
        neededPcm = snapshot.needsPcm
        if (pcmChanged && previous.enabled && next.enabled) environment.onPcmDemandChanged()
    }

    private fun toUiState(state: ControllerState, stats: KaraokeRuntimeStats) = KaraokeUiState(
        enabled = state.enabled,
        settings = state.settings.copy(compute = state.compute),
        install = state.install,
        models = state.manifest?.latestModels.orEmpty().map { infoOf(state, it) },
        selectedModelId = selectedModel(state)?.id.orEmpty(),
        activeModelId = activeModel(state)?.id.orEmpty(),
        fallback = choiceOf(state).fallback,
        pendingDownloadBytes = pendingBytesOf(state),
        runtime = stats,
        advice = advice.copy(recommendedTier = recommendation(state)),
        computeChoices = computeChoicesFor(installer.supportedAccelerators),
        accelerated = acceleratedStateOf(state),
        appliedTuning = state.tuning
    )

    private fun acceleratedStateOf(state: ControllerState) = KaraokeAcceleratorState(
        accelerator = state.accelerated.accelerator,
        trial = !state.accelerated.automatic,
        offered = selectedModel(state)?.let { installer.offers(state.accelerated.accelerator, it) } == true,
        install = state.accelerated.install,
        pendingBytes = state.accelerated.pendingBytes,
        active = acceleratorInUse(state) != null,
        issue = state.accelerated.issue
    )

    // 界面上每个档位只有一行：新版还没下载而旧版还在时也算装了，否则旧版占着空间却删不掉
    private fun infoOf(state: ControllerState, model: KaraokeManifestModel): KaraokeModelInfo {
        // 只给另一个加速处理器装过的也占着空间，同样要能删
        val installedIds = state.installedIds + state.accelerators.values.flatMap { it.installedIds }
        val installed = state.manifest?.models.orEmpty().any { it.tier == model.tier && it.id in installedIds }
        val accelerated = state.accelerated.takeIf { it.isPreferred(state.compute, model.id in it.availableIds) }
        return KaraokeModelInfo(
            id = model.id,
            tier = model.tier,
            sizeBytes = if (installed) state.tierBytes[model.tier] ?: 0L else model.downloadBytes(accelerated != null),
            installed = installed,
            gigaMacsPerSecond = model.gigaMacsPerSecond,
            memoryMb = model.memoryMb,
            fitsMemory = modelFitsDevice(model.memoryMb, advice.totalMemoryMb),
            downloadsFor = accelerated?.accelerator
        )
    }

    private companion object {
        const val MAX_LIGHT_FAILURES = 3
        val Preparing = KaraokeInstallState.Downloading(
            stage = KaraokeDownloadStage.RUNTIME,
            downloadedBytes = 0L,
            totalBytes = 0L
        )
    }
}
