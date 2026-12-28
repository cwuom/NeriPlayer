package moe.ouom.neriplayer.mod

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.sandbox.IsolateBoot
import moe.ouom.neriplayer.mod.sandbox.IsolateOutbox
import moe.ouom.neriplayer.mod.sandbox.Sandbox
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModManagerSyntaxTest {
    @get:Rule
    val folder = TemporaryFolder()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun syntaxCheckSendsTheWholePackageOnceOffTheCallerThread() = runTest {
        val caller = ThreadLocal<Boolean>().apply { set(true) }
        val starts = mutableListOf<Pair<Boolean?, IsolateBoot>>()
        val sandbox = object : Sandbox {
            override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) {
                starts += caller.get() to boot
                inbox.message("checked", null)
            }

            override fun deliver(modId: String, type: String, payload: String?) = error("unexpected message")
            override fun stop(modId: String) = Unit
            override fun close() = Unit
        }
        val manager = ModManager(
            ModEnvironment(
                directory = folder.root, scope = backgroundScope, httpClient = OkHttpClient(),
                services = FakeServices().all, vault = MemoryVault(), appVersion = "test", language = { "zh" },
                readRuntimeScript = { error("syntax checks need no runtime") }, bundle = ModTestHarness.NoBundle,
                connector = { sandbox }, now = { 0L }
            )
        )
        val json = "{}".padEnd(128 * 1024)
        val files = (1..8).associate { "data/$it.json" to json }
        val code = ModPackage.of((files + (PackPaths.ENTRY to "const a = 1")).mapValues { it.value.toByteArray() })

        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            assertNull(withContext(Dispatchers.Main) { manager.checkSyntax(code) })
        } finally {
            Dispatchers.resetMain()
        }
        val (onCallerThread, boot) = starts.single()
        assertEquals(true, caller.get())
        assertNull(onCallerThread)
        assertEquals(files, boot.files)
    }
}
