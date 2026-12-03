package moe.ouom.neriplayer.lanltw.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.concurrent.RequestGeneration

internal class LanTransferProgressGate {
    private val requests = RequestGeneration()

    fun advance() { requests.advance() }

    fun dispatch(scope: CoroutineScope, stillCurrent: () -> Boolean, block: () -> Unit) {
        val ticket = requests.capture()
        scope.launch { if (ticket.isCurrent && stillCurrent()) block() }
    }
}
