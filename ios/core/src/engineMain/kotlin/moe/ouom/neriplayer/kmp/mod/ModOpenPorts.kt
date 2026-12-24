package moe.ouom.neriplayer.kmp.mod

import java.net.InetAddress
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.lanltw.session.isLanAddress
import moe.ouom.neriplayer.lanltw.session.lanHostAddress
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.server.ModPorts

/** 一个模组想开的端口。[isOpen] 为假、[problem] 又是空的，说明模组没有在运行 */
data class ModPort(
    val number: Int, val isOpen: Boolean, val needsKey: Boolean,
    /** 脚本想让局域网里的设备也能访问，允不允许由用户定 */
    val wantsLan: Boolean,
    val isOnLan: Boolean,
    /** invalid、reserved、in-use 或 failed */
    val problem: String?
)

/** 可以直接打开的地址，需要密钥的已经带上，不能显示在屏幕上。[lan] 为空表示没有开给局域网，或者现在没有连上 */
data class ModPortAddress(val local: String, val lan: String?)

/** 和一起听用同一套办法认出局域网 */
internal class HostPorts : ModPorts {
    /** 听歌统计服务可能还没打开，它的端口也要留着 */
    @Volatile
    var dataServer = 0

    override suspend fun reserved(): Set<Int> = setOf(dataServer)
    override suspend fun lanAddress(): String? = lanHostAddress(null).ifEmpty { null }
    override fun isLan(local: InetAddress): Boolean = isLanAddress(local)
}

/** 模组开放的端口 */
class ModOpenPorts internal constructor(private val manager: ModManager, private val own: HostPorts, private val ui: CoroutineScope) {
    private val servers get() = manager.servers

    /** 应用自己要用的端口，模组占不了 */
    fun reserve(port: Int) {
        own.dataServer = port
    }

    /** 以模组的标识为键，没有声明端口的不在里面 */
    fun observe(onChange: (Map<String, ModPort>) -> Unit): Subscription = Subscription(ui.launch {
        combine(manager.mods, servers.states) { mods, states ->
            mods.mapNotNull { mod ->
                val spec = mod.contributions.server ?: return@mapNotNull null
                val state = states[mod.id]
                mod.id to ModPort(spec.port, state != null && state.problem == null, !spec.open, spec.lan, state?.lan == true, state?.problem?.id)
            }.toMap()
        }.distinctUntilChanged().collect { onChange(it) }
    })

    @Throws(NeriException::class, CancellationException::class)
    suspend fun address(id: String): ModPortAddress? = modGuarded { servers.address(id)?.let { ModPortAddress(it.local, it.lan) } }

    /** 端口刚才被占着，再试一次 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun retry() = modGuarded { servers.retry() }

    /** 正在用旧密钥的马上断开 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun renewKey(id: String) = modGuarded { servers.renewKey(id) }

    /** 应用挂起时系统会收走端口，回到前台要重新开 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun reopen() = modGuarded { if (servers.states.value.isNotEmpty()) servers.reopen() }
}
