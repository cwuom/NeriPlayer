package moe.ouom.neriplayer.mod.broker.data

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.broker.ModAllowance
import moe.ouom.neriplayer.mod.broker.ModAttention
import moe.ouom.neriplayer.mod.broker.ModDeclinedException
import moe.ouom.neriplayer.mod.broker.SongOperations
import moe.ouom.neriplayer.mod.broker.list
import moe.ouom.neriplayer.mod.broker.primitive
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 每个模组各有各的次数，用得多的那个不影响别的 */
internal class ModQuota(private val perHour: Int, private val what: String, private val now: () -> Long) {
    private val used = ConcurrentHashMap<String, ModAllowance>()

    fun take(modId: String) = used.computeIfAbsent(modId) { ModAllowance(perHour, now) }.take(1, what)
}

/** 编辑器和 AI 工具正在试运行的模组。试运行的结果会给开发者和 AI 看到，不能带出用户听过什么 */
internal class ModRehearsals {
    private val running = ConcurrentHashMap<String, Int>()

    suspend fun <T> during(modId: String, action: suspend () -> T): T {
        running.compute(modId) { _, count -> (count ?: 0) + 1 }
        try {
            return action()
        } finally {
            running.computeIfPresent(modId) { _, count -> (count - 1).takeIf { it > 0 } }
        }
    }

    operator fun contains(modId: String): Boolean = running.containsKey(modId)
}

/** 模组交来的歌。结果要和给的一一对应，所以有一首认不出来就算失败 */
internal class ModSongPicker(private val book: ModSongBook, private val everySong: suspend () -> List<SongItem>) {
    suspend fun pick(mod: InstalledMod, input: JsonElement, limit: Int): List<SongItem> {
        val values = input.list("songs")
        if (values.size > limit) throw IOException("up to $limit songs at once")
        return book.find(mod, values, everySong).also {
            if (it.isEmpty() || it.size != values.size) throw IOException(SongOperations.UNKNOWN_SONG)
        }
    }
}

/** 一次给一页。[after] 是前面已经给过几条，也就是上一页的 `next` */
internal class ModPageRequest(input: JsonElement, defaultLimit: Int = DEFAULT_LIMIT) {
    val after = input.wholeOrNull("after", 0, Int.MAX_VALUE / 2) ?: 0
    val limit = input.wholeOrNull("limit", 1, MAX_LIMIT) ?: defaultLimit

    /** [items] 比 [limit] 多出来的那一条说明后面还有 */
    fun <T> answer(items: List<T>, more: JsonObjectBuilder.() -> Unit = {}, describe: (T) -> JsonObject): JsonObject = buildJsonObject {
        put("items", JsonArray(items.take(limit).map(describe)))
        put("next", if (items.size > limit) after + limit else null)
        more()
    }

    companion object {
        private const val DEFAULT_LIMIT = 100
        const val MAX_LIMIT = 500
    }
}

internal fun JsonElement.wholeOrNull(name: String, min: Int, max: Int): Int? {
    val value = primitive(name)?.takeUnless { it is JsonNull } ?: return null
    return value.whole(min..max) ?: throw IOException("$name must be a whole number from $min to $max")
}

private fun JsonPrimitive.whole(range: IntRange): Int? = intOrNull?.takeIf { it in range }

/** 用户刚点过这个模组才问，而且每次都问。不同意以后，这一次点击不能再问别的 */
internal suspend fun ModAttention.agree(mod: InstalledMod, consent: ModConsent, request: ModConsentRequest) {
    require(mod.id, silent = false)
    if (consent.ask(mod.manifest.name, request)) return
    end(mod.id)
    throw ModDeclinedException()
}
