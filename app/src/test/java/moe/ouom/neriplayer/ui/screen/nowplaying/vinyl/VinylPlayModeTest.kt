package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import androidx.media3.common.Player
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingModes
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource
import moe.ouom.neriplayer.ui.screen.nowplaying.PlayerManagerNowPlayingPlaybackSource
import org.junit.Assert.assertEquals
import org.junit.Test

class VinylPlayModeTest {
    private class Recorder : NowPlayingPlaybackSource by PlayerManagerNowPlayingPlaybackSource {
        val calls = mutableListOf<String>()
        override fun setModes(repeatMode: Int?, shuffleEnabled: Boolean?) {
            calls += listOfNotNull(shuffleEnabled?.let { "shuffle $it" }, repeatMode?.let { "repeat $it" }).joinToString(" and ")
        }
        override fun setHeartbeatEnabled(enabled: Boolean) { calls += "heartbeat $enabled" }
    }

    private fun modes(repeat: Int, shuffle: Boolean = false, heartbeat: Boolean = false, available: Boolean = true) =
        NowPlayingModes(repeat, shuffle, heartbeat, available)

    private fun walk(heartbeat: Boolean): List<VinylPlayMode> =
        generateSequence(VinylPlayMode.LIST) { nextVinylPlayMode(it, heartbeat) }.drop(1).take(VinylPlayMode.entries.size).toList()

    @Test
    fun oneKeyWalksThroughEveryModeAndComesBack() {
        assertEquals(
            listOf(VinylPlayMode.ONE, VinylPlayMode.SHUFFLE, VinylPlayMode.HEARTBEAT, VinylPlayMode.ORDER, VinylPlayMode.LIST),
            walk(heartbeat = true)
        )
        assertEquals(
            "without a NetEase login",
            listOf(VinylPlayMode.ONE, VinylPlayMode.SHUFFLE, VinylPlayMode.ORDER, VinylPlayMode.LIST, VinylPlayMode.ONE),
            walk(heartbeat = false)
        )
    }

    @Test
    fun theKeyShowsWhatIsReallyHeard() {
        assertEquals(VinylPlayMode.LIST, vinylPlayMode(modes(Player.REPEAT_MODE_ALL)))
        assertEquals(VinylPlayMode.ORDER, vinylPlayMode(modes(Player.REPEAT_MODE_OFF)))
        assertEquals(VinylPlayMode.SHUFFLE, vinylPlayMode(modes(Player.REPEAT_MODE_OFF, shuffle = true)))
        assertEquals("one song over and over", VinylPlayMode.ONE, vinylPlayMode(modes(Player.REPEAT_MODE_ONE, shuffle = true)))
        assertEquals("also with heartbeat on", VinylPlayMode.ONE, vinylPlayMode(modes(Player.REPEAT_MODE_ONE, heartbeat = true)))
        assertEquals(VinylPlayMode.HEARTBEAT, vinylPlayMode(modes(Player.REPEAT_MODE_OFF, heartbeat = true)))
        assertEquals("heartbeat left on without a login", VinylPlayMode.ORDER, vinylPlayMode(modes(Player.REPEAT_MODE_OFF, heartbeat = true, available = false)))
    }

    @Test
    fun onlyWhatDiffersIsChangedAndAllOfItAtOnce() {
        fun calls(target: VinylPlayMode, now: NowPlayingModes) = Recorder().also { it.applyVinylPlayMode(target, now) }.calls

        assertEquals(listOf("repeat 1"), calls(VinylPlayMode.ONE, modes(Player.REPEAT_MODE_ALL)))
        assertEquals(listOf("shuffle true and repeat 2"), calls(VinylPlayMode.SHUFFLE, modes(Player.REPEAT_MODE_ONE)))
        assertEquals(listOf("shuffle false", "heartbeat true"), calls(VinylPlayMode.HEARTBEAT, modes(Player.REPEAT_MODE_ALL, shuffle = true)))
        assertEquals(listOf("heartbeat false", "repeat 0"), calls(VinylPlayMode.ORDER, modes(Player.REPEAT_MODE_ALL, heartbeat = true)))
        assertEquals(listOf("shuffle false and repeat 0"), calls(VinylPlayMode.ORDER, modes(Player.REPEAT_MODE_ALL, shuffle = true)))
        assertEquals(listOf("shuffle false and repeat 2", "heartbeat true"),
            calls(VinylPlayMode.HEARTBEAT, modes(Player.REPEAT_MODE_ONE, shuffle = true)))
        assertEquals(emptyList<String>(), calls(VinylPlayMode.LIST, modes(Player.REPEAT_MODE_ALL)))
    }

    /** 看到的还是列表循环时，房间里已经有人开了随机。只发「单曲循环」的话，随机就一直偷偷开着 */
    @Test
    fun aRoomGetsTheWholeModeEvenIfSomeoneElseJustChangedTheOtherHalf() {
        val seen = modes(Player.REPEAT_MODE_ALL)
        val calls = Recorder().also { it.applyVinylPlayMode(VinylPlayMode.ONE, seen, inRoom = true) }.calls
        assertEquals(listOf("shuffle false and repeat 1"), calls)
        val back = Recorder().also { it.applyVinylPlayMode(VinylPlayMode.SHUFFLE, seen, inRoom = true) }.calls
        assertEquals(listOf("shuffle true and repeat 2"), back)
    }

    @Test
    fun everyStepEndsInTheModeItAskedFor() {
        // 从封面样式带过来的，两个都开着
        var now = modes(Player.REPEAT_MODE_ONE, heartbeat = true)
        repeat(12) {
            val target = nextVinylPlayMode(vinylPlayMode(now), heartbeatAvailable = true)
            val calls = Recorder().also { it.applyVinylPlayMode(target, now) }.calls
            calls.flatMap { it.split(" and ") }.forEach { call ->
                val value = call.substringAfter(' ')
                now = when (call.substringBefore(' ')) {
                    "repeat" -> now.copy(repeatMode = value.toInt())
                    "shuffle" -> now.copy(shuffleEnabled = value.toBoolean())
                    else -> now.copy(heartbeatEnabled = value.toBoolean())
                }
            }
            assertEquals(target, vinylPlayMode(now))
        }
    }
}
