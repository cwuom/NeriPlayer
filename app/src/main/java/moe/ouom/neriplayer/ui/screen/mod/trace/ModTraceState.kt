package moe.ouom.neriplayer.ui.screen.mod.trace

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.trace.ModTraces
import moe.ouom.neriplayer.mod.trace.TraceEntry
import moe.ouom.neriplayer.mod.trace.TraceGroup
import moe.ouom.neriplayer.mod.trace.TraceKind
import moe.ouom.neriplayer.mod.trace.TraceResult

internal enum class ModTraceFilter(@param:StringRes val title: Int, val matches: (TraceEntry) -> Boolean) {
    All(CoreCommonR.string.mod_trace_all, { true }),
    Network(CoreCommonR.string.mod_trace_network, { it.group == TraceGroup.Network }),
    Data(CoreCommonR.string.mod_trace_data, { it.group == TraceGroup.Data }),
    Changes(CoreCommonR.string.mod_trace_changes, { it.group == TraceGroup.Change }),
    Screen(CoreCommonR.string.mod_trace_screen, { it.group == TraceGroup.Screen }),
    Refused(CoreCommonR.string.mod_trace_refused, { it.result == TraceResult.Refused }),
    Called(CoreCommonR.string.mod_trace_called, { it.group == TraceGroup.Called }),
    Switches(CoreCommonR.string.mod_trace_switches, { it.group == TraceGroup.App })
}

@Stable
internal class ModTraceState {
    var filter by mutableStateOf(ModTraceFilter.All)
    var query by mutableStateOf("")

    /** 点开看详情的那一条 */
    var openId by mutableStateOf<Long?>(null)

    /** 再点一次就回到全部 */
    fun toggle(wanted: ModTraceFilter) {
        filter = if (filter == wanted) ModTraceFilter.All else wanted
    }
}

/** 最上面的几个数字。[sites] 是连接过的网站和次数，次数多的在前；次数为 0 表示那是上次打开应用时的事 */
internal class ModTraceSummary(entries: List<TraceEntry>) {
    val sites: List<Pair<String, Int>>
    val changes: Int
    val refused: Int = entries.filter(ModTraceFilter.Refused.matches).sumOf(TraceEntry::count)

    init {
        val counts = LinkedHashMap<String, Int>()
        for (entry in entries) {
            val host = entry.subject
            if (host == null || entry.group != TraceGroup.Network || entry.result == TraceResult.Refused) continue
            counts[host] = (counts[host] ?: 0) + if (entry.kind == TraceKind.Host) 0 else entry.count
        }
        sites = counts.toList().sortedByDescending { it.second }
        changes = entries.filter { it.group == TraceGroup.Change && it.result == TraceResult.Done }.sumOf(TraceEntry::count)
    }
}

/** 开着这一页时才看，每秒比较一次有没有变化，关掉或切到后台就停。读完之前是空的 */
@Composable
internal fun rememberModTrace(traces: ModTraces, modId: String): State<List<TraceEntry>?> {
    val owner = LocalLifecycleOwner.current
    return produceState(null, traces, modId, owner) {
        val view = traces.view(modId)
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                view.refresh()?.let { value = it }
                delay(REFRESH_MILLIS)
            }
        }
    }
}

private const val REFRESH_MILLIS = 1_000L
