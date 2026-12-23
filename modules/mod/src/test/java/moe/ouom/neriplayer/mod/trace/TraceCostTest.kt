package moe.ouom.neriplayer.mod.trace

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModStore
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 记一笔要多久、记满了占多少。上限放得很宽，只拦住明显变慢的改动，确切的数字看输出 */
class TraceCostTest {
    @get:Rule
    val folder = TemporaryFolder()
    private var clock = 1_000_000L

    private fun installed(): InstalledMod {
        HostEngine.require()
        val harness = ModTestHarness(folder.newFolder("mods"))
        try {
            return runBlocking {
                val preview = harness.manager.inspect(ModTestHarness.neri("neri.menu({ id: 'go', title: 'Go', onClick: () => 1 })", "permission ui.menu"))
                harness.manager.install(preview, preview.manifest.requestedPermissions)
            }
        } finally {
            harness.close()
        }
    }

    private fun traces(mod: InstalledMod) = ModTraces(
        TraceFile(ModStore(File(folder.root, "store"))) { false }, CoroutineScope(Dispatchers.Default), { mod }, { null }, { clock }
    )

    /** 五轮里最快的一轮，前面几轮用来热身 */
    private inline fun nanosPerRun(run: (Int) -> Unit): Double = (1..ROUNDS).minOf {
        val began = System.nanoTime()
        repeat(RUNS, run)
        (System.nanoTime() - began).toDouble() / RUNS
    }

    @Test
    fun recordingIsCheap() = runBlocking {
        val traces = traces(installed())
        val word: JsonElement = buildJsonObject { put("text", "word"); put("line", 3); putJsonObject("song") { put("title", "晴天") } }
        val fetch: JsonElement = buildJsonObject { put("url", "https://api.example.com/v1/search?q=1"); put("method", "GET") }
        val hosts = List(500) { index -> buildJsonObject { put("url", "https://host$index.example.com/") } as JsonElement }
        val cause = TraceCause("menu.go", trial = false)
        val answer: suspend () -> JsonElement = { JsonNull }

        val off = nanosPerRun { answer() }
        val event = nanosPerRun { clock += 200; traces.event("a", "lyrics.word", word) }
        val repeated = nanosPerRun { traces.request("a", "http.fetch", ModPermission.Network, fetch, cause) { answer() } }
        val fresh = nanosPerRun { clock += 100; traces.request("b", "http.fetch", ModPermission.Network, hosts[it % hosts.size], cause) { answer() } }
        println("trace cost per call: off %.0f ns, counted event %.0f ns, repeated request %.0f ns, new entry in a full list %.0f ns".format(off, event, repeated, fresh))
        assertTrue("$event $repeated $fresh", maxOf(event, repeated, fresh) < MAX_NANOS)
    }

    @Test
    fun aFullListStaysSmall() = runBlocking {
        val traces = traces(installed())
        val songs = List(400) { index -> buildJsonObject { putJsonObject("song") { put("title", "一首名字不算短的歌 $index") } } }
        val before = used()
        repeat(MODS) { mod ->
            songs.forEachIndexed { index, song ->
                clock += 1_000
                // 一半进最近的列表，一半进留得久的列表
                val write = index % 2 == 0
                val name = if (write) "library.setFavorite" else "library.isFavorite"
                traces.request("mod$mod", name, if (write) ModPermission.LibraryWrite else ModPermission.LibraryRead, JsonObject(song), null) { JsonNull }
            }
        }
        val bytes = (used() - before) / MODS
        println("trace memory per mod with full lists: $bytes bytes; before the first entry: 0 bytes")
        assertTrue("$bytes bytes", bytes < MAX_BYTES)
        assertTrue(traces.holds("mod0"))
    }

    private fun used(): Long {
        repeat(4) {
            System.gc()
            Thread.sleep(60)
        }
        return Runtime.getRuntime().run { totalMemory() - freeMemory() }
    }

    private companion object {
        const val ROUNDS = 6
        const val RUNS = 50_000
        const val MODS = 100
        const val MAX_NANOS = 100_000.0
        const val MAX_BYTES = 150_000L
    }
}
