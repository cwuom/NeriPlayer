package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 越权请求。继承 IOException 是因为它可能从 OkHttp 的拦截器里抛出 */
class ModDeniedException(val permission: ModPermission, message: String) : IOException(message)

/** 应用为模组提供的能力，由宿主实现；方法被调用时权限已经核对过 */
interface ModHostServices {
    suspend fun currentTrack(): JsonElement
    suspend fun play()
    suspend fun pause()
    suspend fun next()
    suspend fun previous()
    suspend fun seekTo(positionMs: Long)
    fun showToast(modName: String, message: String)
}

internal interface ModPrivateData {
    fun read(modId: String): JsonObject

    /** 读改写必须是一个整体，同一个模组可能同时发来多次写入 */
    fun update(modId: String, change: (JsonObject) -> JsonObject)
    fun session(modId: String): JsonElement
}

/**
 * 模组请求进入应用的唯一入口
 *
 * 每次调用都重新读取当前授权，不缓存结论：用户关掉一项权限后，下一次请求立即被拒绝。
 * 隔离进程发来的任何内容都不可信，包括它声称的权限
 */
internal class ModBroker(
    private val current: (modId: String) -> InstalledMod?,
    private val services: ModHostServices,
    private val http: ModHttp,
    private val data: ModPrivateData
) {
    private class Operation(
        val permission: ModPermission,
        val run: suspend (InstalledMod, JsonElement) -> JsonElement
    )

    private val operations: Map<String, Operation> = mapOf(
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
        "account.session" to Operation(ModPermission.Account) { mod, _ -> data.session(mod.id) },
        "player.current" to Operation(ModPermission.PlayerRead) { _, _ -> services.currentTrack() },
        "player.play" to Operation(ModPermission.PlayerControl) { _, _ -> done { services.play() } },
        "player.pause" to Operation(ModPermission.PlayerControl) { _, _ -> done { services.pause() } },
        "player.next" to Operation(ModPermission.PlayerControl) { _, _ -> done { services.next() } },
        "player.previous" to Operation(ModPermission.PlayerControl) { _, _ -> done { services.previous() } },
        "player.seek" to Operation(ModPermission.PlayerControl) { _, input ->
            val position = (input as? JsonObject)?.get("positionMs") as? JsonPrimitive
            done { services.seekTo(position?.longOrNull?.coerceAtLeast(0L) ?: throw IOException("invalid position")) }
        },
        "ui.toast" to Operation(ModPermission.Toast) { mod, input ->
            done { services.showToast(mod.manifest.name, input.text("message").take(MAX_TOAST_CHARS)) }
        }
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
        data.update(mod.id) { stored ->
            JsonObject(stored + (key to value)).also {
                if (it.toString().length > MAX_STORAGE_CHARS) throw IOException("storage is full")
            }
        }
        return JsonNull
    }

    private inline fun done(action: () -> Unit): JsonElement {
        action()
        return JsonNull
    }

    private fun JsonElement.text(name: String): String =
        ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull
            ?: throw IOException("missing argument: $name")

    private companion object {
        const val MAX_TOAST_CHARS = 200
        const val MAX_STORAGE_CHARS = 1024 * 1024
    }
}
