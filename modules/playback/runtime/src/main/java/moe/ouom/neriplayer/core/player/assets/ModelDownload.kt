package moe.ouom.neriplayer.core.player.assets

import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState

/** 要从网上下载的本机模型；每一种各有一个后台任务和一条通知 */
enum class ModelDownload(@param:StringRes internal val title: Int) {
    WORD_ALIGNMENT(CoreCommonR.string.model_download_word_alignment),
    VOCAL_SEPARATION(CoreCommonR.string.model_download_vocal_separation);

    internal val workName: String get() = "model_download_${name.lowercase()}"

    internal val notificationId: Int get() = FIRST_NOTIFICATION_ID + ordinal

    private companion object {
        const val FIRST_NOTIFICATION_ID = 0x6100_0001
    }
}

/** 后台任务怎样才算结束 */
internal enum class ModelDownloadOutcome { DONE, TRY_LATER, GIVE_UP }

/**
 * 后台任务看到的一次下载
 *
 * 下载由各自的总控执行，这里只等它结束。应用进程被系统结束以后，[resume] 从上次断开的地方接着下
 */
internal class ModelDownloadTask(
    private val install: Flow<KaraokeInstallState>,
    private val resume: () -> Unit
) {
    suspend fun run(restarted: Boolean, show: suspend (KaraokeInstallState.Downloading) -> Unit): ModelDownloadOutcome {
        if (restarted && install.first { it != KaraokeInstallState.Unknown }.canResume) resume()
        var last: KaraokeInstallState = KaraokeInstallState.Unknown
        install.first { state ->
            last = state
            if (state is KaraokeInstallState.Downloading) show(state)
            !state.busy
        }
        return outcomeOf(last)
    }

    private fun outcomeOf(state: KaraokeInstallState): ModelDownloadOutcome = when {
        state !is KaraokeInstallState.Failed -> ModelDownloadOutcome.DONE
        state.reason == KaraokeInstallFailure.NETWORK -> ModelDownloadOutcome.TRY_LATER
        else -> ModelDownloadOutcome.GIVE_UP
    }
}

private val KaraokeInstallState.canResume: Boolean
    get() = this == KaraokeInstallState.NotInstalled ||
        this is KaraokeInstallState.Failed && reason == KaraokeInstallFailure.NETWORK

/** 后台任务的启动和取消；测试里换成记录调用的实现 */
internal interface ModelDownloadWork {
    fun start(model: ModelDownload)
    fun cancel(model: ModelDownload)
}

/** 下载一开始就排上后台任务；用户取消、关掉或已经装好时把任务撤掉，断网后等着重试的任务留着 */
internal fun CoroutineScope.keepDownloading(
    model: ModelDownload,
    install: Flow<KaraokeInstallState>,
    work: ModelDownloadWork
) = launch {
    // 应用刚启动时留着上次没下完的任务，等它自己恢复
    var before = Phase.IDLE
    install.map(::phaseOf).distinctUntilChanged().collect { phase ->
        when (phase) {
            Phase.DOWNLOADING -> work.start(model)
            Phase.IDLE -> if (before != Phase.IDLE) work.cancel(model)
            Phase.FAILED -> Unit
        }
        before = phase
    }
}

private enum class Phase { DOWNLOADING, IDLE, FAILED }

private fun phaseOf(state: KaraokeInstallState): Phase = when (state) {
    is KaraokeInstallState.Downloading -> Phase.DOWNLOADING
    is KaraokeInstallState.Failed -> Phase.FAILED
    else -> Phase.IDLE
}
