package moe.ouom.neriplayer.data.model.playback.chain

/** 效果链里的一环。[values] 与 [AudioNodeKind.params] 一一对应，都已经在允许的范围里；[owner] 是哪个模组要的 */
class AudioNode private constructor(
    val kind: AudioNodeKind,
    val id: String,
    val enabled: Boolean,
    val mix: Float,
    val values: List<Float>,
    val owner: String
) {
    /** 换几个参数，名字不认识的忽略；mix 和 enabled 也在这里改 */
    fun with(changes: Map<String, Float>): AudioNode = of(
        kind = kind,
        id = id,
        changes = kind.params.mapIndexed { index, param -> param.name to values[index] }.toMap() +
            mapOf(MIX to mix, ENABLED to if (enabled) 1f else 0f) + changes,
        owner = owner
    )

    companion object {
        const val MIX = "mix"
        const val ENABLED = "enabled"

        /** 没写的用默认值，超出范围的收回来，不是数字的当作没写 */
        fun of(kind: AudioNodeKind, id: String, changes: Map<String, Float> = emptyMap(), owner: String = ""): AudioNode {
            fun value(name: String, min: Float, max: Float, default: Float): Float =
                (changes[name]?.takeIf(Float::isFinite) ?: default).coerceIn(min, max)
            return AudioNode(
                kind = kind,
                id = id,
                enabled = value(ENABLED, 0f, 1f, 1f) > 0.5f,
                mix = value(MIX, 0f, 1f, kind.defaultMix),
                values = kind.params.map { value(it.name, it.min, it.max, it.default) },
                owner = owner
            )
        }
    }
}

/** 交给播放侧的一整条链，内容不会再变；要改就换一份新的 */
class AudioChainPlan(val nodes: List<AudioNode>) {
    init {
        require(nodes.size in 1..MAX_NODES) { "nodes=${nodes.size}" }
    }

    /** 链里有哪些模组，按先后排 */
    val owners: Set<String> = nodes.mapTo(LinkedHashSet(), AudioNode::owner)

    /** 每个环节占 [STRIDE] 个数：种类、是否启用、干湿比，后面是参数 */
    val layout: FloatArray = FloatArray(nodes.size * STRIDE).also { target ->
        nodes.forEachIndexed { index, node ->
            val base = index * STRIDE
            target[base] = node.kind.ordinal.toFloat()
            target[base + 1] = if (node.enabled) 1f else 0f
            target[base + 2] = node.mix
            node.values.forEachIndexed { offset, value -> target[base + HEADER + offset] = value }
        }
    }

    /** 环节的种类、顺序和属于谁都一样时，换参数不需要重新建 */
    fun sameShape(other: AudioChainPlan): Boolean = nodes.size == other.nodes.size &&
        nodes.indices.all { nodes[it].kind == other.nodes[it].kind && nodes[it].owner == other.nodes[it].owner }

    /** 只留下 [wanted] 里那些模组的环节 */
    fun only(wanted: Set<String>): AudioChainPlan =
        if (wanted.containsAll(owners)) this else AudioChainPlan(nodes.filter { it.owner in wanted })

    /** 形状不变，不在 [wanted] 里的模组都不出声。本来就没有要关的时返回空 */
    fun silencedExcept(wanted: Set<String>): AudioChainPlan? {
        if (nodes.none { it.enabled && it.owner !in wanted }) return null
        return AudioChainPlan(nodes.map { if (it.owner in wanted) it else it.with(mapOf(AudioNode.ENABLED to 0f)) })
    }

    companion object {
        const val MAX_NODES = 32
        const val PARAMS = 6
        private const val HEADER = 3
        const val STRIDE = HEADER + PARAMS
    }
}

/** 效果链现在怎么样了。[reason] 为空表示正在起作用 */
data class AudioChainStatus(
    val reason: AudioChainReason?,
    /** 处理一秒声音占用一个核心的百分比 */
    val cpuPercent: Float = 0f,
    /** 最后那道保护压低了多少 */
    val reductionDb: Float = 0f,
    /** 播放侧已经装上了哪些模组的环节 */
    val heard: Set<String> = emptySet(),
    /** 一起放不下，被留在外面的模组 */
    val left: Set<String> = emptySet()
)

enum class AudioChainReason(val id: String) {
    /** 没有声明效果链 */
    NONE("none"),
    /** 现在没有在播放 */
    IDLE("idle"),
    /** 刚交给播放器，还在准备 */
    STARTING("starting"),
    /** 声音还在由系统芯片直接解码，等播放器换成普通输出 */
    OFFLOAD("offload"),
    /** USB 独占或比特完美输出，按用户的设置不处理 */
    USB("usb"),
    /** 正在投放到别的设备 */
    CAST("cast"),
    /** 这种声道或编码处理不了 */
    FORMAT("format"),
    /** 太费电或太占内存，已经关掉 */
    OVERLOAD("overload"),
    /** 这台设备上用不了 */
    UNAVAILABLE("unavailable")
}
