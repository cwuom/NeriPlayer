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
    private class Tuned(val at: Long, val nodes: Map<String, Map<String, Float>>)

    private val tuned = MutableStateFlow(emptyMap<String, Tuned>())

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
            else -> output.status().let { ModSoundStatus(it.reason?.id, it.cpuPercent, it.reductionDb) }
        }
    }

    /** 给模组和开发者看的说明：现在怎么样、每个环节实际用的数字，[response] 为真时再算出频率响应 */
    internal fun describe(modId: String, response: Boolean = false): JsonObject = buildJsonObject {
        val status = status(modId)
        put("active", status.reason == null)
        put("reason", status.reason)
        put("cpu", status.cpuPercent)
        put("reduction", status.reductionDb)
        val part = mods.value.firstOrNull { it.id == modId }?.let {
            ModSoundPart(modId, it.contributions.audio, tuned.value[modId]?.nodes.orEmpty())
        }
        val nodes = part?.nodes.orEmpty()
        putJsonArray("nodes") { nodes.forEach { node -> addJsonObject { describe(node) } } }
        val notes = part?.notes().orEmpty()
        if (notes.isNotEmpty()) putJsonArray("notes") { notes.forEach { add(it) } }
        if (response && nodes.any(AudioNode::shapesTone)) putJsonObject("response") {
            AudioChainResponseFrequenciesHz.forEach { put("$it Hz", rounded(nodes.responseDb(it))) }
        }
    }

    /** [at] 越晚的越算数，几次请求可能不按顺序到。差得太多说明手机的时间往回调过，照样收下 */
    internal fun tune(modId: String, at: Long, nodes: Map<String, Map<String, Float>>) = tuned.update { all ->
        val last = all[modId]?.at ?: Long.MIN_VALUE
        if (at <= last && last - at < REORDER_MILLIS) all else all + (modId to Tuned(at, nodes))
    }

    private fun partsOf(mods: List<InstalledMod>, tuned: Map<String, Tuned>): List<ModSoundPart> =
        mods.sortedBy(InstalledMod::activatedAt).mapNotNull { ModSoundPart.of(it, tuned[it.id]?.nodes.orEmpty()) }

    private companion object {
        const val PERMISSION = "permission"
        const val FULL = "full"
        const val REORDER_MILLIS = 60_000L
    }
}

internal class SoundOperations(private val sound: () -> ModSound) {
    val all = mapOf(
        "audio.set" to Operation(ModPermission.AudioEffects) { mod, input ->
            done { sound().tune(mod.id, input.whole("at"), valuesOf((input as? JsonObject)?.get("nodes"))) }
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
