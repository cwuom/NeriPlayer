package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 会打断用户的内容。提示一闪而过，随时可以弹；其余的只在用户刚用过这个模组时才允许 */
internal class ScreenOperations(private val screen: ModScreen, private val attention: ModAttention) {
    val all: Map<String, Operation> = mapOf(
        "ui.toast" to Operation(ModPermission.Toast) { mod, input ->
            done { screen.toast(mod.manifest.name, input.text("message").take(MAX_TOAST_CHARS)) }
        },
        "ui.dialog" to attended(ModPermission.Dialog) { mod, input ->
            screen.ask(mod.manifest.name, ModDialog.read(input)) ?: JsonNull.also { attention.end(mod.id) }
        },
        "ui.copy" to attended(ModPermission.Share) { mod, input ->
            done { screen.copy(mod.manifest.name, input.text("text").take(MAX_TEXT_CHARS)) }
        },
        "ui.open" to attended(ModPermission.Share) { mod, input ->
            val url = input.text("url").takeIf { it.length <= MAX_URL_CHARS }?.toHttpUrlOrNull()
                ?: throw IOException("only http and https addresses can be opened")
            JsonPrimitive(screen.open(mod.manifest.name, url.toString()))
        },
        "ui.share" to attended(ModPermission.Share) { _, input ->
            done { screen.share(input.text("text").take(MAX_TEXT_CHARS)) }
        }
    )

    private fun attended(permission: ModPermission, run: suspend (InstalledMod, JsonElement) -> JsonElement) =
        Operation(permission) { mod, input ->
            attention.require(mod.id)
            run(mod, input)
        }

    private companion object {
        const val MAX_TOAST_CHARS = 200
        const val MAX_TEXT_CHARS = 100_000
        const val MAX_URL_CHARS = 2_048
    }
}
