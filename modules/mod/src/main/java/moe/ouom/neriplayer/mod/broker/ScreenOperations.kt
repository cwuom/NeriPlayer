package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.dialog.ModDialogReader
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 会打断用户的内容。提示一闪而过，随时可以弹；其余的只在用户刚用过这个模组时才允许 */
internal class ScreenOperations(private val screen: ModScreen, private val attention: ModAttention, private val dialogs: ModDialogReader) {
    val all: Map<String, Operation> = mapOf(
        "ui.toast" to Operation(ModPermission.Toast) { mod, input ->
            done { screen.toast(mod.manifest.name, input.text("message").take(MAX_TOAST_CHARS)) }
        },
        // 打开的是应用自己的页面，什么也读不到；没有用户点它就不能打开，所以不另外要权限
        "ui.show" to Operation(null) { mod, input ->
            val wanted = input.text("page")
            val page = AppPage.entries.firstOrNull { it.id == wanted } ?: throw IOException("unknown page: $wanted")
            attention.require(mod.id, silent = true)
            done { screen.show(page) }
        },
        "ui.dialog" to asked(ModPermission.Dialog) { mod, input -> screen.ask(mod.manifest.name, dialogs.dialog(mod, input)) },
        "ui.copy" to attended { mod, input ->
            done { screen.copy(mod.manifest.name, input.text("text").take(MAX_TEXT_CHARS)) }
        },
        "ui.open" to asked(ModPermission.Share, JsonPrimitive(false)) { mod, input ->
            val url = input.text("url").takeIf { it.length <= MAX_URL_CHARS }?.toHttpUrlOrNull()
                ?: throw IOException("only http and https addresses can be opened")
            JsonPrimitive(true).takeIf { screen.open(mod.manifest.name, url.toString()) }
        },
        "ui.share" to attended { _, input ->
            done { screen.share(input.text("text").take(MAX_TEXT_CHARS)) }
        }
    )

    private fun attended(run: suspend (InstalledMod, JsonElement) -> JsonElement) = Operation(ModPermission.Share) { mod, input ->
        attention.require(mod.id, silent = true)
        run(mod, input)
    }

    /** 要等用户回答的。[run] 得到空表示用户关掉了，这一次就到此为止，脚本收到 [closed] */
    private fun asked(
        permission: ModPermission, closed: JsonElement = JsonNull, run: suspend (InstalledMod, JsonElement) -> JsonElement?
    ) = Operation(permission) { mod, input -> attention.ask(mod.id) { run(mod, input) } ?: closed }

    private companion object {
        const val MAX_TOAST_CHARS = 200
        const val MAX_TEXT_CHARS = 100_000
        const val MAX_URL_CHARS = 2_048
    }
}
