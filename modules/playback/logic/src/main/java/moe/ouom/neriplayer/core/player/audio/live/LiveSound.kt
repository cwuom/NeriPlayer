package moe.ouom.neriplayer.core.player.audio.live

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** 正在播放的声音，给动效和模组看。没有人听时播放链路里什么也不做 */
object LiveSound {
    val tap = SoundTap()

    /** 有人在听，声音必须经过应用 */
    val wanted: Boolean get() = tap.wanted
    val state: StateFlow<SoundState> get() = tap.state

    suspend fun listen(request: SoundRequest, onFrame: suspend (SoundFrame) -> Unit) =
        tap.listen(request, Dispatchers.Default, onFrame = onFrame)
}

/**
 * 一直运行到被取消，暂停时睡着
 *
 * [onFrame] 返回以后才算下一帧，慢的只会少收到几帧，不会越积越多；中间错过的鼓点算进下一帧
 */
internal suspend fun SoundTap.listen(
    request: SoundRequest, dispatcher: CoroutineDispatcher, nanoTime: () -> Long = System::nanoTime, onFrame: suspend (SoundFrame) -> Unit
) {
    open()
    try {
        withContext(dispatcher) {
            val analyzer = SoundAnalyzer(this@listen, request)
            val interval = 1_000L / request.framesPerSecond
            while (true) {
                state.first { it == SoundState.Ready }
                val began = nanoTime()
                analyzer.next()?.let { onFrame(it) }
                delay((interval - (nanoTime() - began) / 1_000_000).coerceAtLeast(MIN_REST_MILLIS))
            }
        }
    } finally {
        close()
    }
}

/** 再慢的设备也要留出喘息的时间 */
private const val MIN_REST_MILLIS = 5L
