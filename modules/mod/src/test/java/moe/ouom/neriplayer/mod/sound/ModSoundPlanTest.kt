package moe.ouom.neriplayer.mod.sound

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainReason
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainStatus
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSoundNode
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModGroup
import moe.ouom.neriplayer.mod.store.ModHalt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 从索引里的声明到交给播放器的一整条链，不需要脚本引擎 */
class ModSoundPlanTest {
    private val mods = MutableStateFlow(emptyList<InstalledMod>())
    private val job = Job()
    private var output = AudioChainStatus(null, cpuPercent = 0.4f, reductionDb = 2f, heard = setOf("a", "d"))

    // 不换线程，改完马上就能看到结果
    private val sound = ModSound(mods, CoroutineScope(job + Dispatchers.Unconfined)) { output }
    private val chain get() = sound.plan.value.chain?.nodes?.map { it.id }

    @After
    fun tearDown() = job.cancel()

    private fun node(id: String, type: String = "gain", vararg values: Pair<String, Float>) = ModSoundNode(id, type, values.toMap())

    private fun mod(id: String, vararg nodes: ModSoundNode, at: Long = 0L) = InstalledMod(
        ModManifest(id, ModKind.Neri, id, permissions = listOf("audio.effects")), sha256 = "", enabled = true,
        grants = setOf("audio.effects"), contributions = ModContributions(audio = nodes.toList()), activatedAt = at
    )

    private fun many(count: Int, type: String = "gain") = Array(count) { node("n$it", type) }

    @Test
    fun theModTurnedOnFirstComesFirst() {
        mods.value = listOf(mod("later", node("b"), at = 2), mod("first", node("a1"), node("a2"), at = 1))
        assertEquals(listOf("a1", "a2", "b"), chain)
        mods.value = mods.value.map { if (it.id == "first") it.copy(activatedAt = 3) else it }
        assertEquals(listOf("b", "a1", "a2"), chain)
    }

    @Test
    fun nothingIsLeftOnceTheModOrThePermissionIsOff() {
        val mod = mod("a", node("a"))
        mods.value = listOf(mod)
        assertEquals(listOf("a"), chain)
        for (off in listOf(mod.copy(enabled = false), mod.copy(grants = emptySet()), mod("a"))) {
            mods.value = listOf(off)
            assertNull(chain)
            mods.value = listOf(mod)
            assertEquals(listOf("a"), chain)
        }
        mods.value = emptyList()
        assertNull(chain)
    }

    @Test
    fun aModThatDoesNotFitIsLeftOutAsAWhole() {
        mods.value = listOf(mod("a", *many(16), at = 1), mod("b", *many(10), at = 2), mod("c", *many(7), at = 3), mod("d", *many(6), at = 4))
        assertEquals("a, b and d fit, c would be the 33rd node", 32, chain?.size)
        assertEquals(setOf("c"), sound.plan.value.left)
        assertEquals("full", sound.status("c").reason)
        assertNull(sound.status("d").reason)
    }

    @Test
    fun aSnapshotThatGoesPastTheLimitsOfOneModIsNotUsed() {
        for (nodes in listOf(many(17), many(3, "reverb"))) {
            mods.value = listOf(mod("a", *nodes))
            assertNull(chain)
            assertEquals("full", sound.status("a").reason)
        }
        mods.value = listOf(mod("a", node("x", "from.the.future"), node("y")))
        assertEquals("unknown kinds are skipped", listOf("y"), chain)
    }

    @Test
    fun liveChangesAreAppliedInTheOrderTheyWereMade() {
        mods.value = listOf(mod("a", node("bass", "lowshelf", "gain" to 3f), node("room", "reverb")))
        fun gain() = checkNotNull(sound.plan.value.chain).nodes.first().values[2]
        val declared = sound.plan.value
        fun tune(at: Long, nodes: Map<String, Map<String, Float>>, run: Long = 1L) = sound.tune(mods.value.single(), run, at, nodes)
        tune(3L, mapOf("bass" to mapOf("gain" to 6f), "nothing" to mapOf("gain" to 1f)))
        assertEquals(6f, gain())
        assertTrue("only the numbers changed", checkNotNull(declared.chain).sameShape(checkNotNull(sound.plan.value.chain)))
        tune(2L, mapOf("bass" to mapOf("gain" to 1f)))
        assertEquals("a late request is dropped", 6f, gain())
        val tuned = sound.plan.value
        tune(4L, mapOf("bass" to mapOf("gain" to 6f), "nothing" to mapOf("gain" to 1f)))
        assertSame("the same numbers do not make a new plan", tuned, sound.plan.value)
        tune(5L, emptyMap())
        assertEquals("back to the declaration", 3f, gain())
        tune(50L, mapOf("bass" to mapOf("gain" to 2f)))
        tune(1L, mapOf("bass" to mapOf("gain" to 4f)), run = 2L)
        assertEquals("the script started again and counts from the beginning", 4f, gain())
    }

    @Test
    fun liveChangesEndWithThePermissionAndWithTheMod() {
        val mod = mod("a", node("bass", "lowshelf", "gain" to 3f), at = 1)
        fun gain() = checkNotNull(sound.plan.value.chain).nodes.single().values[2]
        for (off in listOf(mod.copy(grants = emptySet()), mod.copy(enabled = false))) {
            mods.value = listOf(mod)
            sound.tune(mod, 1L, 1L, mapOf("bass" to mapOf("gain" to 6f)))
            assertEquals(6f, gain())
            mods.value = listOf(off)
            assertNull(chain)
            sound.tune(mod, 1L, 2L, mapOf("bass" to mapOf("gain" to 9f)))
            mods.value = listOf(mod)
            assertEquals("only the declaration is left, also after a late request", 3f, gain())
        }
        sound.tune(mod, 1L, 9L, mapOf("bass" to mapOf("gain" to 6f)))
        mods.value = listOf(mod.copy(activatedAt = 2))
        assertEquals("turned off and on faster than anybody looked", 3f, gain())
        assertEquals(JsonPrimitive(3f), ((sound.describe("a")["nodes"] as JsonArray).single() as JsonObject)["gain"])
    }

    @Test
    fun oneModWorkingDoesNotMeanThatAnotherIs() {
        mods.value = listOf(mod("a", node("a"), at = 1), mod("b", node("b"), at = 2))
        assertNull(sound.status("a").reason)
        assertEquals("starting", sound.status("b").reason)
        assertEquals(JsonPrimitive(false), sound.describe("b")["active"])
        output = output.copy(left = setOf("b"))
        assertEquals("there is not enough memory for both", "full", sound.status("b").reason)
        output = output.copy(heard = setOf("a", "b"), left = emptySet())
        assertNull(sound.status("b").reason)
    }

    @Test
    fun saysWhyNothingIsHeard() {
        assertEquals("none", sound.status("a").reason)
        mods.value = listOf(mod("a"))
        assertEquals("none", sound.status("a").reason)
        mods.value = listOf(mod("a", node("a")).copy(grants = emptySet()))
        assertEquals("permission", sound.status("a").reason)
        mods.value = listOf(mod("a", node("a")))
        assertEquals(ModSoundStatus(null, 0.4f, 2f), sound.status("a"))
        for (reason in AudioChainReason.entries) {
            output = AudioChainStatus(reason)
            assertEquals(reason.id, sound.status("a").reason)
        }
    }

    @Test
    fun aStoppedModDoesNotPassOffTheSoundOfAnotherAsItsOwn() {
        val stopped = mod("b", node("b"), at = 2)
        for (off in listOf(stopped.copy(enabled = false), stopped.copy(halt = ModHalt.Faulty), stopped.copy(group = ModGroup(running = false, grants = stopped.grants)))) {
            mods.value = listOf(mod("a", node("a"), at = 1), off)
            assertEquals(listOf("a"), chain)
            assertEquals(ModSoundStatus(null, 0.4f, 2f), sound.status("a"))
            assertEquals(ModSoundStatus("none"), sound.status("b"))
            assertEquals(JsonPrimitive(false), sound.describe("b")["active"])
        }
    }

    @Test
    fun describesTheNumbersReallyInUse() {
        mods.value = listOf(mod("a", node("bass", "lowshelf", "frequency" to 100f, "gain" to 40f), node("x", "later"), node("room", "reverb", "mix" to 0.5f)))
        val told = sound.describe("a", response = true)
        assertEquals(JsonPrimitive(true), told["active"])
        val nodes = Json.parseToJsonElement(told["nodes"].toString()).toString()
        assertTrue(nodes, """{"id":"bass","type":"lowshelf","enabled":true,"mix":1.0,"frequency":100.0,"q":0.707,"gain":18.0}""" in nodes)
        assertTrue(nodes, """"id":"room","type":"reverb","enabled":true,"mix":0.5""" in nodes)
        assertEquals("""["bass: gain 40.0 is out of range, 18.0 is used","x: unknown type later"]""", told["notes"].toString())
        val response = told["response"] as JsonObject
        assertEquals(listOf("32 Hz", "63 Hz", "125 Hz", "250 Hz", "500 Hz", "1000 Hz", "2000 Hz", "4000 Hz", "8000 Hz", "16000 Hz"), response.keys.toList())
        assertTrue(response.toString(), response.getValue("32 Hz").toString().toFloat() in 17f..18f)
        assertEquals("0.0", response.getValue("16000 Hz").toString().removePrefix("-"))
        assertFalse("response" in sound.describe("a"))
        mods.value = listOf(mod("a", node("room", "reverb")))
        assertFalse("a reverb has no fixed curve", "response" in sound.describe("a", response = true))
        assertEquals("[]", sound.describe("nobody")["nodes"].toString())
    }

    @Test
    fun requestsFromTheSandboxAreChecked() = runBlocking {
        val mod = mod("a", node("bass", "lowshelf"))
        mods.value = listOf(mod)
        val operations = SoundOperations { sound }.all
        val set = operations.getValue("audio.set")
        assertEquals(ModPermission.AudioEffects, set.permission)
        assertNull("asking is always allowed", operations.getValue("audio.state").permission)
        suspend fun send(text: String) = set.run(mod, Json.parseToJsonElement(text))
        send("""{"run":1,"at":1,"nodes":{"bass":{"gain":5,"q":"text","mix":null},"room":7}}""")
        assertEquals(5f, checkNotNull(sound.plan.value.chain).nodes.single().values[2])
        for (bad in listOf("null", "[]", """{"run":1,"at":2}""", """{"at":2,"nodes":{}}""", """{"run":1,"nodes":{}}""", """{"run":1,"at":2,"nodes":{${(0..16).joinToString(",") { "\"$it\":{}" }}}}""")) {
            assertThrows(bad, IOException::class.java) { runBlocking { send(bad) } }
        }
        assertEquals(sound.describe("a"), operations.getValue("audio.state").run(mod, JsonObject(emptyMap())))
    }
}
