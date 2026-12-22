package moe.ouom.neriplayer.core.player.karaoke

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.assets.BackgroundDownload
import moe.ouom.neriplayer.core.player.assets.ModelDownloadRequest
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstallException
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstaller
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeManifest
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeManifestModel
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNpuGuard
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.core.player.karaoke.device.adviseKaraoke
import moe.ouom.neriplayer.core.player.karaoke.device.modelFitsDevice
import moe.ouom.neriplayer.core.player.karaoke.device.recommendedTier
import moe.ouom.neriplayer.core.player.karaoke.engine.MixGains
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelInfo
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeNpuIssue
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeNpuState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokePerformanceMode
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeRuntimeStats
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettings
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettingsCodec
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState

private const val TAG = "NERI-Karaoke"
private const val SAVE_DELAY_MS = 400L

/** 总控对外部的全部依赖 */
internal class KaraokeEnvironment(
    val scope: CoroutineScope,
    val ioDispatcher: CoroutineDispatcher,
    val runtime: KaraokeRuntimePort,
    val runtimeStats: Flow<KaraokeRuntimeStats>,
    val installer: KaraokeInstaller,
    val background: BackgroundDownload,
    val profile: KaraokeDeviceProfile,
    val npuGuard: KaraokeNpuGuard,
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
    /** 装了 CPU 版的模型；只装了 NPU 版的记在 [npu] 里 */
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
    val overheated: Boolean = false,
    /** 发过热，还没有完全降温 */
    val coolingDown: Boolean = false,
    val condition: KaraokePowerCondition = KaraokePowerCondition(),
    val tuning: KaraokeTuning = KaraokeTuning(),
    val npu: KaraokeNpuStatus = KaraokeNpuStatus()
)

/**
 * 卡拉 OK 的总控：保存设置、管理模型安装，并把当前决定发布给播放线程和推理线程
 * 所有公开方法都在主线程调用，状态只在主线程修改
 */
class KaraokeController internal constructor(private val environment: KaraokeEnvironment) {
    private val scope = environment.scope
    private val advice = adviseKaraoke(environment.profile)
    private val installer = environment.installer
    private val tuner = KaraokeAutoTuner()
    private val local = MutableStateFlow(ControllerState())
    private var catalogJob: Job? = null
    private var installJob: Job? = null
    private var saveJob: Job? = null
    private var npuRetryJob: Job? = null
    private var lastSaved: String? = null
    private var enableWhenInstalled = false

    val state: StateFlow<KaraokeUiState> = combine(local, environment.runtimeStats, ::toUiState)
        .stateIn(scope, SharingStarted.Eagerly, toUiState(local.value, KaraokeRuntimeStats()))

    /** 后台任务要跟着的那次下载；单独补下 NPU 版时，已经装好的 CPU 版不算完成 */
    internal fun downloads(request: ModelDownloadRequest): Flow<KaraokeInstallState> =
        local.map { if (request.npuOnly && it.install != KaraokeInstallState.Unknown) it.npu.install else it.install }

    internal fun start() {
        environment.runtime.setEvents(RuntimeEvents())
        scope.launch { environment.storedSettings.collect(::applyStored) }
        scope.launch { environment.powerCondition.collect(::applyCondition) }
        scope.launch {
            val (manifest, npuBlocked) = withContext(environment.ioDispatcher) {
                installer.clearLeftoverImports()
                installer.cachedManifest() to environment.npuGuard.blocked
            }
            if (npuBlocked) change("npu_blocked") { it.copy(npu = it.npu.copy(issue = KaraokeNpuIssue.FAILED)) }
            if (manifest == null) change("no_manifest") { it.copy(install = KaraokeInstallState.NotInstalled) }
            else adoptManifest(manifest)
        }
    }

    /** 没有可用模型时不会开启，返回 false，界面据此引导安装 */
    fun setEnabled(enabled: Boolean): Boolean {
        if (enabled && (!advice.supported || activeModel(local.value) == null)) return false
        if (local.value.enabled == enabled) return true
        tuner.reset()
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
            // 用户重新选过，之前测出的限制不再适用，按新的选择重新试；NPU 出过错时，只有改选处理器才算要求再试 NPU
            // 载入失败只记了模型，换了处理器载入的就是另一份文件，同一个模型也要重新试
            retryChoice(retryNpu = computeChanged && next.compute != KaraokeCompute.CPU) {
                val chosen = it.copy(settings = next, failedModelId = it.failedModelId.takeUnless { computeChanged })
                if (computeChanged) chosen.withoutInstallFailure() else chosen
            }
        } else {
            change(reason = null) { it.copy(settings = next) }
        }
        if (modelChanged || computeChanged) dropWaitingDownload()
        if (modelChanged) scope.launch { refreshInstalled() }
        if (before.reuseResults) deleteUnwantedResults(next)
        scheduleSave(next)
    }

    /** NPU 出过错之后，用户要求再试一次 */
    fun retryNpu() = retryChoice(retryNpu = true) { it.withoutInstallFailure() }

    private fun retryChoice(retryNpu: Boolean, transform: (ControllerState) -> ControllerState) {
        tuner.reset()
        environment.runtime.retryLoading()
        change("choice") { transform(it).withoutLimits() }
        if (retryNpu) clearNpuIssue()
    }

    // 先擦掉以前的记录再改用 NPU；反过来的话，擦掉的可能是推理线程刚为这次尝试记下的那一笔
    private fun clearNpuIssue() {
        if (local.value.npu.issue == null || npuRetryJob?.isActive == true) return
        npuRetryJob = scope.launch {
            withContext(environment.ioDispatcher) { environment.npuGuard.passed() }
            change("npu_retry") { it.copy(npu = it.npu.copy(issue = null)) }
        }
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
     * 能用 NPU 的设备只下载 NPU 版，选了 CPU 或 NPU 用不了时才下载 CPU 版
     */
    fun install(thenEnable: Boolean) = install(environment.background.newRequest(thenEnable = thenEnable))

    private fun install(request: ModelDownloadRequest) {
        if (installJob?.isActive == true || !advice.supported) return
        enableWhenInstalled = request.thenEnable
        environment.background.start(request)
        startInstall(Preparing, ::showInstall) {
            val manifest = latestManifest()
            val target = installTarget(manifest)
            val available = withContext(environment.ioDispatcher) { installer.canInstallNpu(manifest, target) }
            if (local.value.npu.prefersNpu(local.value.settings.compute, available)) {
                installer.installNpu(manifest, target, ::showProgress)
            } else {
                installer.install(manifest, target, ::showProgress)
            }
            finishInstall(manifest)
        }
    }

    /** 已经有 CPU 版时，再下载选中模型的 NPU 版；期间继续用 CPU */
    fun installNpu() = installNpu(environment.background.newRequest(npuOnly = true))

    private fun installNpu(request: ModelDownloadRequest) {
        if (installJob?.isActive == true) return
        environment.background.start(request)
        startInstall(Preparing, ::showNpuInstall) {
            val manifest = latestManifest()
            installer.installNpu(manifest, installTarget(manifest), ::showProgress)
            finishInstall(manifest, retryNpu = true)
        }
    }

    /** 后台任务从断开的地方接着下，还是用户当时要的那一次 */
    internal fun download(request: ModelDownloadRequest) = if (request.npuOnly) installNpu(request) else install(request)

    // 改选或删掉模型以后，还在等网络的那次下载不再是用户想要的；正在进行的由取消按钮结束
    private fun dropWaitingDownload() {
        if (installJob?.isActive != true) environment.background.drop()
    }

    private fun showInstall(next: KaraokeInstallState) = change(reason = null) { it.copy(install = next) }

    private fun showNpuInstall(next: KaraokeInstallState) = change(reason = null) { it.copy(npu = it.npu.copy(install = next)) }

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
        if (installJob?.isActive == true || sources.isEmpty()) return
        environment.background.drop()
        enableWhenInstalled = thenEnable && activeModel(local.value) == null
        startInstall(KaraokeInstallState.Importing, ::showInstall) {
            installer.importFiles(sources)
            withContext(environment.ioDispatcher) { installer.cachedManifest() }?.let { finishInstall(it) }
                ?: change("imported") { it.copy(install = KaraokeInstallState.NotInstalled) }
        }
    }

    // 上一个任务取消后可能还在收尾，它用的是同一批临时文件，等它退出再开始
    private fun startInstall(first: KaraokeInstallState, show: (KaraokeInstallState) -> Unit, block: suspend () -> Unit) {
        val previous = listOfNotNull(installJob, catalogJob)
        previous.forEach { it.cancel() }
        // 后台任务叫起下载之后马上会看状态，不能等协程真正开始才改
        show(first)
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

    private suspend fun finishInstall(manifest: KaraokeManifest, retryNpu: Boolean = false) {
        environment.runtime.retryLoading()
        adoptManifest(manifest, finishing = true)
        val enable = enableWhenInstalled
        enableWhenInstalled = false
        // 换了计算方式或模型，以前测出的速度和内存限制不再适用
        change("installed") { it.copy(failedModelId = null).withoutLimits() }
        // NPU 出过的问题只有装了 NPU 版才重新试；普通安装不能解除崩溃保护
        if (retryNpu) clearNpuIssue()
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
        val installing = !finishing && installJob?.isActive == true
        change("models=${files.cpuIds} npu=${files.npuIds}") {
            it.copy(
                installedIds = files.cpuIds,
                cpuPendingBytes = files.cpuPendingBytes,
                tierBytes = files.tierBytes,
                npu = it.npu.refreshed(files, target?.id, keepRunning = installing),
                install = it.install.refreshed(installed = false, keepRunning = installing)
            )
        }
    }

    // 选中的模型按现在的计算方式是不是已经能用；换 CPU、NPU 或 NPU 出错都会改变结论，所以每次都重新算
    private fun isCovered(state: ControllerState): Boolean =
        selectedModel(state)?.let { state.npu.covers(it.id, state.settings.compute, state.installedIds) } == true

    // 进行中和失败的状态要留给用户看，由下一次刷新结束
    private fun settledInstall(state: ControllerState): KaraokeInstallState = when (state.install) {
        KaraokeInstallState.Installed, KaraokeInstallState.NotInstalled ->
            if (isCovered(state)) KaraokeInstallState.Installed else KaraokeInstallState.NotInstalled
        else -> state.install
    }

    private fun pendingBytesOf(state: ControllerState): Long {
        val available = selectedModel(state)?.id in state.npu.availableIds
        return when {
            isCovered(state) -> 0L
            state.npu.prefersNpu(state.settings.compute, available) -> state.npu.pendingBytes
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
        } else if (current.npu.install is KaraokeInstallState.Downloading) {
            local.value = current.copy(npu = current.npu.copy(install = progress))
        }
    }

    private fun applyStored(raw: String) {
        if (raw == lastSaved || saveJob?.isActive == true) return
        lastSaved = raw
        val before = local.value
        val settings = KaraokeSettingsCodec.decode(raw)
        change(reason = null) { it.copy(settings = settings) }
        if (before.manifest != null && settings.preferredModelId != before.settings.preferredModelId) scope.launch { refreshInstalled() }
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

    // 过热停用后要等温度真正降下来再恢复，避免在临界点反复开关
    private fun ControllerState.withCondition(next: KaraokePowerCondition) = copy(
        condition = next,
        overheated = next.overheated || (overheated && next.warm),
        coolingDown = next.warm || (coolingDown && !next.cool)
    )

    private fun ControllerState.withoutLimits() = copy(tooSlowIds = emptySet(), shortOfMemoryIds = emptySet())

    // 换了处理器或要求重试 NPU 之后，需要的可能是另一个版本，上一次下载失败的提示不再适用
    private fun ControllerState.withoutInstallFailure() =
        copy(install = install.withoutFailure(), npu = npu.copy(install = npu.install.withoutFailure()))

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

        override fun onNpuUnavailable(model: KaraokeModelSpec, issue: KaraokeNpuIssue) = whileUsing(model) {
            // CPU 版要的内存差不多，没装的话不值得为此去下载：按内存不足处理，先换更轻的模型
            if (issue == KaraokeNpuIssue.LOW_MEMORY && model.id !in local.value.installedIds) markShortOfMemory(model.id)
            else change("npu=$issue") { it.copy(npu = it.npu.copy(issue = issue)) }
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
        installed = state.npu.usableIds(state.installedIds).let { ids -> state.manifest?.models.orEmpty().filter { it.id in ids } },
        conditions = KaraokeModelConditions(
            adaptive = state.settings.performanceMode == KaraokePerformanceMode.AUTO,
            powerSave = state.condition.powerSave,
            coolingDown = state.coolingDown,
            tooSlowIds = state.tooSlowIds,
            shortOfMemoryIds = state.shortOfMemoryIds
        )
    )

    private fun activeModel(state: ControllerState): KaraokeManifestModel? = choiceOf(state).model

    private fun runsOnNpu(state: ControllerState): Boolean = state.npu.runs(activeModel(state)?.id, state.settings.compute, state.installedIds)

    private fun specInUse(state: ControllerState): KaraokeModelSpec? =
        activeModel(state)?.let { installer.specOf(it, onNpu = runsOnNpu(state)) }

    private fun blockerOf(state: ControllerState): KaraokeBlocker? = when {
        !advice.supported -> KaraokeBlocker.UNSUPPORTED_DEVICE
        activeModel(state) == null -> KaraokeBlocker.NOT_INSTALLED
        activeModel(state)?.id == state.failedModelId -> KaraokeBlocker.LOAD_FAILED
        activeModel(state)?.id in state.shortOfMemoryIds -> KaraokeBlocker.LOW_MEMORY
        state.overheated -> KaraokeBlocker.THERMAL
        else -> null
    }

    private fun change(reason: String?, transform: (ControllerState) -> ControllerState) {
        val previous = local.value
        val changed = transform(previous).let { it.copy(install = settledInstall(it)) }
        val onNpu = runsOnNpu(changed)
        // 之前测到的速度是另一个模型或另一个处理器的
        if (activeModel(changed)?.id != activeModel(previous)?.id || onNpu != runsOnNpu(previous)) tuner.reset()
        val next = changed.copy(tuning = tuner.resolve(changed.settings, advice, changed.condition, changed.coolingDown))
        local.value = next
        if (reason != null) NPLogger.d(TAG, "state change: $reason enabled=${next.enabled} tuning=${next.tuning}")
        environment.runtime.publish(
            KaraokeRuntimeSnapshot(
                enabled = next.enabled,
                gains = MixGains(next.settings.vocalLevel, next.settings.accompanimentLevel),
                model = specInUse(next),
                tuning = next.tuning,
                blocker = blockerOf(next),
                reuseResults = next.settings.reuseResults,
                powerLimited = tuner.powerLimited
            )
        )
    }

    private fun toUiState(state: ControllerState, stats: KaraokeRuntimeStats) = KaraokeUiState(
        enabled = state.enabled,
        settings = state.settings,
        install = state.install,
        models = state.manifest?.latestModels.orEmpty().map { infoOf(state, it) },
        selectedModelId = selectedModel(state)?.id.orEmpty(),
        activeModelId = activeModel(state)?.id.orEmpty(),
        fallback = choiceOf(state).fallback,
        pendingDownloadBytes = pendingBytesOf(state),
        runtime = stats,
        advice = advice.copy(recommendedTier = recommendation(state)),
        npu = npuStateOf(state),
        appliedTuning = state.tuning
    )

    private fun npuStateOf(state: ControllerState) = KaraokeNpuState(
        supported = installer.supportsNpu,
        offered = selectedModel(state)?.let(installer::offersNpu) == true,
        install = state.npu.install,
        pendingBytes = state.npu.pendingBytes,
        active = runsOnNpu(state),
        issue = state.npu.issue
    )

    // 界面上每个档位只有一行：新版还没下载而旧版还在时也算装了，否则旧版占着空间却删不掉
    private fun infoOf(state: ControllerState, model: KaraokeManifestModel): KaraokeModelInfo {
        val installedIds = state.installedIds + state.npu.installedIds
        val installed = state.manifest?.models.orEmpty().any { it.tier == model.tier && it.id in installedIds }
        val prefersNpu = state.npu.prefersNpu(state.settings.compute, model.id in state.npu.availableIds)
        return KaraokeModelInfo(
            id = model.id,
            tier = model.tier,
            sizeBytes = if (installed) state.tierBytes[model.tier] ?: 0L else model.downloadBytes(prefersNpu),
            installed = installed,
            gigaMacsPerSecond = model.gigaMacsPerSecond,
            memoryMb = model.memoryMb,
            fitsMemory = modelFitsDevice(model.memoryMb, advice.totalMemoryMb),
            downloadsNpu = prefersNpu
        )
    }

    private companion object {
        val Preparing = KaraokeInstallState.Downloading(
            stage = KaraokeDownloadStage.RUNTIME,
            downloadedBytes = 0L,
            totalBytes = 0L
        )
    }
}
