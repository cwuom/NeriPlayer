package moe.ouom.neriplayer.mod.page

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.broker.ModScreen
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.manifest.ModHomeSpec
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModRegistry

/** 首页现在的一部分。[id] 是普通文字，应用自己的和音源模组加的写在一起，[visible] 是用户有没有开着它 */
data class ModHomeSection(val id: String, val title: String, val visible: Boolean)

/** 谁来管首页。用户的选择记在模组自己的记录里，关掉再打开还是他选的那个 */
class ModHomeDesk internal constructor(
    private val registry: ModRegistry, private val screen: ModScreen, private val log: (modId: String, message: String) -> Unit, private val now: () -> Long
) {
    internal val operations: Map<String, Operation> = mapOf(
        "ui.homeSections" to Operation(ModPermission.Home) { _, _ ->
            JsonArray(
                screen.homeSections().map { section ->
                    buildJsonObject {
                        put("id", section.id)
                        put("title", section.title)
                        put("visible", section.visible)
                    }
                }
            )
        }
    )

    /** 用户选了 [modId]，为空时把首页要回来 */
    fun choose(modId: String?) = ModHomes.choose(registry.mods.value, modId, now()).forEach { (id, turn) ->
        registry.change(id) { it.copy(homeTurn = turn) }
    }

    /** 模组想把用户开着的全藏起来时不听它的，原因要让写模组的人知道 */
    fun checkHidden(modId: String, visible: List<String>, spec: ModHomeSpec) {
        if (ModHomes.hidesAll(visible, spec)) log(modId, "neri.ui.home would hide every section of Home, so nothing is hidden")
    }

    internal fun seat(mod: InstalledMod): InstalledMod = ModHomes.queued(mod, now())
}
