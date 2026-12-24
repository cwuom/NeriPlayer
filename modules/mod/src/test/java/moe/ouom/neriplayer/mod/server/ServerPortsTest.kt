package moe.ouom.neriplayer.mod.server

import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.MemoryVault
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModServerSpec
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Before
import org.junit.Test

/** 不用系统随手分配的那一段，不然刚找到就可能被别的程序的连接占走 */
internal fun freePort(): Int = generateSequence { Random.nextInt(20_000, 32_000) }
    .first { port -> runCatching { ServerSocket(port).close() }.isSuccess }

/** 不经过脚本引擎，只看端口什么时候开、开给谁、什么样的连接进不来 */
class ServerPortsTest {
    private val ports = object : ModPorts {
        var taken = emptySet<Int>()
        var lan = true
        override suspend fun reserved() = taken
        override suspend fun lanAddress() = "192.168.1.5".takeIf { lan }
        override fun isLan(local: InetAddress) = lan
    }
    private val scope = CoroutineScope(Dispatchers.IO)
    private val mods = MutableStateFlow(emptyList<InstalledMod>())
    private val log = CopyOnWriteArrayList<String>()
    private val vault = MemoryVault()

    @Volatile
    private var answer: suspend (JsonObject) -> JsonElement = { buildJsonObject { put("body", "hello") } }
    private val servers = ModServers(vault, ports, { _, _, message -> log += message }, ServerLimits(400, 300, 400)) { _, request -> answer(request) }
    private val port = freePort()

    @Before
    fun follow() {
        scope.launch { servers.follow(mods) }
    }

    @After
    fun close() = runBlocking {
        show()
        scope.cancel()
    }

    private fun mod(id: String, spec: ModServerSpec, vararg grants: String = arrayOf("server")) = InstalledMod(
        manifest = ModManifest(id = id, name = id, version = "1", kind = ModKind.Neri, permissions = listOf("server", "server.lan")),
        sha256 = "", enabled = true, grants = grants.toSet(), contributions = ModContributions(server = spec)
    )

    private suspend fun show(vararg all: InstalledMod) {
        mods.value = all.toList()
        withTimeout(10_000) { servers.states.first { states -> states.mapValues { it.value.spec } == all.associate { it.id to it.contributions.server } } }
    }

    private fun send(text: String, host: String = "127.0.0.1", hold: Boolean = false): String = Socket(host, port).use { socket ->
        socket.soTimeout = 5_000
        try {
            socket.getOutputStream().write(text.toByteArray())
            if (!hold) socket.shutdownOutput()
            socket.getInputStream().readBytes().decodeToString()
        } catch (_: SocketException) {
            "closed"
        }
    }

    private fun get(host: String = "127.0.0.1", more: String = "") = send("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\n$more\r\n", host)
    private fun status(answer: String) = answer.split(' ').getOrNull(1)
    private fun isOpen() = try { Socket("127.0.0.1", port).close().let { true } } catch (_: java.net.ConnectException) { false }

    @Test
    fun aPortOpensOnThisDeviceOnly() = runBlocking {
        show(mod("a", ModServerSpec(port, open = true)))
        val answer = get()
        assertEquals("200", status(answer))
        assertTrue(answer, "Cache-Control: no-store" in answer && "connection: close" in answer && answer.endsWith("hello"))
        assertEquals("http://127.0.0.1:$port/", servers.address("a")?.local)
        assertNull(servers.address("a")?.lan)
        assertEquals(listOf("port $port is open on this device only, without a key"), log.toList())
        lanAddress()?.let { address ->
            val refused = runCatching { Socket(address, port).close() }
            assertTrue("other devices cannot even connect", refused.exceptionOrNull() is java.net.ConnectException)
        }
        Unit
    }

    @Test
    fun theLocalNetworkNeedsItsOwnPermission() = runBlocking {
        val spec = ModServerSpec(port, lan = true)
        show(mod("a", spec))
        assertEquals(false, servers.states.value.getValue("a").lan)
        assertNull(servers.address("a")?.lan)
        assertTrue(log.toString(), "server.lan is not granted" in log.single())
        mods.value = listOf(mod("a", spec, "server", "server.lan"))
        withTimeout(5_000) { servers.states.first { it["a"]?.lan == true } }
        assertEquals("http://192.168.1.5:$port/?key=${vault.sessions["a/server"]}", servers.address("a")?.lan)
        ports.lan = false
        assertNull("not connected to any network", servers.address("a")?.lan)
    }

    @Test
    fun onlyTheLocalNetworkGetsIn() = runBlocking {
        val address = lanAddress()
        assumeNotNull(address)
        show(mod("a", ModServerSpec(port, lan = true, open = true), "server", "server.lan"))
        assertEquals("200", status(get(checkNotNull(address))))
        ports.lan = false
        assertNull("the address belongs to mobile data or a VPN", status(get(address).takeIf { it != "closed" }.orEmpty()))
        assertEquals("this device always gets in", "200", status(get()))
    }

    @Test
    fun aPortClosesWithItsModAndItsPermission() = runBlocking {
        val spec = ModServerSpec(port)
        show(mod("a", spec))
        assertTrue(isOpen())
        for (gone in listOf(mod("a", spec).copy(enabled = false), mod("a", spec, "server.lan"), mod("a", spec).copy(contributions = ModContributions()))) {
            mods.value = listOf(gone)
            withTimeout(5_000) { servers.states.first { it.isEmpty() } }
            assertEquals(false, isOpen())
            assertNull(servers.address("a"))
            show(mod("a", spec))
            assertTrue(isOpen())
        }
    }

    @Test
    fun anUnusablePortSaysWhy() = runBlocking {
        fun problem() = servers.states.value.getValue("a").problem
        show(mod("a", ModServerSpec(80)))
        assertEquals(ModServerProblem.Invalid, problem())
        ports.taken = setOf(port)
        show(mod("a", ModServerSpec(port)))
        assertEquals(ModServerProblem.Reserved, problem())
        ports.taken = emptySet()
        ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).use {
            servers.retry()
            assertEquals(ModServerProblem.InUse, problem())
            assertNull(servers.address("a"))
        }
        servers.retry()
        assertNull(problem())
        show(mod("a", ModServerSpec(port)), mod("b", ModServerSpec(port, lan = true), "server", "server.lan"))
        assertEquals(ModServerProblem.InUse, servers.states.value.getValue("b").problem)
        show(mod("b", ModServerSpec(port)))
        assertNull("the port was given up", servers.states.value.getValue("b").problem)
    }

    @Test
    fun withoutAPlaceForTheKeyThePortStaysClosed() = runBlocking {
        vault.full = true
        show(mod("a", ModServerSpec(port)))
        assertEquals(ModServerProblem.Failed, servers.states.value.getValue("a").problem)
        assertEquals(false, isOpen())
    }

    @Test
    fun addingARouteDoesNotCloseThePort() = runBlocking {
        show(mod("a", ModServerSpec(port, open = true)))
        show(mod("a", ModServerSpec(port, open = true, routes = listOf("GET /"))))
        assertEquals("still the first opening", 1, log.size)
        assertEquals("200", status(get()))
    }

    @Test
    fun tooMuchAndTooSlowAreRefused() = runBlocking {
        show(mod("a", ModServerSpec(port, open = true)))
        val head = "POST / HTTP/1.1\r\nHost: 127.0.0.1\r\n"
        assertEquals("413", status(send("${head}Content-Length: 3000000\r\n\r\n")))
        assertEquals("411", status(send("${head}Transfer-Encoding: chunked\r\n\r\n0\r\n\r\n")))
        assertEquals("400", status(send("${head}Content-Length: many\r\n\r\n")))
        assertEquals("400", status(send("${head}Content-Length: -1\r\n\r\n")))
        assertEquals("405", status(send("TRACE / HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")))
        val started = System.nanoTime()
        assertNotEquals("200", status(send("${head}Content-Length: 5\r\n\r\nab", hold = true)))
        assertTrue("a slow client is let go", (System.nanoTime() - started) / 1_000_000 < 3_000)
        assertEquals("200", status(get()))
    }

    @Test
    fun aHandlerThatTakesTooLongIsGivenUp() = runBlocking {
        show(mod("a", ModServerSpec(port, open = true)))
        answer = { awaitCancellation() }
        assertEquals("504", status(get()))
        answer = { throw java.io.IOException("mod is not running") }
        assertEquals("503", status(get()))
        answer = { JsonNull }
        val refused = get()
        assertEquals("500", status(refused))
        assertTrue("the reason stays in the log", "returned no answer" !in refused && log.last() == "GET / failed: the handler returned no answer")
    }

    @Test
    fun portsThatTheSystemTookAwayAreOpenedAgain() = runBlocking {
        show(mod("a", ModServerSpec(port, open = true)))
        servers.reopen()
        assertEquals("200", status(get()))
        assertNull(servers.states.value.getValue("a").problem)
        assertEquals("it was really opened a second time", 2, log.count { "is open" in it })
    }

    @Test
    fun aRequestFromBeforeTheKeyWasRenewedCannotKeepListening() = runBlocking {
        show(mod("a", ModServerSpec(port)))
        fun first(key: String?) = Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().write("GET /?key=$key HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
            status(socket.getInputStream().bufferedReader().readLine())
        }
        val stream = buildJsonObject { put("stream", "news") }
        // 脚本还在想的时候用户换了密钥
        answer = { stream.also { servers.renewKey("a") } }
        assertEquals("401", first(vault.sessions["a/server"]))
        answer = { stream }
        assertEquals("200", first(vault.sessions["a/server"]))
    }

    /** 这台机器自己的局域网地址。有的虚拟网卡有地址却连不上，先试一下。VPN 会替任何地址接通连接，不能用来试 */
    private fun lanAddress(): String? = ServerSocket(0).use { probe ->
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
            .flatMap { it.inetAddresses.toList() }.filter { it.isSiteLocalAddress && it.address.size == 4 }
            .firstOrNull { address -> runCatching { Socket(address, probe.localPort).close() }.isSuccess }?.hostAddress
    }
}
