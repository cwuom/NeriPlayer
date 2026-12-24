package moe.ouom.neriplayer.mod.live

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModLiveSpec
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 一直有声音，每帧之间隔着请求的时间 */
internal class SteadySound : ModLive {
    val listening = mutableListOf<ModLiveSpec>()

    @Volatile
    var state = ModLiveState.Live

    override fun state(background: Boolean) = state

    override suspend fun listen(spec: ModLiveSpec, onFrame: suspend (ModLiveFrame) -> Unit) {
        synchronized(listening) { listening += spec }
        try {
            var index = 0
            while (true) {
                onFrame(LiveSamples.frame(index++, spec))
                delay(1_000L / spec.fps)
            }
        } finally {
            synchronized(listening) { listening -= spec }
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ModLiveFeedTest {
    private val sound = SteadySound()
    private val log = mutableListOf<String>()
    private val received = mutableListOf<String>()
    private var answer: suspend () -> Unit = {}
    private val mods = MutableStateFlow(emptyList<InstalledMod>())

    private fun mod(id: String, spec: ModLiveSpec?, sha256: String = "1") = InstalledMod(
        manifest = ModManifest(id = id, name = id, version = "1", kind = ModKind.Neri, permissions = listOf(ModPermission.AudioRead.id)),
        sha256 = sha256, enabled = true, grants = setOf(ModPermission.AudioRead.id), contributions = ModContributions(live = spec)
    )

    private val receivers = mutableListOf<Int>()
    private val feed = ModLiveFeed(sound, { id, message -> log += "$id: $message" }) { id, frame ->
        received += id
        receivers += frame.getValue("listener").jsonPrimitive.int
        answer()
    }

    private fun TestScope.follow() = backgroundScope.launch { feed.follow(mods) }

    private suspend fun state(listener: Int): String {
        val asked = buildJsonObject {
            put("background", false)
            put("listener", listener)
        }
        val answer = feed.all.getValue("audio.listenState").run(mods.value.first(), asked).jsonObject
        return "${answer["live"]} ${answer.getValue("reason").jsonPrimitive.contentOrNull}"
    }

    @Test
    fun onlyModsThatListenGetFrames() = runTest {
        follow()
        mods.value = listOf(mod("a", ModLiveSpec(fps = 10)), mod("b", null))
        advanceTimeBy(1_000)
        assertEquals(setOf("a"), received.toSet())
        assertEquals(10, received.size)
        mods.update { all -> all.map { it.copy(contributions = ModContributions()) } }
        runCurrent()
        assertTrue("nobody is listening, so nothing stays open", sound.listening.isEmpty())
    }

    @Test
    fun takingThePermissionBackStopsItAtOnceEvenInTheMiddleOfAFrame() = runTest {
        answer = { CompletableDeferred<Unit>().await() }
        follow()
        mods.value = listOf(mod("a", ModLiveSpec()))
        runCurrent()
        assertEquals(1, sound.listening.size)
        mods.update { all -> all.map { it.copy(grants = emptySet()) } }
        runCurrent()
        assertTrue(sound.listening.isEmpty())
        assertEquals(1, received.size)
    }

    @Test
    fun turningTheModOffAndChangingWhatItWantsAreFollowed() = runTest {
        follow()
        mods.value = listOf(mod("a", ModLiveSpec(bands = 500, fps = 999, waveform = -3)))
        runCurrent()
        assertEquals("the limits hold whatever the script asked for", listOf(ModLiveSpec(128, 30, 0)), sound.listening)
        mods.value = listOf(mod("a", ModLiveSpec(bands = 8)))
        runCurrent()
        assertEquals(listOf(ModLiveSpec(8)), sound.listening)
        mods.update { all -> all.map { it.copy(enabled = false) } }
        runCurrent()
        assertTrue(sound.listening.isEmpty())
    }

    @Test
    fun aListenerThatKeepsFailingIsLeftAloneUntilTheScriptChanges() = runTest {
        answer = { throw ModCallException("frame.bans is undefined", at = ScriptPosition("mod.js", 7)) }
        follow()
        mods.value = listOf(mod("a", ModLiveSpec()))
        advanceTimeBy(5_000)
        assertEquals(5, received.size)
        assertEquals(
            listOf("a: audio.listen: frame.bans is undefined\n    at mod.js:7", "a: audio.listen stopped: it failed 5 times in a row"), log
        )
        assertTrue(sound.listening.isEmpty())
        answer = {}
        mods.value = listOf(mod("a", ModLiveSpec(), sha256 = "2"))
        advanceTimeBy(1_000)
        assertTrue(received.size > 15)
    }

    /** 脚本停下来用同样的选项重新听，是新的一次，之前停送的不算数 */
    @Test
    fun listeningAgainStartsOverEvenWithTheSameOptions() = runTest {
        answer = { throw IOException("busy") }
        follow()
        mods.value = listOf(mod("a", ModLiveSpec(listener = 1)))
        assertEquals("true null", state(listener = 1))
        advanceTimeBy(5_000)
        assertEquals(5, received.size)
        assertEquals("the script can find out", "false failed", state(listener = 1))
        answer = {}
        mods.value = listOf(mod("a", ModLiveSpec(listener = 2)))
        advanceTimeBy(1_000)
        assertTrue(received.size > 15)
        assertEquals("true null", state(listener = 2))
        assertEquals("every frame says who it is for", setOf(1, 2), receivers.toSet())
        sound.state = ModLiveState.Paused
        assertEquals("false paused", state(listener = 2))
    }

    @Test
    fun aSlowListenerGetsFewerFramesAndIsNotAnError() = runTest {
        var busy = 0
        var most = 0
        answer = {
            most = maxOf(most, ++busy)
            delay(60_000)
            busy--
        }
        follow()
        mods.value = listOf(mod("a", ModLiveSpec()))
        advanceTimeBy(10 * 60_000L)
        assertEquals(10, received.size)
        assertEquals(1, most)
        assertEquals(1, sound.listening.size)
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun aFrameThatNeverEndsDoesNotKeepTheSoundForever() = runTest {
        answer = { CompletableDeferred<Unit>().await() }
        follow()
        mods.value = listOf(mod("a", ModLiveSpec()))
        advanceTimeBy(5 * 60_000L)
        assertEquals(1, sound.listening.size)
        runCurrent()
        assertTrue(sound.listening.isEmpty())
        assertEquals(1, received.size)
        assertEquals(listOf("a: audio.listen stopped: one frame was not finished within 5 minutes"), log)
    }

    @Test
    fun oneBadFrameIsOnlyWrittenDown() = runTest {
        var count = 0
        answer = { if (count++ % 2 == 0) throw IOException("busy") }
        follow()
        mods.value = listOf(mod("a", ModLiveSpec(fps = 10)))
        advanceTimeBy(1_000)
        assertEquals(10, received.size)
        assertEquals(1, sound.listening.size)
    }

    @Test
    fun framesAreShortText() {
        val frame = ModLiveFrame(
            1_234, floatArrayOf(0f, 0.123f, 1f), 0.5f, 0.25f, 0.001f, 0.12345f, 1f, 0f, floatArrayOf(-0.004f, -0.5f)
        ).toJson().toString()
        assertEquals(
            """{"positionMs":1234,"bands":[0,0.12,1],"low":0.5,"mid":0.25,"high":0,"rms":0.123,"peak":1.0,"beat":0,"waveform":[0,-0.5]}""", frame
        )
    }

    @Test
    fun samplesLookLikeMusic() {
        val spec = ModLiveSpec(waveform = 64)
        val frames = List(40) { LiveSamples.frame(it, spec) }
        assertEquals("120 beats a minute", 4, frames.count { it.beat > 0f })
        frames.forEach { frame ->
            assertTrue(frame.bands.all { it in 0f..1f } && frame.waveform.all { it in -1f..1f })
            assertTrue(frame.low > frame.high && frame.peak >= frame.rms)
        }
    }
}
