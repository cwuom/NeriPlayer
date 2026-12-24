package moe.ouom.neriplayer.kmp.mod

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.mod.manifest.GestureSpot
import moe.ouom.neriplayer.mod.ui.GestureTable
import moe.ouom.neriplayer.mod.ui.gestures

/** 一块地方要认哪些手势。名字和清单里的一样：地方是 cover、lyrics、player，手势是 tap、doubleTap、drag 这些 */
data class ModGestureArea(
    val area: String, val wanted: Set<String>,
    /** 由模组接手的，应用自己的操作让给它。其余的只是有模组想知道，照常处理 */
    val taken: Set<String>
)

/** 播放页上由模组认的手势。没有模组要时什么也不报，界面上一个识别器都不用挂 */
class ModGestures internal constructor(private val manager: ModManager, private val ui: CoroutineScope, private val act: ModActs) {
    private var table: GestureTable? = null

    fun observe(onChange: (List<ModGestureArea>) -> Unit): Subscription = Subscription(ui.launch {
        manager.gestures.collect { found ->
            table = found
            onChange(if (found == null) emptyList() else GestureArea.entries.map { ModGestureArea(it.id, found.wanted(it).ids(), found.taken(it).ids()) })
        }
    })

    private fun Set<GestureKind>.ids(): Set<String> = mapTo(HashSet(), GestureKind::id)

    /** 返回 true 时由模组接手，应用自己的操作不用做了。[direction] 只有拖动封面才有，next 或者 previous */
    fun perform(area: String, kind: String, direction: String? = null): Boolean {
        val table = table ?: return false
        val spot = GestureSpot(GestureArea.entries.first { it.id == area }, GestureKind.entries.first { it.id == kind })
        table.listeners[spot].orEmpty().forEach { act.run(it, "gesture") { manager.reportGesture(it, spot) } }
        val owner = table.owners[spot] ?: return false
        act.run(owner, "gesture ${spot.handler}") { manager.runGesture(owner, spot, direction) }
        return true
    }
}
