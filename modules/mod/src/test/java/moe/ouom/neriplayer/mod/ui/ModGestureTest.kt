package moe.ouom.neriplayer.mod.ui

import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.mod.manifest.GestureSpot
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModGesture
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModGestureTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val coverTwice = GestureSpot(GestureArea.Cover, GestureKind.DoubleTap)
    private val coverDrag = GestureSpot(GestureArea.Cover, GestureKind.Drag)

    private fun mod(id: String, vararg gestures: ModGesture, enabled: Boolean = true, granted: Boolean = true): InstalledMod {
        val permissions = listOf(ModPermission.Gesture.id)
        return InstalledMod(
            ModManifest(id, ModKind.Neri, id, permissions = permissions), sha256 = "", enabled = enabled,
            grants = if (granted) permissions.toSet() else emptySet(), contributions = ModContributions(gestures = gestures.toList())
        )
    }

    @Test
    fun noTableWithoutARunningModThatMayUseGestures() {
        val twice = ModGesture("cover", "doubleTap", replace = true)
        assertNull(GestureTable.of(emptyList()))
        assertNull(GestureTable.of(listOf(mod("a.a"), mod("b.b", twice, enabled = false), mod("c.c", twice, granted = false))))
        assertNull("a later version may know it", GestureTable.of(listOf(mod("a.a", ModGesture("cover", "knock"), ModGesture("roof", "tap")))))
    }

    @Test
    fun theFirstModInTheListTakesAGestureOver() {
        val table = checkNotNull(
            GestureTable.of(
                listOf(
                    mod("a.a", ModGesture("cover", "doubleTap"), ModGesture("lyrics", "longPress", replace = true)),
                    mod("b.b", ModGesture("cover", "doubleTap", replace = true)),
                    mod("c.c", ModGesture("cover", "doubleTap", replace = true), ModGesture("cover", "doubleTap"))
                )
            )
        )
        assertEquals("b.b", table.owners[coverTwice])
        assertEquals(listOf("a.a", "c.c"), table.listeners[coverTwice])
        assertEquals(setOf(GestureKind.DoubleTap), table.wanted(GestureArea.Cover))
        assertEquals(setOf(GestureKind.LongPress), table.taken(GestureArea.Lyrics))
        assertTrue(table.wanted(GestureArea.Player).isEmpty() && table.taken(GestureArea.Player).isEmpty())
    }

    private val script = ModTestHarness.neri(
        """
        neri.gesture({ area: 'cover', kind: 'drag', onGesture: ({ direction }) => neri.player[direction]() })
        neri.gesture({ area: 'cover', kind: 'doubleTap', replace: true, onGesture: () => neri.ui.show('cover') })
        neri.gesture({ area: 'player', kind: 'twoFingerTap', onGesture: async (gesture) => {
          console.log(JSON.stringify(gesture))
          try { await neri.ui.show('queue') } catch (error) { console.log(error.message) }
        } })
        """.trimIndent(),
        "permission ui.gesture", "permission player.control"
    )

    @Test
    fun aGestureTakenOverCountsAsUsingTheMod() = runBlocking {
        HostEngine.require()
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(script)
            val table = checkNotNull(harness.manager.gestures.first())
            assertEquals(setOf(coverDrag, coverTwice), table.owners.keys)
            val listening = GestureSpot(GestureArea.Player, GestureKind.TwoFingerTap)
            assertEquals(mapOf(listening to listOf(mod.id)), table.listeners)

            harness.manager.reportGesture(mod.id, listening)
            harness.waitFor("the refusal") { "only works right after" in harness.log(mod.id) }
            assertTrue(harness.log(mod.id), """{"area":"player","kind":"twoFingerTap"}""" in harness.log(mod.id))
            assertEquals(emptyList<String>(), harness.services.calls)

            harness.manager.runGesture(mod.id, coverDrag, "previous")
            harness.manager.runGesture(mod.id, coverDrag, "next")
            harness.manager.runGesture(mod.id, coverTwice, null)
            assertEquals(listOf("previous", "next", "show:cover"), harness.services.calls)
        }
    }

    @Test
    fun aGestureCanBeTriedAlone() = runBlocking {
        HostEngine.require()
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(script)
            val trials = ModTrials(harness.manager)
            assertEquals(listOf("gesture.cover.drag", "gesture.cover.doubleTap", "gesture.player.twoFingerTap"), trials.of(mod).map { it.key })
            for (trial in trials.of(mod)) assertNull(trials.run(mod.id, trial, "", playing = null).error)
            assertEquals(listOf("next", "show:cover", "show:queue"), harness.services.calls)
        }
    }

    @Test
    fun withoutThePermissionNothingIsSaid() = runBlocking {
        HostEngine.require()
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(script, grants = setOf(ModPermission.PlayerControl))
            assertNull(harness.manager.gestures.first())
            harness.manager.reportGesture(mod.id, GestureSpot(GestureArea.Player, GestureKind.TwoFingerTap))
            assertTrue(runCatching { harness.manager.runGesture(mod.id, coverDrag, "next") }.exceptionOrNull() is IOException)
            assertEquals(emptyList<String>(), harness.services.calls)
        }
    }

    @Test
    fun wrongDeclarationsAreRefusedWithTheReason() = runBlocking {
        HostEngine.require()
        val cases = mapOf(
            "{ area: 'roof', kind: 'tap', onGesture() {} }" to "gesture area must be one of cover, lyrics, player: roof",
            "{ area: 'lyrics', kind: 'drag', onGesture() {} }" to "lyrics knows doubleTap, longPress",
            "{ area: 'cover', kind: 'tap' }" to "onGesture"
        )
        for ((definition, reason) in cases) {
            ModTestHarness(folder.newFolder()).use { harness ->
                val message = runCatching { harness.install(ModTestHarness.neri("neri.gesture($definition)", "permission ui.gesture")) }
                    .fold({ it.haltMessage ?: harness.log(it.id) }, { it.message.orEmpty() })
                if (reason !in message) fail("$definition: $message")
            }
        }
    }
}
