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
 * 打开应用时先画它，脚本准备好了再换上新的，启动不会因为模组变慢。[account] 是现在登录着的账号，[page] 是哪一版的哪一页，对不上就不用。
 * 脚本里的函数存不下来，它们的编号换成谁也不认识的，点到时应用会重新载入这一页。和模组的数据放在一起，卸载时跟着删掉
 */
internal class PageFrames(
    private val store: ModStore, private val modId: String, private val account: () -> String, private val scope: CoroutineScope,
    private val page: () -> String
) {
    private val waiting = AtomicReference<Pair<String, JsonObject>?>()

    @Volatile
    private var owner: String? = null

    /** 从现在起画的都属于正登录着的账号。只认第一次：换了账号会另开一页，之前问到一半的不能算到新的头上 */
    fun begin() {
        if (owner == null) owner = account()
    }

    suspend fun read(): JsonObject? = withContext(Dispatchers.IO) {
        begin()
        try {
            store.readObject(modId, ModFile.Home).takeIf { it["stamp"] == JsonPrimitive(stamp()) }
        } catch (_: IOException) {
            null
        }
    }

    private fun stamp(): String = "$owner/${page()}"

    /** 连着换几次时只存最后的样子 */
    fun keep(content: JsonObject) {
        if (owner == null || waiting.getAndSet(stamp() to content) != null) return
        scope.launch(Dispatchers.IO) {
            delay(SETTLE)
            val (stamp, last) = waiting.getAndSet(null) ?: return@launch
            // 这时候登录着的可能已经是另一个账号，它自己的那份不能被迟到的盖掉
            if (owner == account()) write(stamp, last)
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
