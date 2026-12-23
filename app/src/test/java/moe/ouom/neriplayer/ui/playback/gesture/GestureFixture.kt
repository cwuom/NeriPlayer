package moe.ouom.neriplayer.ui.playback.gesture

import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.mod.manifest.GestureSpot
import moe.ouom.neriplayer.mod.ui.GestureTable

/** 一个假的模组，记下收到了哪些手势 */
internal class GestureFixture {
    /** `接手` 的写成 `cover.tap`，只是听到的前面加上 `heard `，拖动的后面带上方向 */
    val told = mutableListOf<String>()

    /** 前后有没有歌 */
    var canStep = true

    /** 正在放哪一首 */
    var song = "first"

    fun gestures(vararg taken: Pair<GestureArea, GestureKind>, heard: List<Pair<GestureArea, GestureKind>> = emptyList()) = ModGestures(
        GestureTable(
            taken.associate { (area, kind) -> GestureSpot(area, kind) to "owner" },
            heard.associate { (area, kind) -> GestureSpot(area, kind) to listOf("listener") }
        ),
        canStep = { canStep },
        playing = { song }
    ) { spot, owner, _, direction ->
        told += listOfNotNull("heard".takeIf { owner == null }, "${spot.area.id}.${spot.kind.id}", direction).joinToString(" ")
    }
}
