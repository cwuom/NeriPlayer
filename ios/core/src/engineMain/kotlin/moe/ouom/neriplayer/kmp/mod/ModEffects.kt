package moe.ouom.neriplayer.kmp.mod

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainPlan
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainReason
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainStatus
import moe.ouom.neriplayer.data.model.playback.chain.AudioNodeKind
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.broker.ModSoundOutput
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
import moe.ouom.neriplayer.mod.crash.ModWork
import moe.ouom.neriplayer.mod.sound.ModSoundStatus

/** 几个模组接成的一条效果链。[layout] 里每个环节占 `stride` 个数，[owners] 是每个环节属于哪个模组 */
class ModChain internal constructor(plan: AudioChainPlan) {
    val layout: FloatArray = plan.layout
    val owners: List<String> = plan.nodes.map { it.owner }
}

/** 播放侧现在怎么样。[reason] 空着表示正在起作用，其他的见 `AudioChainReason` */
class ModChainState(val reason: String?, val cpuPercent: Float, val reductionDb: Float, val heard: Set<String>, val left: Set<String>)

/** 播放器里处理声音的那一段，由 Swift 实现。[state] 会在任何线程上调用 */
interface ModChainPlayer {
    /** 在主线程上调用，空表示不要效果链了 */
    fun load(chain: ModChain?)
    fun state(): ModChainState
}

/** 一个模组的声音处理有没有在起作用，[reason] 空着表示有 */
data class ModEffectStatus(val reason: String?, val cpuPercent: Float)

/** 模组怎么处理声音：把合成的那条效果链交给播放侧，模组问起时再转告它现在怎么样 */
class ModEffects internal constructor(private val ui: CoroutineScope) : ModSoundOutput {
    /** 种类数、每个环节占几个数、最多几个环节 */
    private val layout = AudioNodeKind.entries.size or (AudioChainPlan.STRIDE shl 8) or (AudioChainPlan.MAX_NODES shl 16)

    @Volatile
    private var player: ModChainPlayer? = null
    private lateinit var manager: ModManager

    internal fun connect(manager: ModManager) {
        this.manager = manager
    }

    /** [engineLayout] 是引擎那边的表。对不上就不接，免得把参数送错地方 */
    fun attach(player: ModChainPlayer, engineLayout: Int) {
        if (engineLayout != layout) return
        this.player = player
        ui.launch {
            manager.sound.plan.map { it.chain }.collectLatest { chain ->
                // 没能记下是谁的时候先不用，它要是把应用弄崩，就没人说得出是谁了。过一阵子再试
                while (chain != null && !ModCrashWatch.join(ModWork.Sound, chain.owners)) {
                    player.load(null)
                    delay(RETRY_MILLIS)
                }
                player.load(chain?.let(::ModChain))
            }
        }
    }

    fun status(id: String): ModEffectStatus = manager.sound.status(id).let { ModEffectStatus(it.reason, it.cpuPercent) }

    override fun status(): AudioChainStatus {
        val state = player?.state() ?: return AudioChainStatus(AudioChainReason.UNAVAILABLE)
        val reason = state.reason?.let { id -> AudioChainReason.entries.firstOrNull { it.id == id } ?: AudioChainReason.UNAVAILABLE }
        return AudioChainStatus(reason, state.cpuPercent, state.reductionDb, state.heard, state.left)
    }

    private companion object {
        const val RETRY_MILLIS = 30_000L
    }
}
