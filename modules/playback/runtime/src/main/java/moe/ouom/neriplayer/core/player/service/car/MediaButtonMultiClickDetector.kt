package moe.ouom.neriplayer.core.player.service.car

import android.view.KeyEvent

internal fun interface MediaButtonClickScheduler {
    /** 在点击间隔结束后执行 [action]，返回取消函数 */
    fun schedule(action: () -> Unit): () -> Unit
}

/**
 * 单键线控的多击识别：单击播放/暂停，双击下一首，三击上一首。
 *
 * 系统默认回调只识别到双击，三击会被拆成"下一首 + 播放/暂停"。
 */
internal class MediaButtonMultiClickDetector(
    private val scheduler: MediaButtonClickScheduler,
    private val onResolved: (clickCount: Int) -> Unit,
) {
    private var clickCount = 0
    private var cancelTimeout: (() -> Unit)? = null

    /** 返回 true 表示按键已被消费，不再交给系统默认处理 */
    fun onKey(keyCode: Int, action: Int, repeatCount: Int): Boolean {
        if (!isMultiClickKey(keyCode)) {
            if (action == KeyEvent.ACTION_DOWN) flush()
            return false
        }
        // 长按的重复事件不计次，避免一次长按被识别成多击
        if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) registerClick()
        return true
    }

    fun flush() {
        if (clickCount > 0) resolve()
    }

    fun cancel() {
        cancelTimeout?.invoke()
        cancelTimeout = null
        clickCount = 0
    }

    private fun registerClick() {
        cancelTimeout?.invoke()
        clickCount += 1
        if (clickCount >= MAX_CLICKS) {
            resolve()
            return
        }
        cancelTimeout = scheduler.schedule(::resolve)
    }

    private fun resolve() {
        val count = clickCount
        cancel()
        if (count > 0) onResolved(count)
    }

    companion object {
        const val MAX_CLICKS = 3

        fun isMultiClickKey(keyCode: Int): Boolean =
            keyCode == KeyEvent.KEYCODE_HEADSETHOOK || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
    }
}
