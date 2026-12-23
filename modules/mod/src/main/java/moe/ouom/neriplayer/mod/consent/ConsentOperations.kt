package moe.ouom.neriplayer.mod.consent

import java.io.IOException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.broker.primitive
import moe.ouom.neriplayer.mod.broker.text
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 模组提前问一项权限或选项。只能问清单里写过的，所以不需要别的权限 */
internal class ConsentOperations(private val questions: ModQuestions) {
    val all: Map<String, Operation> = mapOf(
        "permissions.state" to Operation(null) { mod, input ->
            val wish = permission(mod, input)
            JsonPrimitive(if (mod.isGranted(wish.permission)) "granted" else if (wish.key in mod.muted) "blocked" else "denied")
        },
        "permissions.request" to Operation(null) { mod, input ->
            JsonPrimitive(questions.agree(mod.id, permission(mod, input), reason(input)))
        },
        "settings.request" to Operation(null) { mod, input ->
            val key = input.text("key")
            val wish = ModWish.find(mod.manifest, ModWish.optionKey(key)) ?: throw IOException("there is no switch $key in the header")
            JsonPrimitive(questions.agree(mod.id, wish, reason(input)))
        }
    )

    private fun permission(mod: InstalledMod, input: JsonElement): ModWish.Permission {
        val id = input.text("id")
        return ModWish.find(mod.manifest, id) as? ModWish.Permission ?: throw IOException("add @permission $id to the header first")
    }

    private fun reason(input: JsonElement): String = input.primitive("reason")?.contentOrNull.orEmpty()
}
