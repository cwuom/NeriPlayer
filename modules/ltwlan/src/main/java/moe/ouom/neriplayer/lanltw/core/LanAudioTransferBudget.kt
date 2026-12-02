package moe.ouom.neriplayer.lanltw.core

internal class LanAudioTransferBudget(private val startedAt: Double, peers: Collection<String>) {
    private data class Progress(val bytes: Long, val at: Double)
    private val progress = peers.associateWith { Progress(0, startedAt) }.toMutableMap()

    fun report(peer: String, bytes: Long, total: Long, now: Double): Boolean {
        if (now >= deadline()) return false
        val previous = progress[peer] ?: return false
        if (!validCounts(bytes, total) || bytes <= previous.bytes) return false
        progress[peer] = Progress(bytes, now)
        return true
    }

    private fun validCounts(bytes: Long, total: Long) = bytes >= 0 && total >= 0 && (total == 0L || bytes <= total)

    fun ready(peer: String) { progress.remove(peer) }

    fun deadline(): Double {
        val idleDeadline = progress.values.minOfOrNull { it.at + IDLE_TIMEOUT_MS } ?: (startedAt + TOTAL_TIMEOUT_MS)
        return minOf(startedAt + TOTAL_TIMEOUT_MS, idleDeadline)
    }

    private companion object {
        const val IDLE_TIMEOUT_MS = 30_000.0
        const val TOTAL_TIMEOUT_MS = 300_000.0
    }
}
