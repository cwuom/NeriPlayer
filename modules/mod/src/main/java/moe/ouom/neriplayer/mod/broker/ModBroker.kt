package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.longOrNull
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 越权请求。继承 IOException 是因为它可能从 OkHttp 的拦截器里抛出 */
class ModDeniedException(val permission: ModPermission, message: String) : IOException(message)

internal interface ModPrivateData {
    fun read(modId: String): JsonObject

    /** 读改写必须是一个整体，同一个模组可能同时发来多次写入 */
    fun update(modId: String, change: (JsonObject) -> JsonObject)
    fun session(modId: String): JsonElement
}

internal class Operation(
    val permission: ModPermission,
    val run: suspend (InstalledMod, JsonElement) -> JsonElement
)

/**
 * 模组请求进入应用的唯一入口
 *
 * 每次调用都重新读取当前授权，不缓存结论：用户关掉一项权限后，下一次请求立即被拒绝。
 * 隔离进程发来的任何内容都不可信，包括它声称的权限
 */
internal class ModBroker(
    private val current: (modId: String) -> InstalledMod?,
    services: ModHostServices,
    private val http: ModHttp,
    private val data: ModPrivateData,
    book: ModSongBook,
    attention: ModAttention
) {
    private val operations: Map<String, Operation> = dataOperations() +
        SongOperations(services, book).all + ScreenOperations(services.screen, attention).all

    private fun dataOperations() = mapOf(
        "http.fetch" to Operation(ModPermission.Network) { mod, input -> http.fetch(NetworkScope.of(mod), input) },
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
        },
        "account.session" to Operation(ModPermission.Account) { mod, _ -> data.session(mod.id) }
    )

    suspend fun handle(modId: String, operation: String, input: JsonElement): JsonElement {
        val target = operations[operation] ?: throw IOException("unknown operation: $operation")
        val mod = current(modId)?.takeIf(InstalledMod::running) ?: throw IOException("mod is not running")
        if (!mod.isGranted(target.permission)) {
            throw ModDeniedException(target.permission, "permission ${target.permission.id} is not granted")
        }
        return target.run(mod, input)
    }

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
