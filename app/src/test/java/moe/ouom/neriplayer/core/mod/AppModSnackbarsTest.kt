package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.mod.broker.ModSnackbar
import moe.ouom.neriplayer.mod.broker.ModSnackbarEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppModSnackbarsTest {
    private var visible = true
    private val clear = CompletableDeferred(Unit)
    private var ready: suspend () -> Unit = { clear.await() }
    private val snackbars = AppModSnackbars({ visible }, { ready() }) { millis, action -> if (action) millis * 2 else millis }

    private fun shown() = snackbars.shown.value?.let { it.modName to it.snackbar.text }

    @Test
    fun oneAtATimeInTheOrderTheyCame() = runTest(UnconfinedTestDispatcher()) {
        snackbars.attach()
        val ends = listOf("a" to "1", "b" to "2", "a" to "3").map { (mod, text) -> async { snackbars.show(mod, ModSnackbar(text, action = "Undo".takeIf { text == "3" })) } }
        assertEquals("a" to "1", shown())
        snackbars.shown.value?.finish(ModSnackbarEnd.Action)
        assertEquals("b" to "2", shown())
        advanceTimeBy(ModSnackbar.SHORT_MILLIS + 1)
        assertEquals("a" to "3", shown())
        advanceTimeBy(ModSnackbar.SHORT_MILLIS + 1)
        assertEquals("there is more time to reach a button", "a" to "3", shown())
        snackbars.shown.value?.finish(ModSnackbarEnd.Dismissed)
        assertEquals(listOf(ModSnackbarEnd.Action, ModSnackbarEnd.Timeout, ModSnackbarEnd.Dismissed), ends.awaitAll())
        assertNull(shown())
    }

    @Test
    fun nothingIsShownWhereNobodyLooks() = runTest(UnconfinedTestDispatcher()) {
        assertEquals("no screen draws it yet", ModSnackbarEnd.Dismissed, snackbars.show("a", ModSnackbar("1")))
        val scene = snackbars.attach()
        visible = false
        assertEquals("in the background", ModSnackbarEnd.Dismissed, snackbars.show("a", ModSnackbar("1")))
        visible = true
        val first = async { snackbars.show("a", ModSnackbar("1")) }
        val second = async { snackbars.show("a", ModSnackbar("2")) }
        scene.close()
        scene.close()
        assertEquals(listOf(ModSnackbarEnd.Dismissed, ModSnackbarEnd.Dismissed), listOf(first.await(), second.await()))
        assertNull(shown())
        val again = snackbars.attach()
        val third = async { snackbars.show("a", ModSnackbar("3")) }
        assertEquals("closing twice counts once", "a" to "3", shown())
        third.cancel()
        assertNull("it leaves with its mod", shown())
        again.close()
    }

    @Test
    fun itWaitsUntilAQuestionIsAnswered() = runTest(UnconfinedTestDispatcher()) {
        snackbars.attach()
        val answered = CompletableDeferred<Unit>()
        ready = { answered.await() }
        val end = async { snackbars.show("a", ModSnackbar("1")) }
        assertNull(shown())
        answered.complete(Unit)
        assertEquals("a" to "1", shown())
        end.cancel()
    }
}
