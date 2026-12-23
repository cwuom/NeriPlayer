package moe.ouom.neriplayer.mod.ui

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.mod.manifest.GestureSpot
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod

/**
 * 哪些手势有模组要，由谁接手
 *
 * [owners] 是接手的那一个，应用自己的操作让给它；几个模组要同一个手势时，模组列表里靠前的说了算。
 * [listeners] 只是想知道，应用照常处理
 */
data class GestureTable(val owners: Map<GestureSpot, String>, val listeners: Map<GestureSpot, List<String>>) {
    /** 这一块地方要认的手势 */
    fun wanted(area: GestureArea): Set<GestureKind> =
        (owners.keys + listeners.keys).filter { it.area == area }.mapTo(HashSet(), GestureSpot::kind)

    /** 这一块地方由模组接手的手势 */
    fun taken(area: GestureArea): Set<GestureKind> =
        owners.keys.filter { it.area == area }.mapTo(HashSet(), GestureSpot::kind)

    companion object {
        /** 没有模组要手势时是 null，界面上什么也不挂 */
        fun of(mods: List<InstalledMod>): GestureTable? {
            val owners = LinkedHashMap<GestureSpot, String>()
            val listeners = LinkedHashMap<GestureSpot, MutableList<String>>()
            for (mod in mods) {
                if (!mod.running || !mod.isGranted(ModPermission.Gesture)) continue
                for (gesture in mod.contributions.gestures) {
                    val spot = GestureSpot.of(gesture) ?: continue
                    if (gesture.replace) owners.putIfAbsent(spot, mod.id) else listeners.getOrPut(spot) { ArrayList() }.add(mod.id)
                }
            }
            return GestureTable(owners, listeners).takeIf { owners.isNotEmpty() || listeners.isNotEmpty() }
        }
    }
}

val ModManager.gestures: Flow<GestureTable?> get() = mods.map(GestureTable::of).distinctUntilChanged()
