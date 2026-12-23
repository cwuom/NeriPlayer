package moe.ouom.neriplayer.core.player.lyrics.align

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.assets.BackgroundDownload
import moe.ouom.neriplayer.core.player.assets.ModelDownloadRequest
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstallException
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignInstaller
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState

/**
 * 逐字对齐的开关，以及模型的下载、导入和删除
 *
 * 开没开只以设置里存的为准；公开方法都在主线程调用
 */
class LyricAlignController internal constructor(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val installer: LyricAlignInstaller,
    private val background: BackgroundDownload,
    storedEnabled: Flow<Boolean>,
    private val saveEnabled: suspend (Boolean) -> Unit,
    storedAlwaysCalibrate: Flow<Boolean>,
    private val saveAlwaysCalibrate: suspend (Boolean) -> Unit
) {
    private val installed = MutableStateFlow<LyricAlignAssets?>(null)
    private val install = MutableStateFlow<KaraokeInstallState>(KaraokeInstallState.Unknown)
    internal val downloads: Flow<KaraokeInstallState> = install
    private var job: Job? = null
    private val working = Mutex()

    val state: StateFlow<LyricAlignSetup> = combine(storedEnabled, install, storedAlwaysCalibrate) { enabled, install, always ->
        LyricAlignSetup(installer.supported, enabled, install, always)
    }.stateIn(scope, SharingStarted.Eagerly, LyricAlignSetup(installer.supported))

    private val settled = combine(state, installed) { setup, files -> setup to files }
        .filter { (setup, _) -> setup.install != KaraokeInstallState.Unknown }

    /** 没有开启或没有装好时为 null；刚启动、还没查清楚时先不给结果 */
    internal val assets: Flow<LyricAlignAssets?> =
        settled.map { (setup, files) -> files.takeIf { setup.enabled } }.distinctUntilChanged()

    /** 装好了就有，不管有没有开启 */
    internal val installedAssets: Flow<LyricAlignAssets?> = settled.map { (_, files) -> files }.distinctUntilChanged()

    internal val alwaysCalibrate: Flow<Boolean> = settled.map { (setup, _) -> setup.alwaysCalibrate }.distinctUntilChanged()

    internal fun start() {
        replaceJob {
            withContext(ioDispatcher) { installer.clearLeftoverImports() }
            settle(readInstalled())
        }
    }

    /** 第一次打开时顺便下载；下载途中关掉就取消，已经下载的部分留着下次接着用 */
    fun setEnabled(enabled: Boolean) {
        if (enabled && !installer.supported) return
        scope.launch { saveEnabled(enabled) }
        if (enabled) download() else cancelDownload()
    }

    fun setAlwaysCalibrate(enabled: Boolean) {
        scope.launch { saveAlwaysCalibrate(enabled) }
    }

    /** 下载失败后重试，或者设置是从别的设备恢复来的，这台设备还没有下载过 */
    fun download() = download(background.newRequest())

    internal fun download(request: ModelDownloadRequest) {
        val idle = install.value == KaraokeInstallState.NotInstalled || install.value is KaraokeInstallState.Failed
        if (!idle || !installer.supported) return
        background.start(request)
        installWith(downloading(0L, 0L)) {
            installer.install { done, total ->
                install.update { if (it is KaraokeInstallState.Downloading) downloading(done, total) else it }
            }
        }
    }

    /** 从系统文件选择器选中的文件安装，用在连不上 GitHub 的时候；只想校准偏移时 [enable] 为假，不动开关 */
    fun importFrom(resolver: ContentResolver, uris: List<Uri>, enable: Boolean = true) =
        importFiles(uris.map { uri -> KaraokeImportSource { resolver.openInputStream(uri) } }, enable)

    /** 选了文件就是想用，顺便打开开关；失败时也留着打开的状态，原因和重试才看得到 */
    internal fun importFiles(sources: List<KaraokeImportSource>, enable: Boolean = true) {
        if (sources.isEmpty() || install.value.busy || !installer.supported) return
        if (enable) scope.launch { saveEnabled(true) }
        background.drop()
        installWith(KaraokeInstallState.Importing) { installer.importFiles(sources) }
    }

    private fun installWith(shown: KaraokeInstallState, block: suspend () -> LyricAlignAssets) {
        install.value = shown
        replaceJob {
            try {
                settle(block())
            } catch (error: KaraokeInstallException) {
                NPLogger.w(TAG, "lyric alignment install failed: ${error.failure} cause=${error.cause}")
                installed.value = readInstalled()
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
        // 应用重启以后这里只知道没有装好，不知道后台还有任务在等网络
        background.drop()
        if (!install.value.busy && install.value !is KaraokeInstallState.Failed) return
        settle(installed.value)
        // 取消时可能刚好装完，旧文件已经删掉，等它收尾以后以存下来的为准
        replaceJob { settle(readInstalled()) }
    }

    private suspend fun readInstalled(): LyricAlignAssets? = withContext(ioDispatcher) { installer.installed() }

    private fun settle(files: LyricAlignAssets?) {
        installed.value = files
        install.value = if (files == null) KaraokeInstallState.NotInstalled else KaraokeInstallState.Installed
    }

    // 取消的任务可能还在收尾，用的是同一批临时文件，真正退出以后下一个才能开始
    private fun replaceJob(block: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch { working.withLock { block() } }
    }

    private fun downloading(done: Long, total: Long) =
        KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, done, total)

    private companion object {
        const val TAG = "LyricAlign"
    }
}
