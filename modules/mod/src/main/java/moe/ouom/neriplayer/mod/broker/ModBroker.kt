package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.longOrNull
import moe.ouom.neriplayer.mod.consent.ModCaller
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModStoppedException
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl

/** 越权请求。继承 IOException 是因为它可能从 OkHttp 的拦截器里抛出 */
class ModDeniedException(val permission: ModPermission, message: String) : IOException(message)

/** 权限给了，但这一次不行：用户没有点过它，或者用户看了以后没有同意，后一种时 [byUser] 为 true */
open class ModRefusedException(message: String, val byUser: Boolean = false) : IOException(message)

/** 问过用户，用户没有同意。脚本据此分得出是用户不想做，不是出了错 */
internal class ModDeclinedException : ModRefusedException("the user did not agree", byUser = true)

internal interface ModPrivateData {
    fun read(modId: String): JsonObject

    /** 读改写必须是一个整体，同一个模组可能同时发来多次写入 */
    fun update(modId: String, change: (JsonObject) -> JsonObject)
}

/** [permission] 为空的只是计算，碰不到任何数据 */
internal class Operation(
    val permission: ModPermission?,
    val run: suspend (InstalledMod, JsonElement) -> JsonElement
)

/**
 * 模组请求进入应用的唯一入口
 *
 * 每次调用都重新读取当前授权，不缓存结论：用户关掉一项权限后，下一次请求立即被拒绝。
 * 隔离进程发来的任何内容都不可信，包括它声称的权限。
 * [ask] 在权限关着时问用户要不要打开，不该问的时候由它自己拒绝
 */
internal class ModBroker(
    private val current: (modId: String) -> InstalledMod?,
    private val http: ModHttp,
    private val data: ModPrivateData,
    more: List<Map<String, Operation>>,
    private val moved: (modId: String, url: HttpUrl) -> Unit = { _, _ -> },
    private val ask: suspend (InstalledMod, ModPermission) -> Boolean = { _, _ -> false }
) {
    private val operations: Map<String, Operation> = more.fold(dataOperations(), Map<String, Operation>::plus)

    private fun dataOperations() = mapOf(
        "http.fetch" to Operation(ModPermission.Network) { mod, input -> http.fetch(NetworkScope.of(mod), input) { moved(mod.id, it) } },
        "storage.get" to Operation(ModPermission.Storage) { mod, input ->
            data.read(mod.id)[input.text("key")] ?: JsonNull
        },
        "storage.set" to Operation(ModPermission.Storage, ::store),
        "storage.remove" to Operation(ModPermission.Storage) { mod, input ->
            val key = input.text("key")
            done { data.update(mod.id) { JsonObject(it - key) } }
        },
        "storage.keys" to Operation(ModPermission.Storage) { mod, _ ->
            JsonArray(data.read(mod.id).keys.map(::JsonPrimitive))
        }
    )

    fun permissionOf(operation: String): ModPermission? = operations[operation]?.permission

    /** 权限核对过、动手之前调用 [allowed] */
    suspend fun handle(modId: String, operation: String, input: JsonElement, allowed: suspend () -> Unit = {}): JsonElement {
        val target = operations[operation] ?: throw IOException("unknown operation: $operation")
        val mod = target.permission?.let { permitted(modId, it) } ?: running(modId)
        allowed()
        return target.run(mod, input)
    }

    /** 有 [permission] 的模组。用户答应以后要重新读一次，等他回答的工夫里模组可能更新过或停用了 */
    private suspend fun permitted(modId: String, permission: ModPermission): InstalledMod {
        val asked = running(modId)
        val mod = if (asked.isGranted(permission) || !agreed(asked, permission)) asked else running(modId)
        if (!mod.isGranted(permission)) throw ModDeniedException(permission, "permission ${permission.id} is not granted")
        return mod
    }

    /** 权限还没给时问用户。他答应的时候已经没有人在等结果了，就不再做这件事 */
    private suspend fun agreed(mod: InstalledMod, permission: ModPermission): Boolean {
        val answer = ask(mod, permission)
        if (answer && currentCoroutineContext()[ModCaller]?.left == true) throw IOException("nobody is waiting for this any more")
        return answer
    }

    private fun running(modId: String): InstalledMod =
        current(modId)?.takeIf(InstalledMod::running) ?: throw ModStoppedException()

    private fun store(mod: InstalledMod, input: JsonElement): JsonElement {
        val key = input.text("key")
        val value = (input as JsonObject)["value"] ?: JsonNull
        data.update(mod.id) { stored -> JsonObject(stored + (key to value)).withinStorage() }
        return JsonNull
    }
}

private const val MAX_STORAGE_CHARS = 1024 * 1024

internal fun JsonObject.withinStorage(): JsonObject =
    also { if (it.toString().length > MAX_STORAGE_CHARS) throw IOException("storage is full") }

internal inline fun done(action: () -> Unit): JsonElement {
    action()
    return JsonNull
}

internal fun JsonElement.primitive(name: String): JsonPrimitive? = (this as? JsonObject)?.get(name) as? JsonPrimitive

internal fun JsonElement.text(name: String): String =
    primitive(name)?.contentOrNull ?: throw IOException("missing argument: $name")

internal fun JsonElement.flag(name: String): Boolean =
    primitive(name)?.booleanOrNull ?: throw IOException("missing argument: $name")

internal fun JsonElement.whole(name: String): Long =
    primitive(name)?.longOrNull ?: throw IOException("missing argument: $name")

internal fun JsonElement.decimal(name: String): Float =
    primitive(name)?.floatOrNull ?: throw IOException("missing argument: $name")

internal fun JsonElement.list(name: String): JsonArray =
    (this as? JsonObject)?.get(name) as? JsonArray ?: throw IOException("missing argument: $name")
