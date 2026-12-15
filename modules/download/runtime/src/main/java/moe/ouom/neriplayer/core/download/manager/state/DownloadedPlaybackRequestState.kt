package moe.ouom.neriplayer.core.download.manager.state

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Job

/** 已下载歌曲的播放请求：请求代次与当前解析任务，新请求取消旧任务 */
internal class DownloadedPlaybackRequestState {
    private val requestGeneration = AtomicLong(0L)
    private val jobLock = Any()
    private var job: Job? = null

    fun nextRequestGeneration(): Long = requestGeneration.incrementAndGet()

    fun latestRequestGeneration(): Long = requestGeneration.get()

    /** 在同一把锁内取消旧任务并登记 [launchPlayback] 返回的新任务 */
    fun replaceJob(launchPlayback: () -> Job): Job = synchronized(jobLock) {
        job?.cancel()
        launchPlayback().also { launchedJob ->
            job = launchedJob
        }
    }

    /** 只有登记的仍是 [finishedJob] 时才清空，避免抹掉更新的请求 */
    fun clearJobIfCurrent(finishedJob: Job) {
        synchronized(jobLock) {
            if (job === finishedJob) {
                job = null
            }
        }
    }
}
