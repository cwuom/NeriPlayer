package moe.ouom.neriplayer.core.mod

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.mod.broker.ModSnackbar
import moe.ouom.neriplayer.mod.broker.ModSnackbarEnd

/** 屏幕底部的一条提示，界面在用户点了按钮或者把它划走时说一声 */
internal class ModSnack(val modName: String, val snackbar: ModSnackbar) {
    private val end = CompletableDeferred<ModSnackbarEnd>()

    fun finish(how: ModSnackbarEnd) {
        end.complete(how)
    }

    suspend fun await(): ModSnackbarEnd = end.await()
}

/**
 * 模组的提示条，一次只有一条，后来的排队
 *
 * 应用不在屏幕上时不显示也不等，免得用户回来时看到一串过时的提示。
 * [clear] 在每一条显示之前等到可以显示为止，[patience] 决定一条最多显示多久
 */
internal class AppModSnackbars(
    private val visible: () -> Boolean, private val clear: suspend () -> Unit = {},
    private val patience: (millis: Long, hasAction: Boolean) -> Long = { millis, _ -> millis }
) {
    private val turn = Mutex()
    private val scenes = AtomicInteger()
    private val current = MutableStateFlow<ModSnack?>(null)
    val shown: StateFlow<ModSnack?> = current.asStateFlow()

    /** 主界面在画的时候一直开着。启动引导和安全模式里没有它，提示条不能算显示过。收起来时正显示的那条也结束 */
    fun attach(): AutoCloseable {
        val open = AtomicBoolean(true)
        scenes.incrementAndGet()
        return AutoCloseable {
            if (open.getAndSet(false) && scenes.decrementAndGet() == 0) current.value?.finish(ModSnackbarEnd.Dismissed)
        }
    }

    private fun isDrawn(): Boolean = scenes.get() > 0 && visible()

    suspend fun show(modName: String, snackbar: ModSnackbar): ModSnackbarEnd {
        if (!isDrawn()) return ModSnackbarEnd.Dismissed
        return turn.withLock {
            clear()
            if (isDrawn()) present(ModSnack(modName, snackbar)) else ModSnackbarEnd.Dismissed
        }
    }

    private suspend fun present(snack: ModSnack): ModSnackbarEnd {
        current.value = snack
        try {
            val snackbar = snack.snackbar
            return withTimeoutOrNull(patience(snackbar.millis, snackbar.action != null)) { snack.await() } ?: ModSnackbarEnd.Timeout
        } finally {
            // 模组中途被停用时也一起收走
            current.value = null
        }
    }
}
