package moe.ouom.neriplayer.core.player.lan.media

internal class LanTransferProgress(private val nowMs: () -> Long, private val changed: (Long, Long, () -> Boolean) -> Unit) {
    private var lastAt = Long.MIN_VALUE
    private var lastReceived = -1L
    private var lastTotal = -1L

    @Synchronized fun report(received: Long, total: Long, stillCurrent: () -> Boolean = { true }) {
        if (!stillCurrent() || received < 0 || total < 0) return
        if (received == lastReceived && total == lastTotal) return
        val now = nowMs()
        val restart = received < lastReceived || lastAt == Long.MIN_VALUE
        val complete = total > 0 && received == total
        if (!restart && !complete && now - lastAt < UPDATE_INTERVAL_MS) return
        lastAt = now
        lastReceived = received
        lastTotal = total
        changed(received, total, stillCurrent)
    }

    private companion object { const val UPDATE_INTERVAL_MS = 100L }
}
