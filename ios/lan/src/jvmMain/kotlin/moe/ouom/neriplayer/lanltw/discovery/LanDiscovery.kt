package moe.ouom.neriplayer.lanltw.discovery

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.data.model.lan.LanDiscoveredRoom

/** JVM 这边只用来在本机和原生实现对跑，不广播也不搜索 */
@Suppress("UNUSED_PARAMETER")
class LanDiscovery(context: Context) {
    val nearby: StateFlow<List<LanDiscoveredRoom>> = MutableStateFlow(emptyList())
    fun advertise(roomId: String, name: String, port: Int, onError: () -> Unit) = Unit
    fun discover(onError: () -> Unit) = Unit
    fun stop() = Unit
    fun unregister() = Unit
}
