package moe.ouom.neriplayer.mod.server

import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class EventStreamsTest {
    private var renewed = 0
    private val streams = EventStreams(2) { renewed += 1 }

    private fun InputStream.next(): String = ByteArray(256).let { buffer -> read(buffer, 0, buffer.size).let { if (it < 0) "end" else buffer.decodeToString(0, it) } }

    @Test
    fun onlyTheChannelThatWasPushedHearsIt() {
        val player = checkNotNull(streams.join("player", "start"))
        val lyrics = checkNotNull(streams.join("lyrics", null))
        assertEquals(1, streams.push("player", "two\nlines"))
        assertEquals("data: start\n\n", player.next())
        assertEquals("data: two\ndata: lines\n\n", player.next())
        assertEquals("a first line tells the browser it is connected", ":\n\n", lyrics.next())
        assertEquals("every part gets its own time limit", 3, renewed)
        assertEquals(0, streams.push("nobody", "x"))
    }

    @Test
    fun oneMayLeaveAndAnotherJoin() {
        val first = checkNotNull(streams.join("a", null))
        streams.join("a", null)
        assertNull(streams.join("a", null))
        first.close()
        checkNotNull(streams.join("a", null))
    }

    @Test
    fun whoeverIsNoLongerAllowedInHearsNothing() {
        assertThrows(IllegalStateException::class.java) { streams.join("a", null) { error("the key was renewed") } }
        assertEquals(0, streams.push("a", "x"))
    }

    @Test
    fun someoneWhoDoesNotKeepUpIsDisconnected() {
        val slow = checkNotNull(streams.join("a", "0"))
        val sent = (1..100).sumOf { streams.push("a", "$it") }
        assertEquals(63, sent)
        assertEquals("end", slow.next())
    }

    @Test
    fun droppedStreamsMayComeBackAndClosedOnesMayNot() {
        val stream = checkNotNull(streams.join("a", null))
        streams.drop()
        assertEquals("end", stream.next())
        stream.close()
        checkNotNull(streams.join("a", null))
        streams.close()
        assertNull(streams.join("b", null))
    }
}
