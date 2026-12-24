package moe.ouom.neriplayer.core.player.audio.chain

import android.os.SystemClock
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainPlan
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainReason
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainStatus

/** 这么久没有新的声音送来，就算没有在播放 */
private const val IDLE_AFTER_MS = 2_000L

/**
 * 模组的效果链在播放侧的入口：给一份计划，或者问一句现在怎么样了
 *
 * 没有计划时什么都不建，播放线程每块声音只多看一眼这里是不是空的
 */
object AudioChain {
    internal val link = AudioChainLink()

    /** 播放链路用它判断是否必须保持 PCM 输出 */
    internal val needsPcm: Boolean
        get() = link.plan != null

    /** 在主线程调用。空表示不要效果链了，正在响的会很快淡回原来的声音 */
    fun publish(plan: AudioChainPlan?) {
        val switched = (plan == null) != (link.plan == null)
        link.plan = plan
        if (switched) PlayerManager.updateAudioOffloadPreferences("audio_chain")
    }

    fun status(): AudioChainStatus {
        val status = link.status(SystemClock.elapsedRealtime())
        return if (status.reason == AudioChainReason.IDLE && DlnaCastManager.isCastingActive()) {
            status.copy(reason = AudioChainReason.CAST)
        } else {
            status
        }
    }
}

/** 主线程放下计划，播放线程写回状态。两边都只碰 volatile 字段，谁也不等谁 */
internal class AudioChainLink {
    @Volatile
    var plan: AudioChainPlan? = null

    @Volatile
    private var heardAtMs = Long.MIN_VALUE

    @Volatile
    private var measured = AudioChainStatus(AudioChainReason.IDLE)

    /** 播放线程每送来一块声音报一次，内容没变时不产生新对象 */
    fun report(reason: AudioChainReason?, nowMs: Long, installed: InstalledChain?) {
        heardAtMs = nowMs
        val heard = installed?.used?.owners.orEmpty()
        val left = installed?.left.orEmpty()
        val shown = measured
        if (shown.reason != reason) measured = AudioChainStatus(reason, heard = heard, left = left)
        else if (shown.heard !== heard || shown.left !== left) measured = shown.copy(heard = heard, left = left)
    }

    fun measure(cpuPercent: Float, reductionDb: Float) {
        measured = measured.copy(cpuPercent = cpuPercent, reductionDb = reductionDb)
    }

    fun status(nowMs: Long): AudioChainStatus = when {
        plan == null -> AudioChainStatus(AudioChainReason.NONE)
        heardAtMs == Long.MIN_VALUE || nowMs - heardAtMs > IDLE_AFTER_MS -> AudioChainStatus(AudioChainReason.IDLE)
        else -> measured
    }
}
