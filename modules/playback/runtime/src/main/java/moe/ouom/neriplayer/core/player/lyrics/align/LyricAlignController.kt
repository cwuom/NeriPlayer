package moe.ouom.neriplayer.core.player.lyrics.align

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstallException
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignInstaller
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState

/**
 * 逐字对齐的开关，以及模型的下载和删除
 *
 * 开没开只以设置里存的为准；公开方法都在主线程调用
 */
class LyricAlignController internal constructor(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val installer: LyricAlignInstaller,
    storedEnabled: Flow<Boolean>,
    private val saveEnabled: suspend (Boolean) -> Unit
) {
    private val installed = MutableStateFlow<LyricAlignAssets?>(null)
    private val install = MutableStateFlow<KaraokeInstallState>(KaraokeInstallState.Unknown)
    private var job: Job? = null

    val state: StateFlow<LyricAlignSetup> = combine(storedEnabled, install) { enabled, install ->
        LyricAlignSetup(installer.supported, enabled, install)
    }.stateIn(scope, SharingStarted.Eagerly, LyricAlignSetup(installer.supported))

    /** 没有开启或没有装好时为 null；刚启动、还没查清楚时先不给结果 */
    internal val assets: Flow<LyricAlignAssets?> = combine(state, installed) { setup, files -> setup to files }
        .filter { (setup, _) -> setup.install != KaraokeInstallState.Unknown }
        .map { (setup, files) -> files.takeIf { setup.enabled } }
        .distinctUntilChanged()

    internal fun start() {
        job = scope.launch { settle(withContext(ioDispatcher) { installer.installed() }) }
    }

    /** 第一次打开时顺便下载；下载途中关掉就取消，已经下载的部分留着下次接着用 */
    fun setEnabled(enabled: Boolean) {
        if (enabled && !installer.supported) return
        scope.launch { saveEnabled(enabled) }
        if (enabled) download() else cancelDownload()
    }

    /** 下载失败后重试，或者设置是从别的设备恢复来的，这台设备还没有下载过 */
    fun download() {
        val idle = install.value == KaraokeInstallState.NotInstalled || install.value is KaraokeInstallState.Failed
        if (!idle || !installer.supported) return
        install.value = downloading(0L, 0L)
        replaceJob {
            try {
                settle(installer.install { done, total ->
                    install.update { if (it is KaraokeInstallState.Downloading) downloading(done, total) else it }
                })
            } catch (error: KaraokeInstallException) {
                NPLogger.w(TAG, "lyric alignment download failed: ${error.failure} cause=${error.cause}")
                install.value = KaraokeInstallState.Failed(error.failure)
            }
        }
    }

    fun delete() {
        setEnabled(false)
        settle(null)
        replaceJob { withContext(ioDispatcher) { installer.delete() } }
    }

    private fun cancelDownload() {
        if (!install.value.busy) return
        job?.cancel()
        settle(installed.value)
    }

    private fun settle(files: LyricAlignAssets?) {
        installed.value = files
        install.value = if (files == null) KaraokeInstallState.NotInstalled else KaraokeInstallState.Installed
    }

    // 上一个任务取消后可能还在收尾，用的是同一批临时文件，等它退出再开始
    private fun replaceJob(block: suspend () -> Unit) {
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            block()
        }
    }

    private fun downloading(done: Long, total: Long) =
        KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, done, total)

    private companion object {
        const val TAG = "LyricAlign"
    }
}
