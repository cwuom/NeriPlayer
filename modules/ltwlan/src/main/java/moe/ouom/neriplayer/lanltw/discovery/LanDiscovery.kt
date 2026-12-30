package moe.ouom.neriplayer.lanltw.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.ext.SdkExtensions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.data.model.lan.LAN_PROTOCOL_VERSION
import moe.ouom.neriplayer.data.model.lan.LanDiscoveredRoom

/**
 * NSD discovery lifetime is owned by the room UI; registration belongs to the host session.
 *
 * NSD calls back on its own thread while the UI starts and stops scans, so [lock] guards everything a scan touches.
 */
class LanDiscovery(context: Context) {
    private val manager = context.applicationContext.getSystemService(NsdManager::class.java)
    private val lock = Any()
    private val rooms = mutableMapOf<String, LanDiscoveredRoom>()
    /** Outlives a scan, see [showKnown]. */
    private val known = mutableMapOf<String, LanDiscoveredRoom>()
    /** Rooms this scan shows from [known] and has not looked up yet. */
    private val unconfirmed = mutableSetOf<String>()
    private val mutable = MutableStateFlow<List<LanDiscoveredRoom>>(emptyList())
    val nearby: StateFlow<List<LanDiscoveredRoom>> = mutable
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var generation = 0L
    private val found = mutableSetOf<String>()
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var lookup: Lookup? = null
    fun advertise(roomId: String, name: String, port: Int, onError: () -> Unit) {
        unregister()
        val info = NsdServiceInfo().apply { serviceName = "Neri-${roomId.take(8)}"; serviceType = TYPE; setPort(port); setAttribute("room", roomId); setAttribute("name", name); setAttribute("version", LAN_PROTOCOL_VERSION.toString()) }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = NPLogger.i(TAG, "stage=advertised service=${info.serviceName} port=$port")
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {
                NPLogger.w(TAG, "stage=advertise-failed code=$code port=$port")
                onError()
            }
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        }
        registration = listener
        runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .logFailure(TAG) { "stage=advertise-failed port=$port" }.onFailure { registration = null; onError() }
    }
    fun discover(onError: () -> Unit) {
        synchronized(lock) {
            if (discovery != null) return
            val listener = scanListener(++generation, onError)
            discovery = listener
            runCatching { manager.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
                .logFailure(TAG) { "stage=discovery-failed" }.onFailure { stop(); onError() }
        }
    }
    private fun scanListener(ticket: Long, onError: () -> Unit) = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) = NPLogger.d(TAG, "stage=discovery-started")
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, code: Int) {
            NPLogger.w(TAG, "stage=discovery-failed code=$code")
            // Reported under the lock: once stop() returns, no error of an earlier scan can still arrive
            ifCurrent(ticket) { stop(); onError() }
        }
        override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        override fun onServiceFound(info: NsdServiceInfo) {
            ifCurrent(ticket) { found.add(info.serviceName); showKnown(info.serviceName); pending.addLast(info); resolveNext() }
        }
        override fun onServiceLost(info: NsdServiceInfo) {
            ifCurrent(ticket) { forget(info.serviceName) }
        }
    }
    /** Holding the lock across check and action keeps a late callback from touching the scan that replaced its own. */
    private inline fun ifCurrent(ticket: Long, action: () -> Unit) = synchronized(lock) {
        if (generation == ticket) action()
    }
    private fun forget(service: String) {
        found.remove(service); hide(service)
        pending.removeAll { it.serviceName == service }
        if (lookup?.service == service) { withdrawLookup(); resolveNext() }
    }
    private fun hide(service: String) {
        rooms.remove(service); known.remove(service); unconfirmed.remove(service); publish()
    }
    /**
     * On older systems a lookup may never answer, see [withdrawLookup], its own or the one it waits for. A refresh
     * would then lose a room that was in the list, so it shows with the address it had until its lookup is done.
     */
    private fun showKnown(service: String) {
        if (service in rooms) return
        rooms[service] = known[service] ?: return
        unconfirmed.add(service)
        publish()
    }
    private fun resolveNext() {
        if (lookup != null) return
        val info = pending.removeFirstOrNull() ?: return
        val next = Lookup(info.serviceName, generation)
        lookup = next
        @Suppress("DEPRECATION")
        runCatching { manager.resolveService(info, next) }
            .logFailure(TAG) { "stage=resolve-failed service=${info.serviceName}" }.onFailure { resolved(next) }
    }
    /** Only the lookup that still holds the slot may free it; a withdrawn one can answer much later. */
    private fun resolved(done: Lookup) = synchronized(lock) {
        // The room did not answer, so the address it had before is no longer good either
        if (done.ticket == generation && done.service in unconfirmed) hide(done.service)
        if (lookup === done) { lookup = null; resolveNext() }
    }
    private inner class Lookup(val service: String, val ticket: Long) : NsdManager.ResolveListener {
        override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
            NPLogger.w(TAG, "stage=resolve-failed service=${info.serviceName} code=$code")
            resolved(this)
        }
        override fun onServiceResolved(info: NsdServiceInfo) {
            try { ifCurrent(ticket) { if (info.serviceName in found) addRoom(info) } } finally { resolved(this) }
        }
    }
    @Suppress("DEPRECATION")
    private fun addRoom(info: NsdServiceInfo) {
        val id = info.attributes["room"]?.toString(Charsets.UTF_8) ?: return
        val version = info.attributes["version"]?.toString(Charsets.UTF_8)
        val address = info.host?.hostAddress
        NPLogger.i(TAG, "stage=room-found service=${info.serviceName} address=$address:${info.port} version=$version localVersion=$LAN_PROTOCOL_VERSION")
        if (address == null) return
        if (version != LAN_PROTOCOL_VERSION.toString() || id.length > 64) return
        val name = info.attributes["name"]?.toString(Charsets.UTF_8)?.take(24) ?: info.serviceName
        val room = LanDiscoveredRoom(id, name, address, info.port)
        rooms[info.serviceName] = room; known[info.serviceName] = room; unconfirmed.remove(info.serviceName)
        publish()
    }
    private fun publish() { mutable.value = rooms.values.distinctBy { it.key }.sortedBy { it.name } }
    fun stop() = synchronized(lock) {
        generation++
        discovery?.let { runCatching { manager.stopServiceDiscovery(it) } }; discovery = null
        withdrawLookup()
        found.clear(); pending.clear(); rooms.clear(); unconfirmed.clear(); publish()
    }
    /**
     * A lookup for a room that has gone away may never answer, and it would keep every later room waiting.
     * Older systems cannot withdraw it and refuse a second one, so there the slot stays taken until it answers.
     */
    private fun withdrawLookup() {
        val active = lookup ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= WITHDRAW_EXTENSION) {
            runCatching { manager.stopServiceResolution(active) }
            lookup = null
        }
    }
    fun unregister() { registration?.let { runCatching { manager.unregisterService(it) } }; registration = null }
    companion object {
        private const val TAG = "LAN-Discovery"
        private const val TYPE = "_neriplayer._tcp."
        /** Android 13 gained stopServiceResolution through a system update with this extension version. */
        private const val WITHDRAW_EXTENSION = 7
    }
}
