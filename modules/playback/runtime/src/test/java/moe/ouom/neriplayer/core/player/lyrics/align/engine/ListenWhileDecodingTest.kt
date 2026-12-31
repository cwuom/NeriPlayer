package moe.ouom.neriplayer.core.player.lyrics.align.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.core.player.lyrics.align.engine.LyricAlignNativeBridge.HEARD_EVERYTHING
import moe.ouom.neriplayer.core.player.lyrics.align.engine.LyricAlignNativeBridge.WAIT_FOR_AUDIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ListenWhileDecodingTest {
    private fun test(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    @Test
    fun `listening starts before decoding ends`() = test {
        val listening = CountDownLatch(1)
        val song = listenWhileDecoding(
            Dispatchers.IO,
            decode = { started, _ ->
                started("song")
                "song".takeIf { listening.await(20, TimeUnit.SECONDS) }
            },
            listen = { listening.countDown() }
        )
        assertEquals("song", song)
    }

    @Test
    fun `a busy decoder is not an error`() = test {
        assertNull(listenWhileDecoding<String>(Dispatchers.IO, decode = { _, _ -> null }, listen = { fail("nothing to hear") }))
        // 听到一半解码器被收走时，听的一边不能一直等下去
        assertNull(
            listenWhileDecoding(Dispatchers.IO, decode = { started, _ -> started("song").let { null } }, listen = { awaitCancellation() })
        )
    }

    @Test
    fun `an unreadable file stops the listener`() = test {
        val error = runCatching {
            listenWhileDecoding<String>(
                Dispatchers.IO,
                decode = { started, _ ->
                    started("song")
                    throw IOException("broken file")
                },
                listen = { awaitCancellation() }
            )
        }.exceptionOrNull()
        assertTrue("$error", error is IOException && error.message == "broken file")
    }

    @Test
    fun `a failing model stops the decoder before the song is closed`() = test {
        val decoding = AtomicBoolean()
        val error = runCatching {
            listenWhileDecoding(
                Dispatchers.IO,
                decode = { started, mayContinue ->
                    decoding.set(true)
                    started("song")
                    while (mayContinue()) Thread.sleep(1)
                    Thread.sleep(50)
                    decoding.set(false)
                    null
                },
                listen = { throw IOException("broken model") }
            )
        }.exceptionOrNull()
        assertFalse(decoding.get())
        assertTrue("$error", error is IOException && error.message == "broken model")
    }

    @Test
    fun `a request for the models is noticed before another window is taken`() = test {
        var ready = false
        var wanted = false
        val turns = ListeningTurns(1) { if (ready) 3 else WAIT_FOR_AUDIO }
        val next = async(start = CoroutineStart.UNDISPATCHED) { turns.next { wanted } }
        ready = true
        wanted = true
        turns.onAudio()

        assertNull(next.await())
        // 没领走的窗口还在，模型还回来以后接着听
        assertEquals(ListeningTurn(0, 3), turns.next())
    }

    @Test
    fun `a model that fails while the decoder is taken away is still reported`() = test {
        val listening = CountDownLatch(1)
        val error = runCatching {
            listenWhileDecoding(
                Dispatchers.IO,
                decode = { started, _ ->
                    started("song")
                    listening.await(20, TimeUnit.SECONDS)
                    null
                },
                listen = {
                    listening.countDown()
                    try {
                        awaitCancellation()
                    } finally {
                        throw IOException("broken model")
                    }
                }
            )
        }.exceptionOrNull()
        assertTrue("$error", error is IOException && error.message == "broken model")
    }

    @Test
    fun `cancelling waits for the decoder and stays a cancellation`() = test {
        val decoding = AtomicBoolean()
        val started = CompletableDeferred<Unit>()
        val outcome = CompletableDeferred<Throwable?>()
        val job = launch(Dispatchers.Default) {
            outcome.complete(
                runCatching {
                    listenWhileDecoding(
                        Dispatchers.IO,
                        decode = { start, mayContinue ->
                            decoding.set(true)
                            start("song")
                            started.complete(Unit)
                            while (mayContinue()) Thread.sleep(1)
                            Thread.sleep(50)
                            decoding.set(false)
                            null
                        },
                        listen = { awaitCancellation() }
                    )
                }.exceptionOrNull()
            )
        }
        started.await()
        job.cancelAndJoin()
        assertFalse(decoding.get())
        assertTrue(outcome.await() is CancellationException)
    }

    @Test
    fun `progress can be emitted from the listener`() = test {
        val progress = flow {
            listenWhileDecoding(Dispatchers.IO, decode = { started, _ -> "song".also(started) }, listen = { emit(1); emit(2) })
        }
        assertEquals(listOf(1, 2), progress.toList())
        assertEquals(1, progress.first())
    }

    @Test
    fun `models take turns and wait for more audio`() = test {
        val arrived = AtomicInteger(1)
        val finished = AtomicBoolean()
        val heard = IntArray(2)
        val turns = ListeningTurns(listeners = 2) { listener ->
            when {
                heard[listener] < arrived.get() -> heard[listener]
                finished.get() -> HEARD_EVERYTHING
                else -> WAIT_FOR_AUDIO
            }
        }
        suspend fun hear() = turns.next()?.also { heard[it.listener]++ }

        assertEquals(ListeningTurn(0, 0), hear())
        assertEquals(ListeningTurn(1, 0), hear())
        val waiting = async { hear() }
        repeat(5) { yield() }
        assertFalse(waiting.isCompleted)
        // 送来的声音还不够一个窗口时接着等
        turns.onAudio()
        repeat(5) { yield() }
        assertFalse(waiting.isCompleted)
        arrived.set(2)
        turns.onAudio()
        assertEquals(ListeningTurn(0, 1), waiting.await())
        assertEquals(ListeningTurn(1, 1), hear())
        finished.set(true)
        turns.onAudio()
        assertNull(hear())
    }

    @Test
    fun `waiting ends when someone else needs the models even if decoding is stuck`() = test {
        val needed = AtomicBoolean()
        val turns = ListeningTurns(listeners = 2) { WAIT_FOR_AUDIO }
        val waiting = async { turns.next { needed.get() } }
        repeat(5) { yield() }
        assertFalse(waiting.isCompleted)
        needed.set(true)
        assertNull(waiting.await())
        // 有窗口可以算时不受影响，该不该让出由算完的一方决定
        assertEquals(ListeningTurn(0, 3), ListeningTurns(listeners = 1) { 3 }.next { true })
    }

    @Test
    fun `a model that has fallen behind is caught up`() = test {
        val left = arrayOf(ArrayDeque(listOf(0, 1, 2)), ArrayDeque(listOf(2)))
        val turns = ListeningTurns(listeners = 2) { left[it].removeFirstOrNull() ?: HEARD_EVERYTHING }
        val order = generateSequence { runBlocking { turns.next() } }.toList()
        assertEquals(listOf(0 to 0, 1 to 2, 0 to 1, 0 to 2), order.map { it.listener to it.window })
    }
}
