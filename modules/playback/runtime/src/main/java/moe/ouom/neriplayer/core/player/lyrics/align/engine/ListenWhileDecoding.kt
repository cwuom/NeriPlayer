package moe.ouom.neriplayer.core.player.lyrics.align.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 系统没有把解码器给我们，或者中途收走了 */
private class DecoderTaken : Exception()

/**
 * 在 [decoding] 上解码，同时在当前协程里听，两边都结束才返回；解码器这次没轮上时返回 null
 *
 * [decode] 一知道声音的格式就交出要听的歌，之后每处理一小段都看看还要不要继续。
 * 任何一边出错或取消，另一边都会先停下来，所以返回以后没有人还在用这首歌
 */
internal suspend fun <S : Any> listenWhileDecoding(
    decoding: CoroutineDispatcher,
    decode: (started: (S) -> Unit, mayContinue: () -> Boolean) -> S?,
    listen: suspend (S) -> Unit
): S? = try {
    coroutineScope {
        val song = CompletableDeferred<S>()
        launch(decoding) {
            if (decode({ song.complete(it) }, { isActive }) == null) {
                // 取消时也会走到这里，那不是解码器的问题
                ensureActive()
                throw DecoderTaken()
            }
        }
        song.await().also { listen(it) }
    }
} catch (taken: DecoderTaken) {
    // 同时还有别的错时，那才是真正的原因。协程库为了补全调用栈可能抛出一份拷贝，附带的错误只在原来那份里
    val original = taken.cause as? DecoderTaken ?: taken
    original.suppressed.firstOrNull { it !is CancellationException }?.let { throw it }
    null
}

/** 第 [listener] 个模型接下来听第 [window] 个窗口 */
internal data class ListeningTurn(val listener: Int, val window: Int)

/** 几个模型轮流听，谁都不会落后太多；声音还没到时在这里等 */
internal class ListeningTurns(private val listeners: Int, private val nextWindow: (listener: Int) -> Int) {
    private val arrivals = Channel<Unit>(Channel.CONFLATED)
    private var upcoming = 0

    /** 又送来一段声音，或者已经送完；可以在别的线程上调用 */
    fun onAudio() {
        arrivals.trySend(Unit)
    }

    /** 返回 null 表示都听完了，或者等声音的时候 [interrupted] 变成了 true */
    suspend fun next(interrupted: () -> Boolean = { false }): ListeningTurn? {
        while (true) {
            var waiting = false
            repeat(listeners) {
                val listener = upcoming
                upcoming = (upcoming + 1) % listeners
                val window = nextWindow(listener)
                if (window >= 0) return ListeningTurn(listener, window)
                waiting = waiting || window == LyricAlignNativeBridge.WAIT_FOR_AUDIO
            }
            if (!waiting || interrupted()) return null
            // 解码卡住时不会再有声音送来，隔一会儿看看是不是不用等了
            withTimeoutOrNull(RECHECK_MS) { arrivals.receive() }
            // 等的时候有人来要模型，就不再多算一个窗口
            if (interrupted()) return null
        }
    }

    private companion object {
        const val RECHECK_MS = 50L
    }
}
