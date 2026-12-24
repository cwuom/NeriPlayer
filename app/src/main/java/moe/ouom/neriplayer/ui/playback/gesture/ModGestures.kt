package moe.ouom.neriplayer.ui.playback.gesture

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.mod.manifest.GestureSpot
import moe.ouom.neriplayer.mod.ui.GestureTable
import moe.ouom.neriplayer.mod.ui.gestures

/** 模组要的手势。没有模组要时是 null，各处照原来的样子，一个监听也不挂 */
internal val LocalModGestures = compositionLocalOf<ModGestures?> { null }

/** 把一个手势交出去：接手的模组、只想知道的模组，和拖动封面的方向 */
internal typealias GestureSender = (spot: GestureSpot, owner: String?, listeners: List<String>, direction: String?) -> Unit

@Stable
internal class ModGestures(
    private val table: GestureTable,
    val canStep: (forward: Boolean) -> Boolean = PlayerScriptPort::canStep,
    private val playing: () -> String? = { PlayerScriptPort.songKey },
    private val send: GestureSender
) {
    private val wanted = GestureArea.entries.associateWith(table::wanted)
    private val taken = GestureArea.entries.associateWith(table::taken)
    private var singleTap: Job? = null

    /** 封面和歌词已经认下的那根手指，外面的播放页不再管它 */
    var claimed: PointerId? = null

    fun wants(area: GestureArea, kind: GestureKind): Boolean = kind in wanted.getValue(area)
    fun takes(area: GestureArea, kind: GestureKind): Boolean = kind in taken.getValue(area)
    fun wantsAny(area: GestureArea, kinds: Set<GestureKind>): Boolean = wanted.getValue(area).any(kinds::contains)
    fun takesAny(area: GestureArea, kinds: Set<GestureKind>): Boolean = taken.getValue(area).any(kinds::contains)

    /** 返回真时由模组接手，应用自己的操作不用做了 */
    fun perform(area: GestureArea, kind: GestureKind, direction: String? = null): Boolean {
        val spot = GestureSpot(area, kind)
        val owner = table.owners[spot]
        val listeners = table.listeners[spot].orEmpty()
        if (owner != null || listeners.isNotEmpty()) send(spot, owner, listeners, direction)
        return owner != null
    }

    /** 等到确定不是双击再点。等的时候换了歌就不点了，点的是上一首的歌词 */
    fun tapLater(scope: CoroutineScope, waitMillis: Long, tap: () -> Unit) {
        singleTap?.cancel()
        val song = playing()
        singleTap = scope.launch {
            delay(waitMillis.milliseconds)
            if (playing() == song) tap()
        }
    }

    fun forgetTap() {
        singleTap?.cancel()
    }
}

@Composable
internal fun rememberModGestures(mods: AppMods): ModGestures? {
    val table by remember(mods) { mods.manager.gestures }.collectAsStateWithLifecycle(null)
    return remember(mods, table) { table?.let { ModGestures(it, send = mods::onGesture) } }
}

internal class CoverTaps(val onClick: () -> Unit, val onDoubleClick: (() -> Unit)?, val onLongClick: () -> Unit)

/** 封面上的点、双击和长按。有模组要双击时，点一下要等到确定不是双击才算数 */
@Composable
internal fun modCoverTaps(onClick: () -> Unit, onLongClick: () -> Unit): CoverTaps {
    val gestures = LocalModGestures.current ?: return CoverTaps(onClick, null, onLongClick)
    fun around(kind: GestureKind, own: () -> Unit): () -> Unit = { if (!gestures.perform(GestureArea.Cover, kind)) own() }
    return CoverTaps(
        around(GestureKind.Tap, onClick),
        around(GestureKind.DoubleTap, onClick).takeIf { gestures.wants(GestureArea.Cover, GestureKind.DoubleTap) },
        around(GestureKind.LongPress, onLongClick)
    )
}

/** 长按一行歌词 */
@Composable
internal fun <T> modLyricHold(own: (T) -> Unit): (T) -> Unit {
    val gestures = LocalModGestures.current?.takeIf { it.wants(GestureArea.Lyrics, GestureKind.LongPress) } ?: return own
    return remember(gestures, own) { { line: T -> if (!gestures.perform(GestureArea.Lyrics, GestureKind.LongPress)) own(line) } }
}

/** 点一行歌词。模组接手了双击时要等一会儿才算数，不然双击的第一下就跳过去了 */
@Composable
internal fun <T> modLyricTap(own: (T) -> Unit): (T) -> Unit {
    val gestures = LocalModGestures.current?.takeIf { it.takes(GestureArea.Lyrics, GestureKind.DoubleTap) } ?: return own
    val scope = rememberCoroutineScope()
    val waitMillis = LocalViewConfiguration.current.doubleTapTimeoutMillis
    return remember(gestures, scope, own) { { line: T -> gestures.tapLater(scope, waitMillis) { own(line) } } }
}
