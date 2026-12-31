package moe.ouom.neriplayer.core.player.assets

import androidx.annotation.StringRes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator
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

/** 用户要的是哪一次下载；应用进程被系统结束以后，后台任务照着它接着做同一件事 */
internal data class ModelDownloadRequest(
    /** 已经有 CPU 版，另外补下这个加速处理器用的；null 是普通的下载 */
    val accelerator: KaraokeAccelerator? = null,
    /** 装好以后直接打开功能 */
    val thenEnable: Boolean = false,
    /** 在 Wi-Fi 下开始的，断开后等到有 Wi-Fi 再继续，不改用流量 */
    val unmeteredOnly: Boolean = false
)

/** 后台任务怎样才算结束 */
internal enum class ModelDownloadOutcome { DONE, TRY_LATER, GIVE_UP }

/**
 * 后台任务看到的一次下载
 *
 * 下载由各自的总控执行，这里只等它结束。没有在下载也没有装好，说明上次中断了，由 [resume] 从断开的地方接着下
 */
internal class ModelDownloadTask(
    private val install: Flow<KaraokeInstallState>,
    private val resume: () -> Unit
) {
    suspend fun run(show: suspend (KaraokeInstallState.Downloading) -> Unit): ModelDownloadOutcome {
        if (install.first { it != KaraokeInstallState.Unknown }.canResume) resume()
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
    fun start(model: ModelDownload, request: ModelDownloadRequest)
    fun cancel(model: ModelDownload)
}

/** 总控靠它让下载在后台也能继续；断网后任务留着等重试，用户不要了才撤掉 */
internal class BackgroundDownload(
    private val model: ModelDownload,
    private val work: ModelDownloadWork,
    private val onUnmeteredNetwork: () -> Boolean
) {
    /** 总控在主线程写，下载线程读 */
    @Volatile
    private var unmeteredOnly = false

    /** 现在能不能继续传；Wi-Fi 断开后不会接着用流量下载剩下的文件 */
    val permitted: Boolean get() = !unmeteredOnly || onUnmeteredNetwork()

    /** 用户刚点了下载 */
    fun newRequest(accelerator: KaraokeAccelerator? = null, thenEnable: Boolean = false) =
        ModelDownloadRequest(accelerator, thenEnable, unmeteredOnly = onUnmeteredNetwork())

    fun start(request: ModelDownloadRequest) {
        unmeteredOnly = request.unmeteredOnly
        work.start(model, request)
    }

    /** 用户取消、关掉功能或改了主意；应用重启过、总控不知道还有任务在等的时候也要撤掉 */
    fun drop() = work.cancel(model)
}
