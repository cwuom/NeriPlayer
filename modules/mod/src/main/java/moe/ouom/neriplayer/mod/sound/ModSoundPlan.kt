package moe.ouom.neriplayer.mod.sound

import moe.ouom.neriplayer.data.model.playback.chain.AudioChainPlan
import moe.ouom.neriplayer.data.model.playback.chain.AudioNode
import moe.ouom.neriplayer.data.model.playback.chain.AudioNodeKind
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSoundNode
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 一个模组想要的声音：声明好的环节，加上运行时临时改过的参数 */
internal data class ModSoundPart(
    val modId: String,
    val declared: List<ModSoundNode>,
    val tuned: Map<String, Map<String, Float>> = emptyMap()
) {
    /** 名字不认识的种类跳过，可能来自更新的应用留下的快照 */
    val nodes: List<AudioNode> = declared.mapNotNull { node ->
        AudioNodeKind.of(node.type)?.let { AudioNode.of(it, node.id, node.values + tuned[node.id].orEmpty(), modId) }
    }

    /** 脚本里已经查过一遍，但快照来自隔离进程，不能只信它 */
    private val oversized: Boolean
        get() = nodes.size > MAX_NODES || nodes.count { it.kind == AudioNodeKind.REVERB } > MAX_REVERBS

    fun fitsAfter(taken: Int): Boolean = !oversized && taken + nodes.size <= AudioChainPlan.MAX_NODES

    /** 超出范围被收回来的参数，写给开发者看 */
    fun notes(): List<String> = declared.flatMap { node ->
        val kind = AudioNodeKind.of(node.type) ?: return@flatMap listOf("${node.id}: unknown type ${node.type}")
        val given = node.values + tuned[node.id].orEmpty()
        kind.params.mapNotNull { param ->
            val value = given[param.name] ?: return@mapNotNull null
            val used = value.coerceIn(param.min, param.max)
            "${node.id}: ${param.name} $value is out of range, $used is used".takeIf { used != value }
        }
    }

    companion object {
        const val MAX_NODES = 16
        const val MAX_REVERBS = 2

        fun allowed(mod: InstalledMod): Boolean = mod.running && mod.isGranted(ModPermission.AudioEffects)

        fun of(mod: InstalledMod, tuned: Map<String, Map<String, Float>>): ModSoundPart? =
            if (mod.contributions.audio.isNotEmpty() && allowed(mod)) ModSoundPart(mod.id, mod.contributions.audio, tuned) else null
    }
}

/**
 * 所有模组的效果链接成的一条
 *
 * 先打开的在前面，它处理过的声音再交给后打开的。放不下时一个模组的环节要么全在，要么全不在，不会只剩一半
 */
class ModSoundPlan internal constructor(parts: List<ModSoundPart>) {
    /** 环节太多，没能放进来的模组 */
    val left: Set<String>

    /** 交给播放器的整条链，没有模组要处理声音时为空 */
    val chain: AudioChainPlan?

    init {
        val nodes = ArrayList<AudioNode>()
        val outside = HashSet<String>()
        for (part in parts) if (part.fitsAfter(nodes.size)) nodes += part.nodes else outside += part.modId
        left = outside
        chain = if (nodes.isEmpty()) null else AudioChainPlan(nodes)
    }
}
