package moe.ouom.neriplayer.core.player.mods

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.extension.ModRecovery

/** 再多也只会让听歌的人干等着 */
private const val MAX_RETRIES = 3

/** 一首歌放不了时问模组怎么办。只在主线程用 */
internal class ModFailureGate(private val gate: () -> ModGate?) {
    private var failedKey: String? = null
    private var attempts = 0
    private var failuresThen = 0

    /**
     * 有模组过问时返回 true，答好以后调用 [decide]；没有时返回 false，什么也不做
     *
     * [failuresInRow] 是连着失败了几次，中间放出来过就会从头数起
     */
    fun ask(
        scope: CoroutineScope, song: SongItem, reason: ModFailure, failuresInRow: Int, decide: (ModRecovery) -> Unit
    ): Boolean {
        val gate = gate()?.takeIf { it.asksAfterFailure } ?: return false
        val attempt = countAttempt(song.stableKey(), failuresInRow)
        scope.launch {
            val answer = gate.recover(song, reason, attempt) ?: ModRecovery.Skip
            decide(if (answer == ModRecovery.Retry && attempt > MAX_RETRIES) ModRecovery.Skip else answer)
        }
        return true
    }

    private fun countAttempt(key: String, failuresInRow: Int): Int {
        if (key != failedKey || failuresInRow <= failuresThen) attempts = 0
        failedKey = key
        failuresThen = failuresInRow
        return ++attempts
    }
}
