package moe.ouom.neriplayer.mod.live

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.authoring.ModTrial
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.manifest.ModPermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 用真的脚本引擎走完整条路 */
class ModLiveSoundTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setUp() = HostEngine.require()

    private fun script(body: String) = neri(body, "permission audio.read", "permission ui.menu")

    private fun listening(body: String, grants: Set<ModPermission>? = null, check: suspend (ModTestHarness) -> Unit) = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            val feed = launch { harness.manager.keepListening() }
            harness.install(script(body), grants)
            try {
                check(harness)
            } finally {
                feed.cancel()
            }
        }
    }

    private suspend fun ModTestHarness.press(id: String) =
        manager.runMenuItem(ID, id, services.song).toString()

    @Test
    fun aScriptHearsFramesUntilItStops() = listening(
        """
        let count = 0
        const stop = neri.audio.listen({ bands: 8, fps: 30, waveform: 16 }, (frame) => {
          if (count++ === 0) console.log(Object.keys(frame).join(), frame.bands.length, frame.waveform.length)
        })
        neri.menu({ id: 'state', title: 's', onClick: () => neri.audio.listenState() })
        neri.menu({ id: 'stop', title: 'x', onClick: async () => { stop(); return neri.audio.listenState() } })
        neri.menu({ id: 'count', title: 'c', onClick: () => count })
        """.trimIndent()
    ) { harness ->
        harness.waitFor("a frame") { "positionMs,bands,low,mid,high,rms,peak,beat,waveform 8 16" in harness.log(ID) }
        assertEquals("""{"live":true,"reason":null}""", harness.press("state"))
        harness.services.live.state = ModLiveState.Casting
        assertEquals("""{"live":false,"reason":"casting"}""", harness.press("state"))
        assertEquals("""{"live":false,"reason":"idle"}""", harness.press("stop"))
        harness.waitFor("the end") { harness.services.live.listening.isEmpty() }
        val count = harness.press("count")
        delay(200)
        assertEquals(count, harness.press("count"))
    }

    @Test
    fun withoutThePermissionThereIsNothingToHear() = listening(
        """
        neri.audio.listen(() => console.log('heard'))
        neri.menu({ id: 'state', title: 's', onClick: () => neri.audio.listenState().catch((error) => error.code) })
        """.trimIndent(),
        setOf(ModPermission.Menu)
    ) { harness ->
        assertEquals("\"denied:audio.read\"", harness.press("state"))
        assertTrue(harness.services.live.listening.isEmpty())
        harness.manager.setGranted(ID, ModPermission.AudioRead, true)
        harness.waitFor("a frame") { "heard" in harness.log(ID) }
        harness.manager.setGranted(ID, ModPermission.AudioRead, false)
        harness.waitFor("the end") { harness.services.live.listening.isEmpty() }
    }

    @Test
    fun aSlowScriptGetsFewerFramesAndNoBacklog() = listening(
        """
        let count = 0
        let busy = 0
        let most = 0
        neri.audio.listen({ fps: 30 }, async () => {
          count++
          most = Math.max(most, ++busy)
          await new Promise((resolve) => setTimeout(resolve, 200))
          busy--
        })
        neri.menu({ id: 'count', title: 'c', onClick: () => ({ count, most }) })
        """.trimIndent()
    ) { harness ->
        // 机器忙的时候慢一些，等够几帧再看，不拿时间当标准
        fun count(answer: String) = Regex("\\d+").find(answer)!!.value.toInt()
        val answer = withTimeout(20_000) {
            while (count(harness.press("count")) < 4) delay(20)
            harness.press("count")
        }
        assertTrue(answer, answer.endsWith("\"most\":1}"))
    }

    private val slowListener = """
        let count = 0
        let busy = 0
        let most = 0
        const hear = async (millis) => {
          count++
          most = Math.max(most, ++busy)
          await new Promise((resolve) => setTimeout(resolve, millis))
          busy--
        }
        neri.menu({ id: 'count', title: 'c', onClick: () => ({ count, most }) })
        """.trimIndent()

    private suspend fun ModTestHarness.firstFrame() = passed("\"count\":0,")

    /** 等到第二帧开始处理，看它是不是等到了前一帧结束 */
    private suspend fun ModTestHarness.secondFrame(): String = passed("\"count\":1,")

    private suspend fun ModTestHarness.passed(state: String): String = withTimeout(20_000) {
        while (state in press("count")) delay(10)
        press("count")
    }

    @Test
    fun aFrameThatTakesManySecondsIsNotFollowedByASecondOneMeanwhile() = listening(
        "$slowListener\nneri.audio.listen(() => hear(5_500))"
    ) { harness ->
        harness.firstFrame()
        assertEquals("""{"count":2,"most":1}""", harness.secondFrame())
        assertFalse(harness.log(ID), "audio.listen" in harness.log(ID))
    }

    /** 收回权限时应用不再等，脚本里的那一次却还在跑 */
    @Test
    fun startingOverWaitsForTheFrameThatIsStillBeingHandled() = listening(
        "$slowListener\nneri.audio.listen(() => hear(1_000))"
    ) { harness ->
        harness.firstFrame()
        harness.manager.setGranted(ID, ModPermission.AudioRead, false)
        harness.waitFor("the end") { harness.services.live.listening.isEmpty() }
        harness.manager.setGranted(ID, ModPermission.AudioRead, true)
        assertEquals("""{"count":2,"most":1}""", harness.secondFrame())
    }

    /** 停下来换了选项再听，用的还是同一个函数，那也要等前一次跑完 */
    @Test
    fun listeningAgainWithOtherOptionsWaitsForTheSameFunction() = listening(
        """
        $slowListener
        const listener = ({ bands }) => { console.log('bands ' + bands.length); return hear(1_000) }
        let stop = neri.audio.listen({ bands: 8 }, listener)
        neri.menu({ id: 'again', title: 'a', onClick: () => { stop(); stop = neri.audio.listen({ bands: 4 }, listener) } })
        """.trimIndent()
    ) { harness ->
        harness.firstFrame()
        harness.press("again")
        assertEquals("""{"count":2,"most":1}""", harness.secondFrame())
        val heard = harness.log(ID).lines().mapNotNull { Regex("bands \\d+").find(it)?.value }
        assertEquals("the new listener never gets a frame made for the old one", listOf("bands 8", "bands 4"), heard.take(2))
    }

    /** 连续出错被停送以后，脚本自己停下来重新听就会再开始 */
    @Test
    fun aScriptCanStartAgainAfterItWasGivenUp() = listening(
        """
        let broken = true
        let count = 0
        const listener = () => { if (broken) throw new Error('not yet'); count++ }
        let stop = neri.audio.listen(listener)
        neri.menu({ id: 'state', title: 's', onClick: () => neri.audio.listenState() })
        neri.menu({ id: 'again', title: 'a', onClick: () => { broken = false; stop(); stop = neri.audio.listen(listener) } })
        neri.menu({ id: 'count', title: 'c', onClick: () => ({ count, most: 0 }) })
        """.trimIndent()
    ) { harness ->
        harness.waitFor("giving up") { "it failed 5 times in a row" in harness.log(ID) }
        assertEquals("""{"live":false,"reason":"failed"}""", harness.press("state"))
        harness.press("again")
        harness.firstFrame()
        assertEquals("""{"live":true,"reason":null}""", harness.press("state"))
    }

    @Test
    fun mistakesAreExplained() = listening(
        """
        const attempt = (run) => { try { run() } catch (error) { console.log(error.message) } }
        attempt(() => neri.audio.listen({ bands: 500 }, () => {}))
        attempt(() => neri.audio.listen({ bands: 8 }))
        neri.audio.listen((frame) => { frame.missing.value })
        attempt(() => neri.audio.listen(() => {}))
        """.trimIndent()
    ) { harness ->
        harness.waitFor("giving up") { "it failed 5 times in a row" in harness.log(ID) }
        val log = harness.log(ID)
        for (part in listOf("bands must be between 1 and 128", "listener must be a function", "already listening", "at mod.js:")) {
            assertTrue("$part\n$log", part in log)
        }
        assertEquals("written once, not thirty times a second", 1, Regex("audio.listen: ").findAll(log).count())
    }

    @Test
    fun itCanBeTriedWithoutMusic() = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(
                script("let beats = 0; neri.audio.listen({ fps: 10 }, ({ beat }) => { if (beat) console.log('beat ' + ++beats) })")
            )
            val trials = ModTrials(harness.manager)
            val trial = trials.of(mod).single()
            assertEquals(ModTrial.Kind.Live, trial.kind)
            val result = trials.run(ID, trial, "", null)
            assertNull(result.error)
            assertTrue(result.value.toString(), "\"frames\":20" in result.value.toString())
            assertTrue(harness.log(ID), "beat 4" in harness.log(ID))
            assertFalse("beat 5" in harness.log(ID))
        }
    }
}
