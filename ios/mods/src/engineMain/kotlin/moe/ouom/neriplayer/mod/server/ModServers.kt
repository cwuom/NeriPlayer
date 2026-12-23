package moe.ouom.neriplayer.mod.server

import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.mod.ModSessionVault
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModServerSpec
import moe.ouom.neriplayer.mod.store.InstalledMod

/** iOS 上只会是 [Unsupported]，其余和安卓一致 */
enum class ModServerProblem(val id: String) { Unsupported("failed") }

data class ModServerStatus(val spec: ModServerSpec, val lan: Boolean, val problem: ModServerProblem? = null)

/**
 * iOS 版还不能替模组开端口，这里顶替安卓的同名类
 *
 * 脚本来问地址时直接得到一句说得清楚的错误，界面据 [states] 标出没有开成，不会让人以为端口开着
 */
@Suppress("UNUSED_PARAMETER")
class ModServers internal constructor(
    vault: ModSessionVault, ports: ModPorts, private val log: (modId: String, level: Char, message: String) -> Unit,
    ask: suspend (modId: String, request: JsonObject) -> JsonElement
) {
    private val mutableStates = MutableStateFlow<Map<String, ModServerStatus>>(emptyMap())
    val states: StateFlow<Map<String, ModServerStatus>> = mutableStates.asStateFlow()

    internal val operations: Map<String, Operation> = listOf("server.address", "server.push").associateWith {
        Operation(ModPermission.Server) { _, _ -> throw IOException(REASON) }
    }

    internal suspend fun follow(mods: Flow<List<InstalledMod>>) = mods.map { all ->
        all.filter { it.running && it.isGranted(ModPermission.Server) }
            .mapNotNull { mod -> mod.contributions.server?.let { mod.id to ModServerStatus(it, lan = false, ModServerProblem.Unsupported) } }.toMap()
    }.distinctUntilChanged().collect { wanted ->
        (wanted.keys - mutableStates.value.keys).forEach { log(it, 'e', "port ${wanted.getValue(it).spec.port} could not be opened: $REASON") }
        mutableStates.value = wanted
    }

    /** 从来没有存过密钥 */
    internal fun forget(modId: String) = Unit
    internal fun hideKey(modId: String, message: String): String = message

    private companion object {
        const val REASON = "NeriPlayer for iOS cannot open ports for mods"
    }
}
