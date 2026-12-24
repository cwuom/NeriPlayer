package moe.ouom.neriplayer.mod.server

import java.io.IOException
import java.net.BindException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.ModSessionVault
import moe.ouom.neriplayer.mod.broker.Operation
import moe.ouom.neriplayer.mod.broker.text
import moe.ouom.neriplayer.mod.broker.whole
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModServerSpec
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 端口没有开成的原因 */
enum class ModServerProblem(val id: String) {
    Invalid("invalid"),

    /** 应用自己要用 */
    Reserved("reserved"),

    /** 别的模组或别的应用占着 */
    InUse("in-use"),
    Failed("failed")
}

/** 一个模组的端口现在怎么样，[problem] 为空就是开着。[lan] 是真的开给了局域网，不只是脚本想要 */
data class ModServerStatus(val spec: ModServerSpec, val lan: Boolean, val problem: ModServerProblem? = null)

/** 可以直接打开的地址，需要密钥的已经带上。[lan] 为空表示没有开给局域网，或者现在没有连上 */
class ModServerAddress(val local: String, val lan: String?)

/**
 * 模组开放的端口
 *
 * 监听在应用进程里，脚本留在隔离进程，有请求来了才被叫醒，闲着的端口不会让它一直开着。
 * 没有模组开端口时，这里没有线程也没有连接。模组关掉、收回权限或卸载后端口随即关上，
 * 在关上之前到达的请求也会因为 [ask] 重新核对授权而被拒绝
 */
class ModServers internal constructor(
    vault: ModSessionVault,
    private val ports: ModPorts,
    private val log: (modId: String, level: Char, message: String) -> Unit,
    private val limits: ServerLimits = ServerLimits(),
    private val read: (modId: String, path: String) -> ByteArray? = { _, _ -> null },
    private val ask: suspend (modId: String, request: JsonObject) -> JsonElement
) {
    private class Plan(val modId: String, val spec: ModServerSpec, val lan: Boolean) {
        /** 只有这些变了才需要重新监听，加一条路由不会断开正在用的人 */
        val binding = listOf(spec.port, lan, spec.open, spec.origins)
        val status = ModServerStatus(spec, lan)

        override fun equals(other: Any?) = other is Plan && modId == other.modId && status == other.status
        override fun hashCode() = modId.hashCode()
    }

    private class Listening(val port: Int, val binding: List<Any>, val server: ModHttpServer)

    private val keys = ServerKeys(vault)
    private val changes = Mutex()
    private val listening = HashMap<String, Listening>()
    private var plans = emptyList<Plan>()
    private val mutableStates = MutableStateFlow<Map<String, ModServerStatus>>(emptyMap())
    val states: StateFlow<Map<String, ModServerStatus>> = mutableStates.asStateFlow()

    internal val operations: Map<String, Operation> = mapOf(
        "server.address" to Operation(ModPermission.Server) { mod, input -> describe(mod.id, input.whole("port").toInt()) },
        "server.push" to Operation(ModPermission.Server) { mod, input ->
            val data = input.text("data")
            if (data.length > MAX_PUSH_CHARS) throw IOException("the message is larger than ${MAX_PUSH_CHARS / 1024} K characters")
            JsonPrimitive(changes.withLock { listening[mod.id] }?.server?.streams?.push(input.text("channel"), data) ?: 0)
        }
    )

    internal suspend fun follow(mods: Flow<List<InstalledMod>>) = mods
        .map { all -> all.mapNotNull(::planOf) }
        .distinctUntilChanged()
        .collect { wanted ->
            changes.withLock {
                plans = wanted
                settle()
            }
        }

    /** 端口刚才被占着，再试一次 */
    suspend fun retry() = withContext(Dispatchers.IO) { changes.withLock { settle() } }

    /** 有的系统会在应用被挂起时收走端口，监听的一方却看不出来。回到前台时全部关掉重开 */
    suspend fun reopen() = withContext(Dispatchers.IO) {
        changes.withLock {
            listening.values.forEach { it.server.stop() }
            listening.clear()
            settle()
        }
    }

    /** 现在开着的端口能从哪里打开，没有开着时为空 */
    suspend fun address(modId: String): ModServerAddress? = withContext(Dispatchers.IO) {
        val status = states.value[modId]?.takeIf { it.problem == null } ?: return@withContext null
        val query = if (status.spec.open) "" else "?${RequestGuard.KEY}=${keys.of(modId)}"
        fun at(host: String) = "http://$host:${status.spec.port}/$query"
        ModServerAddress(at(ModHttpServer.LOOPBACK), if (status.lan) ports.lanAddress()?.let(::at) else null)
    }

    /** 换一个密钥，正在用旧密钥听着的连接一起断开 */
    suspend fun renewKey(modId: String) = withContext(Dispatchers.IO) {
        changes.withLock {
            keys.renew(modId)
            listening[modId]?.server?.streams?.drop()
        }
        log(modId, 'i', "the key of the port was renewed")
    }

    internal fun forget(modId: String) = keys.forget(modId)

    internal fun hideKey(modId: String, message: String): String = keys.hide(modId, message)

    private fun planOf(mod: InstalledMod): Plan? {
        val spec = mod.contributions.server ?: return null
        if (!mod.running || !mod.isGranted(ModPermission.Server)) return null
        return Plan(mod.id, spec, spec.lan && mod.isGranted(ModPermission.LanServer))
    }

    /** 先关再开，一个模组让出来的端口另一个马上就能用 */
    private suspend fun settle() {
        val wanted = plans.associateBy(Plan::modId)
        listening.filter { (modId, current) -> wanted[modId]?.binding != current.binding }.forEach { (modId, current) ->
            listening -= modId
            current.server.stop()
            log(modId, 'i', "port ${current.port} is closed")
        }
        val before = mutableStates.value
        mutableStates.value = wanted.mapValues { (modId, plan) ->
            val problem = if (modId in listening) null else open(plan)
            if (problem != null && before[modId]?.problem != problem) log(modId, 'e', "port ${plan.spec.port} could not be opened: ${problem.id}")
            plan.status.copy(problem = problem)
        }
    }

    private suspend fun open(plan: Plan): ModServerProblem? {
        val modId = plan.modId
        val spec = plan.spec
        if (spec.port !in PORTS) return ModServerProblem.Invalid
        if (spec.port in ports.reserved()) return ModServerProblem.Reserved
        // 一个只在本机、一个开给局域网时，有的系统会让两个都监听成功
        if (listening.values.any { it.port == spec.port }) return ModServerProblem.InUse
        val server = ModHttpServer(
            spec, plan.lan, { keys.of(modId) }, ports, limits, { level, message -> log(modId, level, message) }, { read(modId, it) }
        ) { ask(modId, it) }
        try {
            // 密钥存不下来就不开，不然每次重启都会变
            if (!spec.open) keys.of(modId)
            server.start(limits.readMillis.toInt(), true)
        } catch (error: IOException) {
            server.stop()
            if (error is BindException) return ModServerProblem.InUse
            log(modId, 'e', error.message ?: "the port could not be opened")
            return ModServerProblem.Failed
        }
        listening[modId] = Listening(spec.port, plan.binding, server)
        log(modId, 'i', "port ${spec.port} is open ${reach(plan)}${if (spec.open) ", without a key" else ""}")
        return null
    }

    private fun reach(plan: Plan) = when {
        plan.lan -> "to the local network"
        plan.spec.lan -> "on this device only, ${ModPermission.LanServer.id} is not granted"
        else -> "on this device only"
    }

    /** 脚本刚声明完就会来问，端口可能还没开好 */
    private suspend fun describe(modId: String, port: Int): JsonElement {
        val status = withTimeoutOrNull(OPEN_MILLIS) { states.mapNotNull { it[modId] }.first { it.spec.port == port } }
            ?: throw IOException("the port did not open in time")
        val address = address(modId)
        return buildJsonObject {
            put("port", status.spec.port)
            put("open", status.spec.open)
            put("local", address?.local)
            put("lan", address?.lan)
            put("problem", status.problem?.id?.let(::JsonPrimitive) ?: JsonNull)
        }
    }

    private companion object {
        val PORTS = 1024..65535
        const val OPEN_MILLIS = 3_000L
        const val MAX_PUSH_CHARS = 256 * 1024
    }
}
