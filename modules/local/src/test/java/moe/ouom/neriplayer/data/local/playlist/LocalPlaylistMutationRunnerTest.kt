package moe.ouom.neriplayer.data.local.playlist

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalPlaylistMutationRunnerTest {

    @Test
    fun `a write in progress survives the page that started it`() = runTest {
        val page = CoroutineScope(coroutineContext + Job())
        val slowStorage = CompletableDeferred<Unit>()
        var saved = false
        var reported: Result<String>? = null

        page.launchLocalPlaylistMutation("export", onResult = { reported = it }) {
            slowStorage.await()
            saved = true
            "playlist"
        }
        runCurrent()
        page.cancel()
        runCurrent()
        assertFalse(saved)
        slowStorage.complete(Unit)
        runCurrent()

        assertTrue("closing the page must not drop a confirmed write", saved)
        assertEquals("the result must still be reported", Result.success("playlist"), reported)
    }

    @Test
    fun `a write that switches threads survives the page that started it`() = runTest {
        val page = CoroutineScope(coroutineContext + Job())
        val reachedStorage = CompletableDeferred<Unit>()
        val slowStorage = CompletableDeferred<Unit>()
        val reported = CompletableDeferred<Result<Int>>()

        page.launchLocalPlaylistMutation("export", onResult = { reported.complete(it) }) {
            withContext(Dispatchers.IO) {
                reachedStorage.complete(Unit)
                slowStorage.await()
                50
            }
        }
        reachedStorage.await()
        page.cancel()
        slowStorage.complete(Unit)

        assertEquals(Result.success(50), reported.await())
    }

    @Test
    fun `a failed write is reported`() = runTest {
        var reported: Result<Unit>? = null

        launchLocalPlaylistMutation<Unit>("export", onResult = { reported = it }) { error("disk full") }
        runCurrent()

        assertEquals("disk full", reported?.exceptionOrNull()?.message)
    }
}
