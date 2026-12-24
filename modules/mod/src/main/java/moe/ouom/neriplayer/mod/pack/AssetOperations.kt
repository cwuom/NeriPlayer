package moe.ouom.neriplayer.mod.pack

import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.broker.text
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 模组读自己包里的文件。那本来就是它的，不需要权限；用到哪个读哪个，读完不留在内存里 */
internal class AssetOperations(private val read: (InstalledMod, String) -> ByteArray?) {
    val all: Map<String, Operation> = mapOf(
        "assets.text" to Operation(null) { mod, input -> JsonPrimitive(open(mod, input.text("path"), MAX_TEXT_BYTES).toString(Charsets.UTF_8)) },
        "assets.bytes" to Operation(null) { mod, input ->
            JsonPrimitive(Base64.getEncoder().encodeToString(open(mod, input.text("path"), MAX_BINARY_BYTES)))
        }
    )

    private suspend fun open(mod: InstalledMod, given: String, limit: Int): ByteArray {
        val path = PackPaths.clean(given)
        val bytes = withContext(Dispatchers.IO) { read(mod, path) } ?: throw IOException("there is no file '$path' in this mod")
        if (bytes.size > limit) throw IOException("'$path' is too large to read at once, at most ${limit / MEGABYTE} MB")
        return bytes
    }

    private companion object {
        const val MEGABYTE = 1024 * 1024

        /** 送进隔离进程的一条消息最多 8 MB，汉字和 base64 都要留出余量 */
        const val MAX_TEXT_BYTES = 4 * MEGABYTE
        const val MAX_BINARY_BYTES = 4 * MEGABYTE
    }
}
