package moe.ouom.neriplayer.mod.source

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.consent.ModCaller
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 这个模组的音源现在做不做得了 [method]。关着、没给音源权限或者没写这个方法都算做不了 */
fun InstalledMod.offers(method: String): Boolean =
    running && isGranted(ModPermission.Source) && contributions.source?.supports(method) == true

/** 要登录的平台有没有登录着，不用登录的一直算登录着 */
internal val InstalledMod.signedIn: Boolean
    get() = contributions.source?.login == null || accountName != null && !accountExpired

/** 用户改东西用的都是这个，写到一半断掉时结果说不准，给够时间 */
internal const val WRITE_MILLIS = 60_000L

/** 用户在应用里对一个音源做的事都从这里交给它。做不了时直接失败，一个字也不会交出去 */
internal class SourceCalls(private val manager: ModManager) {
    fun find(modId: String, method: String): InstalledMod? = manager.find(modId)?.takeIf { it.offers(method) }

    /** [quiet] 是没有人在等的事，失败由调用的地方自己记 */
    suspend fun ask(
        mod: InstalledMod, method: String, timeoutMillis: Long = ModManager.CALL_TIMEOUT_MILLIS, quiet: Boolean = false,
        input: JsonObjectBuilder.() -> Unit
    ): JsonElement {
        if (mod.contributions.source?.supports(method) != true) throw IOException("the source does not support $method")
        val caller = if (quiet) null else ModCaller(tapped = false)
        return manager.call(mod.id, "source.$method", buildJsonObject(input), ModPermission.Source, timeoutMillis, caller)
    }
}

/** 可以直接返回数组，也可以返回 { items }。什么都没返回当作没有 */
internal fun listIn(answer: JsonElement, limit: Int): List<JsonElement> = when (answer) {
    is JsonArray -> answer
    is JsonObject -> (answer["items"] as? JsonArray).orEmpty()
    JsonNull -> emptyList()
    else -> throw IOException("expected a list")
}.take(limit)

internal fun JsonObject.flag(name: String): Boolean = (this[name] as? JsonPrimitive)?.booleanOrNull == true

/** 数量和时间，负数和不是数字的都当作没给 */
internal fun JsonObject.amount(name: String): Long? =
    (this[name] as? JsonPrimitive)?.doubleOrNull?.takeIf { it >= 0.0 && it < MAX_AMOUNT }?.toLong()

/** 编号可能是数字，太长的存不下，当作没给 */
internal fun JsonObject.identifier(name: String = "id"): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() && it.length <= MAX_ID_CHARS }

internal fun JsonObject.words(name: String, limit: Int = MAX_TEXT_CHARS): String = plain(this[name]).take(limit)

/** 作者这类内容可以是一个名字，也可以是 [{ id, name }] 或者几个名字 */
internal fun JsonObject.names(name: String): String = when (val value = this[name]) {
    is JsonArray -> value.map { if (it is JsonObject) plain(it["name"]) else plain(it) }.filter(String::isNotEmpty).joinToString(" / ")
    is JsonObject -> plain(value["name"])
    else -> plain(value)
}.take(MAX_TEXT_CHARS)

private fun plain(value: JsonElement?): String = (value as? JsonPrimitive)?.contentOrNull.orEmpty()

private const val MAX_AMOUNT = 1e15
private const val MAX_ID_CHARS = 512
private const val MAX_TEXT_CHARS = 512
