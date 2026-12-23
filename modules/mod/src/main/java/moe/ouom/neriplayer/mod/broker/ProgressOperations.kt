package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.dialog.ModDialogReader
import moe.ouom.neriplayer.mod.dialog.ModProgress
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 进度弹窗
 *
 * `ui.progress` 这个请求没有结束，弹窗就一直在。脚本撤回请求、模组停下、用户点的那次动作做完，
 * 或者太久没有更新，它都会自己收走，模组没法把弹窗留在屏幕上
 */
internal class ProgressOperations(
    private val screen: ModScreen, private val attention: ModAttention, private val reader: ModDialogReader, private val now: () -> Long
) {
    /** [handle] 是脚本给这一次起的编号，旧的那次晚到的更新不能写进新的弹窗 */
    private class Shown(val handle: String?, val progress: ModProgress, @Volatile var touchedAt: Long) {
        val replaced = CompletableDeferred<Unit>()
    }

    /** 一个模组只有一个，再开一个就换掉前一个 */
    private val open = ConcurrentHashMap<String, Shown>()

    val all: Map<String, Operation> = mapOf(
        "ui.progress" to Operation(ModPermission.Dialog, ::show),
        "ui.progress.update" to Operation(ModPermission.Dialog, ::update)
    )

    private suspend fun show(mod: InstalledMod, input: JsonElement): JsonElement {
        attention.require(mod.id, silent = false)
        if (!attention.isRunning(mod.id)) {
            throw IOException("a progress dialog only stays while a tapped action runs, so return or await the work in the function that was tapped")
        }
        val shown = Shown(handleOf(input), reader.progress(mod, input), now())
        // AI 工具在试的时候没有人点过，进度又不等谁回答，所以只让脚本照常做完，不放到屏幕上
        val visible = attention.isTapped(mod.id)
        open.put(mod.id, shown)?.replaced?.complete(Unit)
        try {
            // 先有结果的算数，另一个随着流一起取消
            val cancelled = channelFlow {
                if (visible) launch {
                    screen.progress(mod.manifest.name, shown.progress)
                    send(true)
                }
                launch {
                    awaitEnd(mod.id, shown)
                    send(false)
                }
            }.first()
            if (cancelled) attention.stop(mod.id)
            return JsonPrimitive(if (cancelled) "cancelled" else "closed")
        } finally {
            open.remove(mod.id, shown)
        }
    }

    private suspend fun awaitEnd(modId: String, shown: Shown) {
        while (attention.isRunning(modId) && now() - shown.touchedAt < QUIET_MILLIS) {
            if (withTimeoutOrNull(CHECK_MILLIS) { shown.replaced.await() } != null) return
        }
    }

    /** 隔一会儿才回答。脚本等到回答才发下一次，这期间改了很多次也只送最后一次 */
    private suspend fun update(mod: InstalledMod, input: JsonElement): JsonElement {
        val shown = open[mod.id]?.takeIf { it.handle == handleOf(input) }
        if (shown != null) {
            shown.progress.change { reader.step(it, input) }
            shown.touchedAt = now()
        }
        delay(PACE_MILLIS)
        return JsonPrimitive(shown != null)
    }

    private fun handleOf(input: JsonElement): String? = ((input as? JsonObject)?.get("handle") as? JsonPrimitive)?.content

    private companion object {
        const val QUIET_MILLIS = 60_000L
        const val CHECK_MILLIS = 500L
        const val PACE_MILLIS = 80L
    }
}
