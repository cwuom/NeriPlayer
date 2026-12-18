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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstallException
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstaller
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeManifest
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeManifestModel
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.core.player.karaoke.device.adviseKaraoke
import moe.ouom.neriplayer.core.player.karaoke.device.modelFitsDevice
import moe.ouom.neriplayer.core.player.karaoke.device.recommendedTier
import moe.ouom.neriplayer.core.player.karaoke.engine.MixGains
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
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

/** 总控对外部的全部依赖 */
internal class KaraokeEnvironment(
    val scope: CoroutineScope,
    val ioDispatcher: CoroutineDispatcher,
    val runtime: KaraokeRuntimePort,
    val runtimeStats: Flow<KaraokeRuntimeStats>,
    val installer: KaraokeInstaller,
    val profile: KaraokeDeviceProfile,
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
    val installedIds: Set<String> = emptySet(),
    val install: KaraokeInstallState = KaraokeInstallState.Unknown,
    val pendingBytes: Long = 0L,
    /** 载入失败的模型；失败通知可能晚到，换了模型之后不能再算到新模型头上 */
    val failedModelId: String? = null,
    val tooSlowIds: Set<String> = emptySet(),
    val shortOfMemoryIds: Set<String> = emptySet(),
    val overheated: Boolean = false,
    /** 发过热，还没有完全降温 */
    val coolingDown: Boolean = false,
    val condition: KaraokePowerCondition = KaraokePowerCondition(),
    val tuning: KaraokeTuning = KaraokeTuning()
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
    private var lastSaved: String? = null
    private var enableWhenInstalled = false

    val state: StateFlow<KaraokeUiState> = combine(local, environment.runtimeStats, ::toUiState)
        .stateIn(scope, SharingStarted.Eagerly, toUiState(local.value, KaraokeRuntimeStats()))

    internal fun start() {
        environment.runtime.setEvents(RuntimeEvents())
        scope.launch { environment.storedSettings.collect(::applyStored) }
        scope.launch { environment.powerCondition.collect(::applyCondition) }
        scope.launch {
            val manifest = withContext(environment.ioDispatcher) { installer.cachedManifest() }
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
        if (modelChanged || next.performanceMode != before.performanceMode) {
            // 用户重新选过，之前测出的限制不再适用，按新的选择重新试
            tuner.reset()
            environment.runtime.retryLoading()
            change("choice") { it.copy(settings = next).withoutLimits() }
        } else {
            change(reason = null) { it.copy(settings = next) }
        }
        if (modelChanged) scope.launch { refreshInstalled() }
        if (before.reuseResults) deleteUnwantedResults(next)
        scheduleSave(next)
    }

    /** 打开面板时向发布页查询有哪些模型；用户还没有点下载，失败时不提示 */
    fun refreshCatalog() {
        if (installJob?.isActive == true || catalogJob?.isActive == true) return
        catalogJob = scope.launch {
            runInstallStep(silent = true) { adoptManifest(installer.refreshManifest()) }
        }
    }

    /** 下载选中的模型（需要时连同运行库）；thenEnable 为 true 时装好后直接开启 */
    fun install(thenEnable: Boolean) {
        if (installJob?.isActive == true || !advice.supported) return
        enableWhenInstalled = thenEnable
        startInstall {
            change(reason = null) { it.copy(install = Preparing) }
            val manifest = latestManifest()
            installer.install(manifest, installTarget(manifest)) { stage, downloaded, total ->
                scope.launch { reportProgress(KaraokeInstallState.Downloading(stage, downloaded, total)) }
            }
            finishInstall(manifest)
        }
    }

    fun cancelInstall() {
        enableWhenInstalled = false
        installJob?.cancel()
        scope.launch { refreshInstalled() }
    }

    /** 导入用户选中的文件；之前还没有可用模型时，装好后直接开启，与下载一致 */
    internal fun importFiles(sources: List<KaraokeImportSource>) {
        if (installJob?.isActive == true || sources.isEmpty()) return
        enableWhenInstalled = activeModel(local.value) == null
        startInstall {
            change(reason = null) { it.copy(install = KaraokeInstallState.Importing) }
            installer.importFiles(sources)
            withContext(environment.ioDispatcher) { installer.cachedManifest() }?.let { finishInstall(it) }
                ?: change("imported") { it.copy(install = KaraokeInstallState.NotInstalled) }
        }
    }

    // 上一个任务取消后可能还在收尾，它用的是同一批临时文件，等它退出再开始
    private fun startInstall(block: suspend () -> Unit) {
        val previous = listOfNotNull(installJob, catalogJob)
        previous.forEach { it.cancel() }
        installJob = scope.launch {
            previous.joinAll()
            runInstallStep(silent = false, block)
        }
    }

    fun deleteModel(id: String) {
        val model = local.value.manifest?.model(id) ?: return
        scope.launch {
            if (activeModel(local.value)?.id == id) setEnabled(false)
            withContext(environment.ioDispatcher) { installer.delete(model) }
            refreshInstalled()
        }
    }

    // 优先用最新清单；连不上时退回上次保存的，已经下载过清单的用户不受影响
    private suspend fun latestManifest(): KaraokeManifest = try {
        installer.refreshManifest()
    } catch (error: KaraokeInstallException) {
        local.value.manifest ?: throw error
    }

    private suspend fun finishInstall(manifest: KaraokeManifest) {
        environment.runtime.retryLoading()
        adoptManifest(manifest)
        val enable = enableWhenInstalled
        enableWhenInstalled = false
        change("installed") { it.copy(failedModelId = null) }
        if (enable) setEnabled(true)
    }

    private suspend fun runInstallStep(silent: Boolean, block: suspend () -> Unit) {
        try {
            block()
        } catch (error: KaraokeInstallException) {
            NPLogger.w(TAG, "install step failed: ${error.failure} cause=${error.cause}")
            enableWhenInstalled = false
            if (!silent) change(reason = null) { it.copy(install = KaraokeInstallState.Failed(error.failure)) }
        }
    }

    private suspend fun adoptManifest(manifest: KaraokeManifest) {
        keepChosenTier(manifest)
        change(reason = null) { it.copy(manifest = manifest) }
        refreshInstalled()
    }

    // 和装好后 keepChosenTier 改选的是同一个模型，否则装的是推荐档，选中的却是没装的新版
    private fun installTarget(manifest: KaraokeManifest): KaraokeManifestModel =
        successorOf(manifest) ?: checkNotNull(selectedModel(local.value.copy(manifest = manifest)))

    // 选过的模型出了新版，旧版已经删掉：改选同一档位的新版，否则会退回设备推荐的档位
    private fun keepChosenTier(next: KaraokeManifest) {
        val successor = successorOf(next) ?: return
        val updated = local.value.settings.copy(preferredModelId = successor.id)
        change("successor=${successor.id}") { it.copy(settings = updated) }
        scheduleSave(updated)
    }

    private fun successorOf(next: KaraokeManifest): KaraokeManifestModel? {
        val chosen = local.value.manifest?.model(local.value.settings.preferredModelId) ?: return null
        if (next.model(chosen.id) != null) return null
        return next.models.firstOrNull { it.tier == chosen.tier }
    }

    private suspend fun refreshInstalled() {
        val current = local.value
        val manifest = current.manifest
        if (manifest == null) {
            change(reason = null) { it.copy(install = KaraokeInstallState.NotInstalled) }
            return
        }
        val target = selectedModel(current)
        val (installed, pending) = withContext(environment.ioDispatcher) {
            manifest.models.filter(installer::isInstalled).map { it.id }.toSet() to
                (target?.let { installer.pendingBytes(manifest, it) } ?: 0L)
        }
        change("models=$installed") {
            it.copy(
                installedIds = installed,
                pendingBytes = pending,
                install = if (target != null && target.id in installed) {
                    KaraokeInstallState.Installed
                } else {
                    KaraokeInstallState.NotInstalled
                }
            )
        }
    }

    private fun reportProgress(progress: KaraokeInstallState.Downloading) {
        // 取消或完成之后才到的进度不再显示
        if (installJob?.isActive != true || local.value.install !is KaraokeInstallState.Downloading) return
        local.value = local.value.copy(install = progress)
    }

    private fun applyStored(raw: String) {
        if (raw == lastSaved || saveJob?.isActive == true) return
        lastSaved = raw
        val settings = KaraokeSettingsCodec.decode(raw)
        change(reason = null) { it.copy(settings = settings) }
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

    private inner class RuntimeEvents : KaraokeRuntimeEvents {
        override fun onWindowMeasured(modelId: String, audioSeconds: Double, computeSeconds: Double, bufferedSeconds: Float) {
            scope.launch {
                val current = local.value
                if (!current.enabled || activeModel(current)?.id != modelId) return@launch
                if (!tuner.onWindow(audioSeconds, computeSeconds, bufferedSeconds)) return@launch
                change("speed") { if (tuner.exhausted) it.copy(tooSlowIds = it.tooSlowIds + modelId) else it }
            }
        }

        override fun onLoadFailed(modelId: String) {
            scope.launch { change("load_failed=$modelId") { it.copy(failedModelId = modelId) } }
        }

        override fun onMemoryShort(modelId: String) {
            scope.launch { change("memory=$modelId") { it.copy(shortOfMemoryIds = it.shortOfMemoryIds + modelId) } }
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
        installed = state.manifest?.models.orEmpty().filter { it.id in state.installedIds },
        conditions = KaraokeModelConditions(
            adaptive = state.settings.performanceMode == KaraokePerformanceMode.AUTO,
            powerSave = state.condition.powerSave,
            coolingDown = state.coolingDown,
            tooSlowIds = state.tooSlowIds,
            shortOfMemoryIds = state.shortOfMemoryIds
        )
    )

    private fun activeModel(state: ControllerState): KaraokeManifestModel? = choiceOf(state).model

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
        val changed = transform(previous)
        // 之前测到的速度是另一个模型的
        if (activeModel(changed)?.id != activeModel(previous)?.id) tuner.reset()
        val next = changed.copy(tuning = tuner.resolve(changed.settings, advice, changed.condition, changed.coolingDown))
        local.value = next
        if (reason != null) NPLogger.d(TAG, "state change: $reason enabled=${next.enabled} tuning=${next.tuning}")
        environment.runtime.publish(
            KaraokeRuntimeSnapshot(
                enabled = next.enabled,
                gains = MixGains(next.settings.vocalLevel, next.settings.accompanimentLevel),
                model = activeModel(next)?.let(installer::specOf),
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
        models = state.manifest?.latestModels.orEmpty().map { infoOf(it, it.id in state.installedIds) },
        selectedModelId = selectedModel(state)?.id.orEmpty(),
        activeModelId = activeModel(state)?.id.orEmpty(),
        fallback = choiceOf(state).fallback,
        pendingDownloadBytes = state.pendingBytes,
        runtime = stats,
        advice = advice.copy(recommendedTier = recommendation(state)),
        appliedTuning = state.tuning
    )

    private fun infoOf(model: KaraokeManifestModel, installed: Boolean) = KaraokeModelInfo(
        id = model.id,
        tier = model.tier,
        sizeBytes = model.file.sizeBytes,
        installed = installed,
        gigaMacsPerSecond = model.gigaMacsPerSecond,
        memoryMb = model.memoryMb,
        fitsMemory = modelFitsDevice(model.memoryMb, advice.totalMemoryMb)
    )

    private companion object {
        val Preparing = KaraokeInstallState.Downloading(
            stage = KaraokeDownloadStage.RUNTIME,
            downloadedBytes = 0L,
            totalBytes = 0L
        )
    }
}
