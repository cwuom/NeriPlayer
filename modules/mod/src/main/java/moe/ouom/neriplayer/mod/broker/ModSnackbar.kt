package moe.ouom.neriplayer.mod.broker

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import moe.ouom.neriplayer.mod.broker.data.ModQuota
import moe.ouom.neriplayer.mod.dialog.ModDialogReader
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModPermission
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

enum class ModSnackbarTone { Normal, Success, Warning, Error }

/** 屏幕底部的一条提示。[action] 是右边按钮上的字，没有按钮时为空；[millis] 是停留多久 */
data class ModSnackbar(
    val text: String, val icon: ModIcon? = null, val action: String? = null, val millis: Long = SHORT_MILLIS, val tone: ModSnackbarTone = ModSnackbarTone.Normal
) {
    companion object {
        const val SHORT_MILLIS = 4_000L
        const val LONG_MILLIS = 8_000L
        val MILLIS = 1_500L..15_000L
    }
}

/** 一条提示是怎么没的。应用没开在眼前或者被别的盖掉时算 [Dismissed] */
enum class ModSnackbarEnd(val id: String) { Action("action"), Dismissed("dismissed"), Timeout("timeout") }

/** 一条一条地显示。一个模组不能一直占着屏幕底部，所以每小时有次数，排着队的也有上限 */
internal class SnackbarOperations(
    private val screen: ModScreen, private val attention: ModAttention, private val dialogs: ModDialogReader, now: () -> Long
) {
    private val quota = ModQuota(PER_HOUR, "snackbars", now)
    private val waiting = ConcurrentHashMap<String, AtomicInteger>()

    val all: Map<String, Operation> = mapOf(
        "ui.snackbar" to Operation(ModPermission.Toast) { mod, input ->
            val snackbar = read(input, dialogs)
            quota.take(mod.id)
            val end = queued(mod.id) { screen.snackbar(mod.manifest.name, snackbar) }
            // 点了按钮就算刚用过这个模组，接下来可以打开页面或者弹窗
            if (end == ModSnackbarEnd.Action) attention.during(mod.id, ModTrigger.Tap) {}
            JsonPrimitive(end.id)
        }
    )

    private suspend fun <T> queued(modId: String, show: suspend () -> T): T {
        val mine = waiting.computeIfAbsent(modId) { AtomicInteger() }
        try {
            if (mine.incrementAndGet() > MAX_WAITING) throw IOException("$MAX_WAITING snackbars of this mod are already waiting")
            return show()
        } finally {
            mine.decrementAndGet()
        }
    }

    companion object {
        private const val PER_HOUR = 120
        private const val MAX_WAITING = 4
        private const val MAX_TEXT_CHARS = 200
        private const val MAX_ACTION_CHARS = 20

        fun read(input: JsonElement, dialogs: ModDialogReader): ModSnackbar = ModSnackbar(
            text = input.text("text").trim().take(MAX_TEXT_CHARS).ifEmpty { throw IOException("a snackbar needs a text") },
            icon = dialogs.icon(input.field("icon")),
            action = (input.field("action") as? JsonPrimitive)?.content?.trim()?.take(MAX_ACTION_CHARS)?.ifEmpty { null },
            millis = millis(input.field("duration")),
            tone = tone((input.field("tone") as? JsonPrimitive)?.content)
        )

        private fun millis(value: JsonElement?): Long {
            val given = value as? JsonPrimitive ?: return ModSnackbar.SHORT_MILLIS
            return when (given.content) {
                "short" -> ModSnackbar.SHORT_MILLIS
                "long" -> ModSnackbar.LONG_MILLIS
                else -> given.content.toDoubleOrNull()?.takeIf { it > 0 }?.toLong()?.coerceIn(ModSnackbar.MILLIS)
                    ?: throw IOException("the duration of a snackbar is short, long or milliseconds")
            }
        }

        private fun tone(name: String?): ModSnackbarTone =
            if (name == null) ModSnackbarTone.Normal
            else ModSnackbarTone.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: throw IOException("unknown snackbar tone: $name. It is ${ModSnackbarTone.entries.joinToString { it.name.lowercase() }}")
    }
}
