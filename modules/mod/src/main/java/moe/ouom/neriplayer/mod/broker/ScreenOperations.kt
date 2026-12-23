package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 会打断用户的内容。提示一闪而过，随时可以弹；其余的只在用户刚用过这个模组时才允许 */
internal class ScreenOperations(private val screen: ModScreen, private val attention: ModAttention) {
    /** 同时要弹几个时排队，轮到以后再看一次用户还在不在用，前一个被关掉的话后面的就不弹了 */
    private val turn = Mutex()

    val all: Map<String, Operation> = mapOf(
        "ui.toast" to Operation(ModPermission.Toast) { mod, input ->
            done { screen.toast(mod.manifest.name, input.text("message").take(MAX_TOAST_CHARS)) }
        },
        "ui.dialog" to asked(ModPermission.Dialog) { mod, input -> screen.ask(mod.manifest.name, ModDialog.read(input)) },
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
    ) = Operation(permission) { mod, input ->
        attention.require(mod.id, silent = false)
        turn.withLock {
            attention.require(mod.id, silent = false)
            run(mod, input) ?: closed.also { attention.end(mod.id) }
        }
    }

    private companion object {
        const val MAX_TOAST_CHARS = 200
        const val MAX_TEXT_CHARS = 100_000
        const val MAX_URL_CHARS = 2_048
    }
}
