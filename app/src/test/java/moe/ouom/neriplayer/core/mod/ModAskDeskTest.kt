package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModAskDeskTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val desk = ModAskDesk()
    private val mine = ModManifest("a.b", ModKind.Neri, "a")
    private val blocks = ModDialog("blocks", owner = mine, page = ModPageTarget("dialog#1"))

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun question(owner: ModManifest) = ModConsent(InstalledMod(owner, ""), ModWish.Permission(ModPermission.Volume), "", false)

    @Test
    fun aDialogWithBlocksLetsItsOwnModAskOnTopOfIt() = runTest(dispatcher) {
        val first = async { desk.ask(ModAsk("a", blocks)) }
        val sure = async { desk.ask(ModAsk("a", ModDialog("sure?"))) }
        val permission = async { desk.consent(question(mine)) }
        assertEquals("blocks" to "sure?", desk.ask.value?.dialog?.title to desk.above.value?.dialog?.title)
        assertNull("one question at a time on top as well", desk.consent.value)
        desk.above.value?.reply(JsonPrimitive(true))
        assertEquals(JsonPrimitive(true), sure.await())
        desk.consent.value?.reply(ModConsentAnswer.Allow)
        assertEquals(ModConsentAnswer.Allow, permission.await())
        assertEquals("the dialog below is still open", "blocks", desk.ask.value?.dialog?.title)
        desk.ask.value?.reply(null)
        assertNull(first.await())
    }

    @Test
    fun anotherModWaitsUntilItIsClosed() = runTest(dispatcher) {
        val first = async { desk.ask(ModAsk("a", blocks)) }
        val dialog = async { desk.ask(ModAsk("b", ModDialog("other"))) }
        val permission = async { desk.consent(question(mine.copy(id = "c.d"))) }
        assertEquals(null to null, desk.above.value to desk.consent.value)
        val decided = async { desk.awaitDecided() }
        decided.await()
        desk.ask.value?.reply(null)
        assertNull(first.await())
        assertEquals("other", desk.ask.value?.dialog?.title)
        desk.ask.value?.reply(null)
        val waiting = async { desk.awaitDecided() }
        assertEquals(false, waiting.isCompleted)
        desk.consent.value?.reply(ModConsentAnswer.Deny)
        waiting.await()
        assertEquals(null to ModConsentAnswer.Deny, dialog.await() to permission.await())
    }

    @Test
    fun whatADialogHeldIsClosedOnce() = runTest(dispatcher) {
        var closed = 0
        val ask = ModAsk("a", blocks)
        val asking = async { desk.ask(ask) }
        ask.whenGone { closed++ }
        assertEquals(0, closed)
        asking.cancel()
        assertEquals(1, closed)
        ask.leave()
        assertEquals(1, closed)
        ask.whenGone { closed++ }
        assertEquals("too late to be drawn, so closed at once", 2, closed)
    }
}
