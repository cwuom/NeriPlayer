package moe.ouom.neriplayer.mod.sound

import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainReason
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainStatus
import moe.ouom.neriplayer.data.model.playback.chain.AudioNodeKind
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.authoring.script.ScriptCompletionTest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** `neri.audio` 从脚本一直走到交给播放器的那条链，用真的脚本引擎 */
class ModSoundScriptTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val manager get() = harness.manager
    private val nodes get() = manager.sound.plan.value.chain?.nodes.orEmpty()

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun install(body: String, vararg tags: String) =
        harness.install(neri(body, "permission audio.effects", "permission ui.menu", *tags))

    private fun menu(onClick: String) = "neri.menu({ id: 'go', title: 'Go', onClick: async () => { $onClick } })\n"

    private suspend fun click() = manager.runMenuItem(ID, "go", harness.services.song)

    @Test
    fun aDeclaredChainReachesThePlayerAndOutlivesTheScript() = runBlocking {
        install(
            """
            neri.audio.chain([
              { type: 'lowshelf', id: 'bass', frequency: 90, gain: '3' },
              { type: 'channels', mode: 'mono', mix: 0.5 },
              { type: 'delay', pingpong: true, enabled: false },
            ])
            """.trimIndent()
        )
        harness.waitFor("the chain") { nodes.size == 3 }
        assertEquals(listOf("bass", "channels2", "delay3"), nodes.map { it.id })
        assertEquals(listOf(90f, 0.707f, 3f), nodes[0].values)
        assertEquals(listOf(0.5f, 0.5f, 0.5f, 0.5f) to 0.5f, nodes[1].values to nodes[1].mix)
        assertEquals(listOf(250f, 0.3f, 8_000f, 1f) to false, nodes[2].values to nodes[2].enabled)

        val index = folder.root.resolve("index.json")
        harness.waitFor("the index on disk") { index.exists() && "lowshelf" in index.readText() }
        val connections = harness.connector.connections.get()
        val next = harness.create()
        harness.waitFor("the chain after a restart") { next.sound.plan.value.chain?.nodes?.size == 3 }
        assertEquals("no script was started for it", connections, harness.connector.connections.get())
        manager.setGranted(ID, ModPermission.AudioEffects, false)
        harness.waitFor("the chain to go") { nodes.isEmpty() }
    }

    @Test
    fun changesAreHeardAtOnceAndEndWithTheNextDeclaration() = runBlocking {
        install(
            "neri.audio.chain([{ type: 'reverb', id: 'room' }, { type: 'gain', gain: -3 }])\n" +
                menu("await Promise.all([neri.audio.set('room', { decay: 4 }), neri.audio.set('room', { mix: 0.5 }), neri.audio.set('gain2', { gain: 0 })])") +
                "neri.on('settings.changed', () => neri.audio.chain({ type: 'reverb', id: 'room', decay: 1 }))\n",
            """setting {"key":"a","type":"switch","title":"A"}"""
        )
        harness.waitFor("the chain") { nodes.size == 2 }
        click()
        harness.waitFor("the new numbers") { nodes.size == 2 && listOf(nodes[0].values[0], nodes[0].mix, nodes[1].values[0]) == listOf(4f, 0.5f, 0f) }
        assertEquals("only the live sound changed", mapOf("room" to emptyMap(), "gain2" to mapOf("gain" to -3f)),
            manager.find(ID)?.contributions?.audio?.associate { it.id to it.values })
        manager.setSetting(ID, "a", JsonPrimitive(true))
        harness.waitFor("the new declaration") { nodes.singleOrNull()?.let { it.values[0] == 1f && it.mix == 0.25f } == true }
    }

    @Test
    fun theStateTellsTheScriptWhy() = runBlocking {
        install(
            "neri.audio.chain([{ type: 'gain', gain: 90 }])\n" + menu(
                "const { active, reason, cpu, nodes, notes } = await neri.audio.state(); neri.audio.clear(); return [active, reason, cpu, nodes[0].gain, notes.length]"
            )
        )
        harness.waitFor("the chain") { nodes.size == 1 }
        assertEquals("""[true,null,0.5,12,1]""", click().toString())
        harness.waitFor("the end of the chain") { nodes.isEmpty() }
        harness.services.sound = AudioChainStatus(AudioChainReason.USB)
        install("neri.audio.chain([{ type: 'gain' }])\n" + menu("return (await neri.audio.state()).reason"))
        harness.waitFor("the chain") { nodes.size == 1 }
        assertEquals("\"usb\"", click().toString())
        manager.setGranted(ID, ModPermission.AudioEffects, false)
        assertEquals("\"permission\"", click().toString())
    }

    @Test
    fun withoutThePermissionNothingHappensAndChangesFail() = runBlocking {
        harness.install(
            neri("neri.audio.chain([{ type: 'gain', id: 'a' }])\n" + menu("await neri.audio.set('a', { gain: 1 })"), "permission audio.effects", "permission ui.menu"),
            setOf(ModPermission.Menu)
        )
        val error = assertThrows(IOException::class.java) { runBlocking { click() } }
        assertTrue(error.message.orEmpty(), "audio.effects" in error.message.orEmpty())
        assertTrue(nodes.isEmpty())
        assertEquals("the declaration itself is quiet", "", harness.log(ID).lines().filter { "gain" in it }.joinToString())
    }

    @Test
    fun mistakesAreExplained() = runBlocking {
        val wrong = mapOf(
            "neri.audio.chain([{ type: 'echo' }])" to "unknown audio node: echo, use gain, peak",
            "neri.audio.chain([{ type: 'toString' }])" to "unknown audio node: toString",
            "neri.audio.chain([{ type: 'reverb', time: 3 }])" to "reverb1: unknown parameter time, reverb takes decay, size, damping, predelay, width, mix, enabled",
            "neri.audio.chain([{ type: 'gain', gain: 'loud' }])" to "gain1: gain must be a number",
            "neri.audio.chain([{ type: 'gain', gain: true }])" to "gain1: gain must be a number",
            "neri.audio.chain([{ type: 'gain', gain: 1e39 }])" to "gain1: gain must be a number",
            "neri.audio.chain([{ type: 'channels', mode: 'upside' }])" to "unknown mode upside, use mono, swap, left, right, side",
            "neri.audio.chain([{ type: 'gain', mode: 'mono' }])" to "gain1: unknown mode mono",
            "neri.audio.chain([{ type: 'gain', id: 'a' }, { type: 'pan', id: 'a' }])" to "audio node ids must be different",
            "neri.audio.chain(Array(17).fill({ type: 'gain' }))" to "at most 16 nodes",
            "neri.audio.chain(Array(3).fill({ type: 'reverb' }))" to "at most 2 reverbs",
            "neri.audio.set('a', { gain: 1 })" to "there is no audio node a, the chain has nothing"
        )
        install(menu("return [${wrong.keys.joinToString(",") { "() => $it" }}].map((run) => { try { run(); return 'no error' } catch (error) { return error.message } })"))
        val messages = (click() as JsonArray).map { (it as JsonPrimitive).content }
        wrong.values.zip(messages).forEach { (wanted, message) -> assertTrue("$message\nshould say: $wanted", wanted in message) }
        assertTrue(nodes.isEmpty())
    }

    @Test
    fun theScriptKnowsTheSameNodesAsTheApp() = runBlocking {
        val kinds = AudioNodeKind.entries
        // 每种都把参数写成最小值，脚本不认识的名字会直接报错
        val written = kinds.map { kind -> "{ type: '${kind.id}', ${kind.params.joinToString { "${it.name}: ${it.min}" }} }" }
        install(menu("return [${written.joinToString(",") { "() => neri.audio.chain([$it])" }}].map((run) => { try { run(); return '' } catch (error) { return error.message } })"))
        assertEquals(kinds.map { "" }, (click() as JsonArray).map { (it as JsonPrimitive).content })
        val refused = kinds.map { "() => neri.audio.chain([{ type: '${it.id}', nothing: 1 }])" }
        install(menu("return [${refused.joinToString(",")}].map((run) => { try { run(); return '' } catch (error) { return error.message } })"))
        val takes = (click() as JsonArray).map { (it as JsonPrimitive).content.substringAfter("takes ") }
        assertEquals(kinds.map { kind -> (kind.params.map { it.name } + listOf("mix", "enabled")).joinToString() }, takes)

        val api = ScriptCompletionTest.api
        assertEquals("the completion lists the same kinds", kinds.map { it.id }, api.words("#audioNodes").map { it.name })
        val members = checkNotNull(api.shape("AudioNode")).members.map { it.name }.toSet()
        assertEquals("and the same parameters", kinds.flatMap { kind -> kind.params.map { it.name } }.toSet() + setOf("type", "id", "mode", "mix", "enabled"), members)
        val reasons = checkNotNull(api.shape("AudioState")).members.first { it.name == "reason" }.values
        assertEquals(setOf("permission", "full") + AudioChainReason.entries.map { it.id }, reasons.toSet())
    }

    @Test
    fun aTrialChecksTheChainWithoutTouchingThePlayer() = runBlocking {
        val mod = install("neri.audio.chain([{ type: 'peak', frequency: 1000, q: 1, gain: 6 }])")
        harness.waitFor("the chain") { nodes.size == 1 }
        val trials = ModTrials(manager)
        val trial = trials.of(mod).single()
        assertEquals("audio.chain", trial.key)
        val before = manager.sound.plan.value
        val result = trials.run(ID, trial, "", null)
        assertNull(result.error)
        val response = (result.value as JsonObject).getValue("response") as JsonObject
        assertEquals("6.0", response.getValue("1000 Hz").toString())
        assertTrue(before === manager.sound.plan.value)
    }
}
