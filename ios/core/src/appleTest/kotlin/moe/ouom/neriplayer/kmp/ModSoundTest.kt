package moe.ouom.neriplayer.kmp

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.mod.ModChain
import moe.ouom.neriplayer.kmp.mod.ModChainPlayer
import moe.ouom.neriplayer.kmp.mod.ModChainState
import moe.ouom.neriplayer.kmp.mod.ModDeed
import moe.ouom.neriplayer.kmp.mod.ModDeedResult
import moe.ouom.neriplayer.kmp.mod.ModQuestion
import moe.ouom.neriplayer.kmp.mod.ModQuestionKind
import moe.ouom.neriplayer.kmp.mod.hear

/** 模组改声音、听声音，以及它做过什么的记录和中途的询问 */
internal class ModSoundTest : ModPlayerCase() {
    private class Room : ModChainPlayer {
        var loads = 0
        var chain: ModChain? = null
        var state = ModChainState(null, 1.5f, 0f, setOf("com.example.warm"), emptySet())
        override fun load(chain: ModChain?) {
            loads++
            this.chain = chain
        }
        override fun state() = state
    }

    @Test
    fun theDeclaredChainReachesThePlayer() = withPlayer {
        val room = Room()
        withContext(main) { core.mods.effects.attach(room, engineLayout = 99) }
        delay(100)
        assertEquals(0, room.loads, "a table that does not match must not be connected")
        val kinds = 16
        val layout = (kinds..64).first { count -> withContext(main) { core.mods.effects.attach(room, count or (9 shl 8) or (32 shl 16)); delay(20); room.loads > 0 } }
        assertTrue(layout > 0)
        val id = install(
            script(
                "warm", listOf("audio.effects"),
                """
                neri.audio.chain([{ type: 'gain', id: 'level', gain: -6 }, { type: 'lowshelf', gain: 3, mix: 0.5 }])
                neri.settings.onClick('louder', () => neri.audio.set('level', { gain: -2 }))
                neri.settings.onClick('state', async () => { const { active, cpu } = await neri.audio.state(); console.log(active + ' ' + cpu) })
                """
            ).replace(" */", " * @setting {\"key\":\"louder\",\"type\":\"button\",\"title\":\"大声\"}\n * @setting {\"key\":\"state\",\"type\":\"button\",\"title\":\"状态\"}\n */"), "audio.effects"
        )
        until("the chain arrives") { room.chain != null }
        val chain = assertNotNull(room.chain)
        assertEquals(listOf(id, id), chain.owners)
        assertEquals(listOf(1f, 1f, -6f), chain.layout.slice(1..3))
        assertEquals(0.5f, chain.layout[11])
        assertNull(core.mods.effects.status(id).reason)
        assertEquals(1.5f, core.mods.effects.status(id).cpuPercent)
        core.mods.press(id, "state")
        until("the mod hears that it works") { said(id).lastOrNull() == "true 1.5" }
        core.mods.press(id, "louder")
        until("the new value arrives") { room.chain?.layout?.get(3) == -2f }
        room.state = ModChainState("format", 0f, 0f, emptySet(), emptySet())
        assertEquals("format", core.mods.effects.status(id).reason)
        core.mods.setGranted(id, "audio.effects", granted = false)
        until("the sound is left alone again") { room.chain == null }
        assertEquals("permission", core.mods.effects.status(id).reason)
        core.mods.setGranted(id, "audio.effects", granted = true)
        until("the chain is back") { room.chain != null }
        core.mods.setOn(id, false)
        until("a stopped mod does nothing") { room.chain == null }
        assertEquals("none", core.mods.effects.status(id).reason)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun aModHearsTheSongThatIsPlaying() = withPlayer {
        var wanted = false
        val watching = core.mods.ears.observeWanted { wanted = it }
        val id = install(
            script(
                "ear", listOf("audio.read"),
                """
                let told = false
                neri.audio.listen({ bands: 8, fps: 20 }, ({ bands, rms, positionMs }) => {
                  if (told || rms < 0.2) return
                  told = true
                  console.log('loudest ' + bands.indexOf(Math.max(...bands)) + ' after ' + (positionMs >= 1000))
                })
                """
            ), "audio.read"
        )
        until("somebody wants to hear") { wanted }
        play("甲")
        playing("甲")
        // 1 kHz 在 40 Hz 到 16 kHz 的八段里是第五段
        val samples = FloatArray(1_920)
        for (piece in 0 until 200) {
            if (said(id).isNotEmpty()) break
            for (index in samples.indices) samples[index] = (0.6 * sin(2 * PI * 1_000 * (piece * samples.size + index) / 48_000)).toFloat()
            withContext(main) {
                samples.usePinned { core.mods.ears.hear(it.addressOf(0), samples.size, 48_000, 1_000_000L + piece * 40_000L) }
                core.mods.ears.moved(1_000_000L + (piece - 5).coerceAtLeast(0) * 40_000L, 1f)
            }
            delay(40)
        }
        assertEquals(listOf("loudest 4 after true"), said(id))
        core.mods.setOn(id, false)
        until("nobody listens any more") { !wanted }
        watching.cancel()
    }

    @Test
    fun whatAModDidIsListed() = withPlayer {
        val id = install(
            script(
                "busy", listOf("player.read", "player.control"),
                "neri.on('player.track', async () => { await neri.player.queue(); await neri.player.setSpeed(1.25) })"
            ), "player.read"
        )
        core.mods.setGranted(id, "player.control", granted = false)
        var deeds = emptyList<ModDeed>()
        val watching = core.mods.activity.observe(id) { deeds = it }
        play("甲")
        until("both calls are listed") { deeds.any { it.name == "player.queue" } && deeds.any { it.name == "player.speed" || it.name == "player.setSpeed" } }
        val queue = deeds.first { it.name == "player.queue" }
        assertEquals("player.read", queue.right)
        assertEquals(ModDeedResult.DONE, queue.result)
        assertTrue(deeds.any { it.name == "player.track" }, "the event that woke it is listed as well")
        assertEquals(ModDeedResult.REFUSED, deeds.first { it.name.startsWith("player.") && it.name.lowercase().endsWith("speed") }.result)
        core.mods.activity.clear(id)
        until("the list is empty again") { deeds.none { it.name == "player.queue" } }
        watching.cancel()
    }

    @Test
    fun aModAsksForWhatItNeedsAndTheUserCanSilenceIt() = withPlayer {
        val id = install(
            script(
                "asker", listOf("player.control"),
                """
                neri.settings.onClick('go', async () => console.log('may ' + await neri.permissions.request('player.control', '到点暂停') + ' ' + await neri.permissions.state('player.control')))
                """
            ).replace(" */", " * @setting {\"key\":\"go\",\"type\":\"button\",\"title\":\"开始\"}\n */")
        )
        fun told() = said(id).filter { it.startsWith("may ") }
        core.mods.setGranted(id, "player.control", granted = false)
        until("the permission is taken back") { mod(id).rights.none { it.isGranted } }
        suspend fun press(answers: Int): ModQuestion {
            core.mods.press(id, "go")
            until("question $answers is shown") { surface.question != null }
            return assertNotNull(surface.question)
        }
        val first = press(1)
        assertEquals(ModQuestionKind.GRANT_RIGHT, first.kind)
        assertEquals("player.control" to "到点暂停", first.right to first.reason)
        first.dismiss()
        until("the answer arrives") { told().size == 1 }
        assertEquals("may false denied", told().last())
        var asked = 1
        var question = press(2)
        while (!question.canMute) {
            question.dismiss()
            asked++
            until("answer $asked arrives") { told().size == asked }
            assertTrue(asked < 6, "the user can never silence it")
            question = press(asked + 1)
        }
        question.mute()
        until("the mod is silenced") { mod(id).muted.isNotEmpty() }
        until("it hears that it is blocked") { told().last() == "may false blocked" }
        val count = told().size
        core.mods.press(id, "go")
        until("it is answered without a question") { told().size == count + 1 }
        assertNull(surface.question)
        core.mods.askAgain(id, mod(id).muted.single())
        until("it may ask again") { mod(id).muted.isEmpty() }
        press(9).confirm()
        until("the permission is given") { told().last() == "may true granted" }
        assertTrue(mod(id).rights.single { it.id == "player.control" }.isGranted)
    }
}
