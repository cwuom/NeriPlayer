package moe.ouom.neriplayer.core.player.state

import java.util.concurrent.atomic.AtomicReference
import moe.ouom.neriplayer.data.model.playback.RestoredPlaybackState

/**
 * 播放意图与冷启动恢复：用户是否要求继续播放、本次会话是否禁止自动恢复、待消费的恢复进度
 * [onResumeRequestUpdated] 在每次写入后调用（包括值未变化时），保持原先 setter 的副作用时机
 */
internal class PlaybackResumeOwner(
    private val onResumeRequestUpdated: (Boolean) -> Unit
) {
    @Volatile
    var resumeRequested = false
        private set

    @Volatile
    var autoResumeSuppressedForSession = false
        private set

    private val restored = AtomicReference<RestoredPlaybackState>(RestoredPlaybackState.None)

    val restoredResumePositionMs: Long
        get() = restored.get().positionMs

    val restoredShouldResume: Boolean
        get() = restored.get() is RestoredPlaybackState.ResumePending

    fun updateResumeRequested(requested: Boolean) {
        resumeRequested = requested
        onResumeRequestUpdated(requested)
    }

    fun suppressAutoResumeForSession() {
        autoResumeSuppressedForSession = true
    }

    fun allowAutoResumeForSession() {
        autoResumeSuppressedForSession = false
    }

    fun restoredSnapshot(): RestoredPlaybackState = restored.get()

    fun setRestored(positionMs: Long, shouldResume: Boolean) {
        restored.set(RestoredPlaybackState.from(positionMs, shouldResume))
    }

    fun clearRestored() {
        restored.set(RestoredPlaybackState.None)
    }

    /** 只有快照仍是 [expected] 时才消费，避免并发的新恢复请求被旧调用清掉 */
    fun consumeRestored(expected: RestoredPlaybackState): Boolean =
        restored.compareAndSet(expected, RestoredPlaybackState.None)

    fun suppressRestoredAutoResume() {
        restored.updateAndGet { it.withoutAutoResume() }
    }
}
