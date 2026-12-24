@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package moe.ouom.neriplayer.lanltw.discovery

import android.content.Context
import cnames.structs._DNSServiceRef_t
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.refTo
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.lan.LAN_PROTOCOL_VERSION
import moe.ouom.neriplayer.data.model.lan.LanDiscoveredRoom
import platform.darwin.DNSServiceBrowse
import platform.darwin.DNSServiceGetAddrInfo
import platform.darwin.DNSServiceRefDeallocate
import platform.darwin.DNSServiceRegister
import platform.darwin.DNSServiceResolve
import platform.darwin.DNSServiceSetDispatchQueue
import platform.darwin.dispatch_get_main_queue
import platform.darwin.kDNSServiceFlagsAdd
import platform.darwin.kDNSServiceInterfaceIndexLocalOnly
import platform.darwin.kDNSServiceProtocol_IPv4
import platform.posix.NI_MAXHOST
import platform.posix.NI_NUMERICHOST
import platform.posix.getnameinfo
import platform.posix.sockaddr

private const val TAG = "LAN-Discovery"
private const val TYPE = "_neriplayer._tcp"
private const val MAX_ID_LENGTH = 64
private const val MAX_NAME_LENGTH = 24

/** 在哪些网卡上广播和寻找。测试只留在本机，免得在真实的网络里冒出假房间 */
object BonjourScope {
    val EVERYWHERE: UInt = 0u
    val THIS_DEVICE: UInt = kDNSServiceInterfaceIndexLocalOnly
    var network: UInt = EVERYWHERE
}

/** 用 Bonjour 广播和寻找房间，与安卓的 NSD 是同一种服务。所有回调都在主线程，状态也只在主线程上 */
class LanDiscovery(@Suppress("UNUSED_PARAMETER") context: Context) {
    private val rooms = LinkedHashMap<String, LanDiscoveredRoom>()
    private val lookups = HashMap<String, Lookup>()
    private val mutable = MutableStateFlow<List<LanDiscoveredRoom>>(emptyList())
    val nearby: StateFlow<List<LanDiscoveredRoom>> = mutable
    private var registration: Query? = null
    private var browsing: Query? = null

    fun advertise(roomId: String, name: String, port: Int, onError: () -> Unit) {
        unregister()
        val record = textRecord(linkedMapOf("room" to roomId, "name" to name, "version" to LAN_PROTOCOL_VERSION.toString()))
        registration = Query.start({ code ->
            NPLogger.w(TAG, "stage=advertise-failed code=$code port=$port")
            unregister()
            onError()
        }) { reference, context ->
            // 端口按网络字节序交给系统
            val networkPort = ((port and 0xff shl 8) or (port shr 8)).toUShort()
            DNSServiceRegister(reference, 0u, BonjourScope.network, "Neri-${roomId.take(8)}", TYPE, null, null, networkPort, record.size.convert(), record.refTo(0),
                staticCFunction { _, _, error, _, _, _, context -> context.query().check(error) }, context)
        }
    }

    fun unregister() {
        registration?.close()
        registration = null
    }

    fun discover(onError: () -> Unit) {
        if (browsing != null) return
        browsing = Query.start({ code ->
            NPLogger.w(TAG, "stage=discovery-failed code=$code")
            stop()
            onError()
        }, this) { reference, context ->
            DNSServiceBrowse(reference, 0u, BonjourScope.network, TYPE, null, staticCFunction { _, flags, network, error, name, type, domain, context ->
                val query = context.query()
                if (query.check(error)) query.owner!!.changed(flags and kDNSServiceFlagsAdd != 0u, network, name!!.toKString(), type!!.toKString(), domain!!.toKString())
            }, context)
        }
    }

    fun stop() {
        browsing?.close()
        browsing = null
        lookups.values.forEach { it.close() }
        lookups.clear()
        rooms.clear()
        publish()
    }

    private fun changed(isAdded: Boolean, network: UInt, name: String, type: String, domain: String) {
        if (isAdded) {
            // 同一个房间在几张网卡上各报一次，认第一次的就行
            if (name !in lookups) lookups[name] = Lookup(this, name, network).also { it.resolve(type, domain) }
        } else if (lookups[name]?.network == network) {
            lookups.remove(name)?.close()
            rooms.remove(name)
            publish()
        }
    }

    private fun found(service: String, room: LanDiscoveredRoom) {
        rooms[service] = room
        publish()
    }

    private fun publish() { mutable.value = rooms.values.distinctBy { it.key }.sortedBy { it.name } }

    /** 找到名字之后先问端口和附带信息，再问地址 */
    internal class Lookup(private val discovery: LanDiscovery, private val service: String, val network: UInt) {
        private var query: Query? = null
        private var port = 0
        private var id = ""
        private var name = ""

        fun resolve(type: String, domain: String) = ask("resolve") { reference, context ->
            DNSServiceResolve(reference, 0u, network, service, type, domain, staticCFunction { _, _, _, error, _, host, port, length, record, context ->
                val query = context.query()
                if (query.check(error)) query.lookup!!.resolved(host!!.toKString(), port, record!!.readBytes(length.toInt()))
            }, context)
        }

        private fun resolved(host: String, networkPort: UShort, record: ByteArray) {
            val values = readTextRecord(record)
            val version = values["version"]
            id = values["room"].orEmpty()
            name = values["name"]?.take(MAX_NAME_LENGTH) ?: service
            port = (networkPort.toInt() and 0xff shl 8) or (networkPort.toInt() shr 8)
            NPLogger.i(TAG, "stage=room-found service=$service port=$port version=$version localVersion=$LAN_PROTOCOL_VERSION")
            if (version != LAN_PROTOCOL_VERSION.toString() || id.isEmpty() || id.length > MAX_ID_LENGTH) return close()
            ask("address") { reference, context ->
                DNSServiceGetAddrInfo(reference, 0u, network, kDNSServiceProtocol_IPv4, host, staticCFunction { _, flags, _, error, _, address, _, context ->
                    val query = context.query()
                    if (query.check(error) && flags and kDNSServiceFlagsAdd != 0u) query.lookup!!.located(numeric(address!!))
                }, context)
            }
        }

        private fun located(address: String) {
            close()
            discovery.found(service, LanDiscoveredRoom(id, name, address, port))
        }

        private fun ask(stage: String, start: (CPointer<CPointerVar<_DNSServiceRef_t>>, COpaquePointer) -> Int) {
            close()
            query = Query.start({ code -> NPLogger.w(TAG, "stage=$stage-failed service=$service code=$code"); close() }, lookup = this, start = start)
        }

        fun close() {
            query?.close()
            query = null
        }
    }
}

/** 向系统的 Bonjour 服务提的一个问题，关掉之后不会再有回答 */
internal class Query private constructor(private val failed: (Int) -> Unit, val owner: LanDiscovery?, val lookup: LanDiscovery.Lookup?) {
    private var reference: CPointer<_DNSServiceRef_t>? = null
    private val handle = StableRef.create(this)

    /** 出错时报一次并返回 false */
    fun check(code: Int): Boolean = (code == 0).also { if (!it) failed(code) }

    fun close() {
        val current = reference ?: return
        reference = null
        DNSServiceRefDeallocate(current)
        handle.dispose()
    }

    companion object {
        /** 当场就失败时返回空 */
        fun start(
            failed: (Int) -> Unit, owner: LanDiscovery? = null, lookup: LanDiscovery.Lookup? = null,
            start: (CPointer<CPointerVar<_DNSServiceRef_t>>, COpaquePointer) -> Int
        ): Query? = memScoped {
            val query = Query(failed, owner, lookup)
            val reference = alloc<CPointerVar<_DNSServiceRef_t>>()
            val code = start(reference.ptr, query.handle.asCPointer())
            if (code != 0) {
                query.handle.dispose()
                failed(code)
                return null
            }
            query.reference = reference.value
            DNSServiceSetDispatchQueue(reference.value, dispatch_get_main_queue())
            query
        }
    }
}

private fun COpaquePointer?.query(): Query = this!!.asStableRef<Query>().get()

private fun numeric(address: CPointer<sockaddr>): String = memScoped {
    val text = allocArray<ByteVar>(NI_MAXHOST)
    getnameinfo(address, address.pointed.sa_len.convert(), text, NI_MAXHOST.convert(), null, 0u, NI_NUMERICHOST)
    text.toKString()
}

/** 一串“长度 + 键=值”，每条最多 255 字节 */
internal fun textRecord(values: Map<String, String>): ByteArray = values.entries.fold(ByteArray(0)) { record, (key, value) ->
    val entry = "$key=$value".encodeToByteArray()
    require(entry.size <= 255) { "record is too long" }
    record + entry.size.toByte() + entry
}

internal fun readTextRecord(record: ByteArray): Map<String, String> = buildMap {
    var position = 0
    while (position < record.size) {
        val end = position + 1 + (record[position].toInt() and 0xff)
        if (end > record.size) return@buildMap
        val entry = record.decodeToString(position + 1, end)
        if ('=' in entry) put(entry.substringBefore('=').lowercase(), entry.substringAfter('='))
        position = end
    }
}
