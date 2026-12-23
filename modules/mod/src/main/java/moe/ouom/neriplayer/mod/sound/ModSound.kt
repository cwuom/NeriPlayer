package moe.ouom.neriplayer.mod.sound

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainReason
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainResponseFrequenciesHz
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainStatus
import moe.ouom.neriplayer.data.model.playback.chain.AudioNode
import moe.ouom.neriplayer.data.model.playback.chain.responseDb
import moe.ouom.neriplayer.data.model.playback.chain.shapesTone
import moe.ouom.neriplayer.mod.broker.ModSoundOutput
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.broker.done
import moe.ouom.neriplayer.mod.broker.whole
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 一个模组的效果链现在怎么样。[reason] 为空表示正在起作用 */
data class ModSoundStatus(val reason: String?, val cpuPercent: Float = 0f, val reductionDb: Float = 0f)

/**
 * 模组声明的声音处理
 *
 * 声明存在索引里，应用冷启动就能用，不启动脚本。运行时用 `neri.audio.set` 改的只在内存里，
 * 脚本重新运行或者应用重启后回到声明的样子
 */
class ModSound internal constructor(
    private val mods: StateFlow<List<InstalledMod>>, scope: CoroutineScope, private val output: ModSoundOutput
) {
    /** [run] 是脚本的哪一次运行，[activatedAt] 是模组的哪一次启用，都对得上时才算数 */
    private class Tuned(val run: Long, val at: Long, val activatedAt: Long, val nodes: Map<String, Map<String, Float>>)

    private val tuned = MutableStateFlow(emptyMap<String, Tuned>())

    init {
        scope.launch { mods.collect { forget() } }
    }

    /** 只在真的有变化时才换一份，播放器收到新的就会跟上 */
    val plan: StateFlow<ModSoundPlan> = combine(mods, tuned) { mods, tuned -> partsOf(mods, tuned) }
        .distinctUntilChanged()
        .map(::ModSoundPlan)
        .stateIn(scope, SharingStarted.Eagerly, ModSoundPlan(emptyList()))

    fun status(modId: String): ModSoundStatus {
        val mod = mods.value.firstOrNull { it.id == modId }
        return when {
            mod == null || mod.contributions.audio.isEmpty() -> ModSoundStatus(AudioChainReason.NONE.id)
            !mod.isGranted(ModPermission.AudioEffects) -> ModSoundStatus(PERMISSION)
            // 播放器只有一份总的状态，说的是正在运行的那些模组
            !mod.running -> ModSoundStatus(AudioChainReason.NONE.id)
            modId in plan.value.left -> ModSoundStatus(FULL)
            else -> output.status().let { ModSoundStatus(reasonFor(modId, it), it.cpuPercent, it.reductionDb) }
        }
    }

    /** 播放器装着的不一定已经是最新的一份，要看这个模组在不在里面 */
    private fun reasonFor(modId: String, status: AudioChainStatus): String? = when {
        status.reason != null -> status.reason?.id
        modId in status.left -> FULL
        modId in status.heard -> null
        else -> AudioChainReason.STARTING.id
    }

    /** 给模组和开发者看的说明：现在怎么样、每个环节实际用的数字，[response] 为真时再算出频率响应 */
    internal fun describe(modId: String, response: Boolean = false): JsonObject = buildJsonObject {
        val status = status(modId)
        put("active", status.reason == null)
        put("reason", status.reason)
        put("cpu", status.cpuPercent)
        put("reduction", status.reductionDb)
        val part = mods.value.firstOrNull { it.id == modId }?.let {
            ModSoundPart(modId, it.contributions.audio, tunedOf(it, tuned.value))
        }
        val nodes = part?.nodes.orEmpty()
        putJsonArray("nodes") { nodes.forEach { node -> addJsonObject { describe(node) } } }
        val notes = part?.notes().orEmpty()
        if (notes.isNotEmpty()) putJsonArray("notes") { notes.forEach { add(it) } }
        if (response && nodes.any(AudioNode::shapesTone)) putJsonObject("response") {
            AudioChainResponseFrequenciesHz.forEach { put("$it Hz", rounded(nodes.responseDb(it))) }
        }
    }

    /** 几次请求可能不按顺序到，同一次运行里 [at] 大的算数 */
    internal fun tune(mod: InstalledMod, run: Long, at: Long, nodes: Map<String, Map<String, Float>>) {
        tuned.update { all ->
            val last = all[mod.id]?.takeIf { it.run == run && it.activatedAt == mod.activatedAt }
            if (last != null && at <= last.at) all else all + (mod.id to Tuned(run, at, mod.activatedAt, nodes))
        }
        // 路上权限可能刚被收回
        forget()
    }

    /** 停用或者收回权限以后临时改过的作废，再打开时从声明的样子开始 */
    private fun forget() = tuned.update { all ->
        val allowed = mods.value.filter(ModSoundPart::allowed).mapTo(HashSet(), InstalledMod::id)
        if (allowed.containsAll(all.keys)) all else all.filterKeys(allowed::contains)
    }

    private fun partsOf(mods: List<InstalledMod>, tuned: Map<String, Tuned>): List<ModSoundPart> =
        mods.sortedBy(InstalledMod::activatedAt).mapNotNull { ModSoundPart.of(it, tunedOf(it, tuned)) }

    private fun tunedOf(mod: InstalledMod, tuned: Map<String, Tuned>): Map<String, Map<String, Float>> =
        tuned[mod.id]?.takeIf { it.activatedAt == mod.activatedAt }?.nodes.orEmpty()

    private companion object {
        const val PERMISSION = "permission"
        const val FULL = "full"
    }
}

internal class SoundOperations(private val sound: () -> ModSound) {
    val all = mapOf(
        "audio.set" to Operation(ModPermission.AudioEffects) { mod, input ->
            done { sound().tune(mod, input.whole("run"), input.whole("at"), valuesOf((input as? JsonObject)?.get("nodes"))) }
        },
        // 没有权限也可以问，答案就是没有权限
        "audio.state" to Operation(null) { mod, _ -> sound().describe(mod.id) }
    )

    private fun valuesOf(nodes: JsonElement?): Map<String, Map<String, Float>> {
        val given = nodes as? JsonObject ?: throw IOException("missing argument: nodes")
        if (given.size > ModSoundPart.MAX_NODES) throw IOException("too many nodes")
        return given.mapValues { (_, values) ->
            (values as? JsonObject).orEmpty().mapNotNull { (name, value) ->
                (value as? JsonPrimitive)?.floatOrNull?.let { name to it }
            }.toMap()
        }
    }
}

private fun JsonObjectBuilder.describe(node: AudioNode) {
    put("id", node.id)
    put("type", node.kind.id)
    put("enabled", node.enabled)
    put("mix", node.mix)
    node.kind.params.forEachIndexed { index, param -> put(param.name, node.values[index]) }
}

/** 留一位小数就够看了 */
private fun rounded(value: Float): Float = Math.round(value * 10f) / 10f
