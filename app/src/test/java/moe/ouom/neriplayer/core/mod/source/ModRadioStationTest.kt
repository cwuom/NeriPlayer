package moe.ouom.neriplayer.core.mod.source

import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.core.roaming.RoamingPlayerPort
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.source.ModRadio
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.screen.mod.source.toggle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

@OptIn(ExperimentalCoroutinesApi::class)
class ModRadioStationTest {
    private var mod: InstalledMod? = InstalledMod(ModManifest("a.b", ModKind.Neri, "Demo"), "", accountName = "me")
    private var offline = false
    private var next = 1
    private val asked = mutableListOf<Pair<String?, List<String>>>()
    private val failures = mutableListOf<String>()
    private val port = Port()
    private val manager = mock(ModManager::class.java, Answer { call -> mod.takeIf { call.method.name == "find" } })
    private val radio = mock(ModRadio::class.java, Answer { call ->
        when (call.method.name) {
            "canStart" -> mod != null
            "next" -> {
                if (offline) throw IOException("offline")
                @Suppress("UNCHECKED_CAST")
                asked += (call.arguments[1] as SongItem?)?.name to (call.arguments[2] as List<SongItem>).map { it.name }
                List(3) { song("${next++}") }
            }
            else -> null
        }
    })
    private val seeded = ModRadioMode("a.b", song("seed"))

    private class Port : RoamingPlayerPort {
        override val queue = MutableStateFlow<List<SongItem>>(emptyList())
        override val currentSong = MutableStateFlow<SongItem?>(null)
        override val pendingStartConfirmation = MutableStateFlow<Any?>(null)
        override var dislikes: PlaybackDislikes? = null
        override fun accountKey(): String? = throw AssertionError("the account of a built-in platform has nothing to do with it")
        override fun turnOffHeartbeat() = Unit
        override fun append(songs: List<SongItem>): Boolean {
            queue.value += songs
            return true
        }

        override fun play(songs: List<SongItem>) {
            queue.value = songs
            currentSong.value = songs.first()
        }
    }

    private fun song(name: String) = with(ModSongRef("a.b", name)) {
        SongItem(numericId, name, "", "", 0, 0, null, channelId = ModSongRef.CHANNEL, audioId = audioId)
    }

    private fun TestScope.station() =
        ModRadioStation(manager, radio, port, backgroundScope) { mode, failure, _ -> failures += "${mode.modId} $failure" }

    @Test
    fun theSourceKeepsChoosingSongs() = runTest {
        port.queue.value = listOf(SongItem(5, "from elsewhere", "", "", 0, 0, null))
        val station = station()
        assertTrue(station.canStart(seeded))
        station.start(seeded)
        runCurrent()
        assertEquals("what played before the radio is none of its business", "seed" to emptyList<String>(), asked.first())
        assertEquals("the songs of this round are told", "seed" to listOf("1", "2", "3"), asked[1])
        assertEquals(seeded, station.state.value.mode)
        assertEquals(6, port.queue.value.size)
    }

    /** 模组停自己还没开播的，不能连带停掉用户正在听的另一个音源 */
    @Test
    fun stoppingARadioThatHasNotStartedLeavesTheOneThatPlays() = runTest {
        val station = station()
        val other = ModRadioMode("c.d")
        station.start(other)
        runCurrent()
        station.start(seeded)
        station.stopOf("x.y")
        assertEquals("only the one being started is shown", ModRadioState(seeded, starting = true), station.state.value)
        station.stopOf("a.b")
        assertEquals(ModRadioState(other), station.state.value)
        val songs = port.queue.value.size
        port.currentSong.value = port.queue.value.last()
        runCurrent()
        assertTrue("it goes on choosing songs", port.queue.value.size > songs)

        station.start(ModRadioMode("c.d", song("seed")))
        station.stopOf("c.d")
        assertEquals("both were its own", ModRadioState(), station.state.value)
    }

    /** 换台时旧的那个说过不放了，新的没开起来也不能再把它接回来 */
    @Test
    fun aRadioStoppedWhileAnotherStartsDoesNotComeBack() = runTest {
        val station = station()
        val other = ModRadioMode("c.d")
        for (stopped in listOf(false, true)) {
            offline = false
            assertTrue(station.start(other))
            runCurrent()
            offline = true
            station.start(seeded)
            if (stopped) station.stopOf("c.d")
            assertEquals(ModRadioState(seeded, starting = true), station.state.value)
            runCurrent()
            assertEquals("stopped: $stopped", ModRadioState(other.takeUnless { stopped }), station.state.value)
        }
    }

    /** 新的没开起来，旧的接着放时，再出问题说的是旧的那个 */
    @Test
    fun aFailureNamesTheRadioItBelongsTo() = runTest {
        val disliked = (4..60).map { DislikeEntry(HeartbeatSongIdentity.identityKey(song("$it")), DislikeKind.SONG, permanent = true) }
        port.dislikes = PlaybackDislikes(
            MutableStateFlow(disliked), MutableStateFlow(true), backgroundScope, record = { _, _ -> emptyList() },
            queueIsShared = { false }, onReleased = { _, _ -> }, nowMs = { 0L }
        )
        val station = station()
        station.start(ModRadioMode("c.d"))
        runCurrent()
        offline = true
        station.start(seeded)
        runCurrent()
        assertEquals(listOf("a.b START_FAILED"), failures)

        offline = false
        port.currentSong.value = port.queue.value.last()
        runCurrent()
        assertEquals(listOf("a.b START_FAILED", "c.d ALL_DISLIKED"), failures)
    }

    @Test
    fun playingSomethingElseEndsIt() = runTest {
        val station = station()
        station.start(ModRadioMode("a.b"))
        runCurrent()
        port.play(listOf(SongItem(5, "x", "", "", 0, 0, null)))
        runCurrent()
        assertNull(station.state.value.mode)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aModThatIsGoneGetsNoMoreCalls() = runTest {
        val station = station()
        station.start(seeded)
        runCurrent()
        mod = null
        port.currentSong.value = port.queue.value.last()
        runCurrent()
        assertNull(station.state.value.mode)
        assertEquals(6, port.queue.value.size)
        assertFalse(station.canStart(seeded))
    }

    /** 收回播放控制以后，脚本打开的漫游不能再动播放队列，用户自己点开的不受影响 */
    @Test
    fun aRadioOpenedByTheScriptEndsWithItsPermission() = runTest {
        val before = listOf(SongItem(5, "from elsewhere", "", "", 0, 0, null))
        port.queue.value = before
        val station = station()
        val allowed = checkNotNull(mod).let { it.copy(manifest = it.manifest.copy(permissions = listOf("player.control")), grants = setOf("player.control")) }
        station.start(seeded.copy(byScript = true))
        assertNull("it was never allowed to", station.state.value.mode)
        assertFalse(station.start(seeded.copy(byScript = true)))
        mod = allowed
        station.start(seeded.copy(byScript = true))
        assertTrue(station.state.value.starting)
        mod = allowed.copy(grants = emptySet())
        runCurrent()
        assertEquals("the songs came after the permission was gone", before, port.queue.value)
        assertNull(station.state.value.mode)
        assertTrue(failures.isEmpty())
        station.start(seeded)
        runCurrent()
        assertEquals(seeded, station.state.value.mode)
    }

    /** 昵称一样也可能是另一个人，不能把上一个人听过的歌说给它 */
    @Test
    fun signingInAgainEndsItEvenWithTheSameName() = runTest {
        mod = mod!!.copy(accountName = "me", signedInAt = 1L)
        val station = station()
        station.start(seeded)
        runCurrent()
        val rounds = asked.size
        mod = mod!!.copy(accountAt = 9L)
        assertEquals("a renewed session goes on", seeded, station.state.value.mode)
        mod = mod!!.copy(signedInAt = 2L)
        port.currentSong.value = port.queue.value.last()
        runCurrent()
        assertNull(station.state.value.mode)
        assertEquals(rounds, asked.size)
    }

    @Test
    fun aFailureNamesTheSource() = runTest {
        offline = true
        val station = station()
        station.start(seeded)
        runCurrent()
        assertEquals(listOf("a.b START_FAILED"), failures)
        assertNull(station.state.value.mode)
    }

    @Test
    fun theSameButtonStartsAndStops() = runTest {
        val station = station()
        station.toggle(seeded, playing = false)
        runCurrent()
        assertEquals(seeded, station.state.value.mode)
        station.toggle(seeded, playing = true)
        assertNull(station.state.value.mode)
    }
}
