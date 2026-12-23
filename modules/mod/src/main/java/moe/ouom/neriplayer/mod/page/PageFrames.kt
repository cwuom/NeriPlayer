package moe.ouom.neriplayer.mod.page

import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.store.ModFile
import moe.ouom.neriplayer.mod.store.ModStore

/**
 * 接管首页的页面最后画出来的样子
 *
 * 打开应用时先画它，脚本准备好了再换上新的，启动不会因为模组变慢。[stamp] 说明是哪一版、哪个账号的哪一页，对不上就不用。
 * 脚本里的函数存不下来，它们的编号换成谁也不认识的，点到时应用会重新载入这一页。和模组的数据放在一起，卸载时跟着删掉
 */
internal class PageFrames(private val store: ModStore, private val modId: String, private val stamp: () -> String, private val scope: CoroutineScope) {
    private val waiting = AtomicReference<Pair<String, JsonObject>?>()

    suspend fun read(): JsonObject? = withContext(Dispatchers.IO) {
        try {
            store.readObject(modId, ModFile.Home).takeIf { it["stamp"] == JsonPrimitive(stamp()) }
        } catch (_: IOException) {
            null
        }
    }

    /** 连着换几次时只存最后的样子 */
    fun keep(content: JsonObject) {
        // 写之前可能换了账号，这份内容仍然属于原来那个
        if (waiting.getAndSet(stamp() to content) != null) return
        scope.launch(Dispatchers.IO) {
            delay(SETTLE)
            val (stamp, last) = waiting.getAndSet(null) ?: return@launch
            write(stamp, last)
        }
    }

    /** 太大的不存，下次等脚本画。写不进去也只是省不了那一次等待 */
    private fun write(stamp: String, content: JsonObject) {
        val blocks = JsonArray((content["blocks"] as? JsonArray).orEmpty().take(MAX_FIRST_BLOCKS))
        val frame = mapOf("stamp" to JsonPrimitive(stamp), "title" to (content["title"] ?: JsonNull), "blocks" to Forgetting().runs(blocks))
        try {
            store.writeObject(modId, ModFile.Home, if (JsonObject(frame).toString().length > MAX_CHARS) emptyMap() else frame)
        } catch (_: IOException) {
            return
        }
    }

    /** 各用各的编号，点了其中一个时别的按钮不会也转起来。脚本给的都是正数，不会碰上 */
    private class Forgetting {
        private var next = -1L

        fun runs(value: JsonElement): JsonElement = when {
            BlockFields.handlerOf(value) != null -> BlockFields.handler(next--)
            value is JsonObject -> JsonObject(value.mapValues { runs(it.value) })
            value is JsonArray -> JsonArray(value.map(::runs))
            else -> value
        }
    }

    private companion object {
        /** 一屏看得到的也就这么多，再多只会让第一帧变慢 */
        const val MAX_FIRST_BLOCKS = 16
        const val MAX_CHARS = 200_000
        val SETTLE = 1.seconds
    }
}
