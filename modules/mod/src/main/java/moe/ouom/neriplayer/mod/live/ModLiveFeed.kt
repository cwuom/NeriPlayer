package moe.ouom.neriplayer.mod.live

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.broker.flag
import moe.ouom.neriplayer.mod.broker.whole
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModLiveSpec
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 把正在播放的声音交给正在听的模组
 *
 * 每个模组一次只送一帧，脚本处理完才送下一帧，处理得慢不算出错。模组被关掉、收回权限或者不听了，这里立刻停下；
 * 一个模组都没在听时什么也不留
 */
internal class ModLiveFeed(
    private val sound: ModLive, private val log: (modId: String, message: String) -> Unit,
    /** 等到脚本处理完这一帧才返回，等多久由这里决定 */
    private val deliver: suspend (modId: String, frame: JsonObject) -> Unit
) {
    /** 脚本换过或者重新打开过，就当作新的一次，之前出的错不算数 */
    private data class Listening(val spec: ModLiveSpec, val sha256: String, val activatedAt: Long)

    val all: Map<String, Operation> = mapOf(
        "audio.listenState" to Operation(ModPermission.AudioRead) { mod, input ->
            val state = if (stopped[mod.id] == input.whole("listener").toInt()) ModLiveState.Failed else sound.state(input.flag("background"))
            buildJsonObject {
                put("live", state == ModLiveState.Live)
                put("reason", state.reason?.let(::JsonPrimitive) ?: JsonNull)
            }
        }
    )

    /** 不再给哪些模组送，记着是它的第几次听。脚本停下来重新听就是新的一次 */
    private val stopped = ConcurrentHashMap<String, Int>()

    suspend fun follow(mods: Flow<List<InstalledMod>>): Unit = coroutineScope {
        val jobs = HashMap<String, Pair<Listening, Job>>()
        mods.map(::listening).distinctUntilChanged().collect { wanted ->
            jobs.entries.removeAll { (id, running) -> (wanted[id] != running.first).also { if (it) end(id, running.second) } }
            wanted.filterKeys { it !in jobs }.forEach { (id, listening) -> jobs[id] = listening to launch { feed(id, listening.spec) } }
        }
    }

    private fun end(modId: String, job: Job) {
        job.cancel()
        stopped.remove(modId)
    }

    private fun listening(mods: List<InstalledMod>): Map<String, Listening> =
        mods.filter { it.running && it.isGranted(ModPermission.AudioRead) }.mapNotNull { mod ->
            mod.contributions.live?.let { mod.id to Listening(it.checked(), mod.sha256, mod.activatedAt) }
        }.toMap()

    private suspend fun feed(modId: String, spec: ModLiveSpec) {
        var failures = 0
        try {
            sound.listen(spec) { frame ->
                try {
                    // 听着就要一直占着声音和脚本，不会结束的那一帧不能永远等下去
                    withTimeoutOrNull(PATIENCE_MILLIS) { deliver(modId, addressed(frame, spec)) }
                        ?: throw GaveUp("one frame was not finished within ${PATIENCE_MILLIS / 60_000} minutes")
                    failures = 0
                } catch (error: IOException) {
                    // 每秒来几十次，同一个错误只写一遍
                    if (failures++ == 0) log(modId, "audio.listen: ${error.message}" + lineOf(error))
                    if (failures == MAX_FAILURES) throw GaveUp("it failed $MAX_FAILURES times in a row")
                }
            }
        } catch (end: GaveUp) {
            stopped[modId] = spec.listener
            log(modId, "audio.listen stopped: ${end.message}")
        }
    }

    /** 写明是送给第几次听的，路上换了人听，脚本就不收 */
    private fun addressed(frame: ModLiveFrame, spec: ModLiveSpec) = JsonObject(frame.toJson() + ("listener" to JsonPrimitive(spec.listener)))

    private fun lineOf(error: IOException) = (error as? ModCallException)?.line?.let { "\n    at mod.js:$it" }.orEmpty()

    private class GaveUp(reason: String) : Exception(reason)

    private companion object {
        const val MAX_FAILURES = 5
        const val PATIENCE_MILLIS = 5L * 60 * 1000
    }
}
