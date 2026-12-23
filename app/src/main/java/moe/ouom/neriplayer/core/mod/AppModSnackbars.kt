package moe.ouom.neriplayer.core.mod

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
 * 应用不在屏幕上时不显示也不等，免得用户回来时看到一串过时的提示。[patience] 决定一条最多显示多久
 */
internal class AppModSnackbars(private val visible: () -> Boolean, private val patience: (millis: Long, hasAction: Boolean) -> Long = { millis, _ -> millis }) {
    private val turn = Mutex()
    private val current = MutableStateFlow<ModSnack?>(null)
    val shown: StateFlow<ModSnack?> = current.asStateFlow()

    suspend fun show(modName: String, snackbar: ModSnackbar): ModSnackbarEnd = turn.withLock {
        if (!visible()) return ModSnackbarEnd.Dismissed
        val snack = ModSnack(modName, snackbar)
        current.value = snack
        try {
            withTimeoutOrNull(patience(snackbar.millis, snackbar.action != null)) { snack.await() } ?: ModSnackbarEnd.Timeout
        } finally {
            // 模组中途被停用时也一起收走
            current.value = null
        }
    }
}
