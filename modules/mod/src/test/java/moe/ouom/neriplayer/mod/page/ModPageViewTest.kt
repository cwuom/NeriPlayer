package moe.ouom.neriplayer.mod.page

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModTrigger
import moe.ouom.neriplayer.mod.consent.ModCaller
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Test

/** 脚本还没启动好的那一会儿，由测试决定它什么时候好 */
class ModPageViewTest {
    private val started = CompletableDeferred<Unit>()
    private val told = mutableListOf<String>()
    private var failure: IOException? = null

    private val host = object : PageHost {
        override fun find(modId: String): InstalledMod? = null

        override suspend fun call(
            modId: String, name: String, value: JsonElement, timeoutMillis: Long, caller: ModCaller?, ownRequests: Boolean
        ): JsonElement {
            started.await()
            failure?.let { throw it }
            return JsonNull
        }

        override fun tell(modId: String, name: String, value: JsonElement) {
            if (started.isCompleted) told += "$name ${(value as JsonObject)["shown"]}"
        }

        override fun isRunning(modId: String) = started.isCompleted
        override suspend fun songs(modId: String, values: List<JsonElement>) = emptyList<SongItem>()
        override suspend fun during(modId: String, trigger: ModTrigger, action: suspend () -> JsonElement) = action()
        override fun log(modId: String, message: String) = Unit
        override fun open(modId: String, target: ModPageTarget) = Unit
    }

    private val view = ModPageView("a.b", "home", JsonObject(emptyMap()), "Home", 1L, host, ModTrigger.Tap) {}

    @Test
    fun aPageHiddenWhileTheScriptStartsIsToldAfterwards() = runTest {
        val loading = async(start = CoroutineStart.UNDISPATCHED) { view.load() }
        view.setShown(false)
        assertEquals("nobody is there to hear it", emptyList<String>(), told)
        started.complete(Unit)
        loading.await()
        assertEquals(listOf("page.shown false"), told)
        view.setShown(true)
        assertEquals("page.shown true", told.last())
    }

    @Test
    fun aPageThatIsSeenOrFailedIsNotLeftGuessing() = runTest {
        started.complete(Unit)
        view.load()
        assertEquals("a new page already thinks that it is seen", emptyList<String>(), told)
        view.setShown(false)
        failure = IOException("offline")
        view.load()
        assertEquals("its timers may have been set before it failed", listOf("page.shown false", "page.shown false"), told)
    }
}
