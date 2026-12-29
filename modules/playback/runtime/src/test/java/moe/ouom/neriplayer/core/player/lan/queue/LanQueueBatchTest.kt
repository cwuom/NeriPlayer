package moe.ouom.neriplayer.core.player.lan.queue

import java.security.MessageDigest
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lan.track.lanStreamSessionSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.core.LanQueueCapacity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanQueueBatchTest {
    @Test
    fun `the playing song makes no room for others, the room keeps it as it is`() {
        val queue = fullRoom()
        val playing = song(0, "")
        val another = song(9_000, "")

        val batch = LanQueueBatch(listOf(playing, another), queue)

        assertEquals("the playing song is there already", listOf(playing), batch.songs)
        assertTrue("there is nothing to send", batch.edits("next").isEmpty())
        val waiting = song(1, "")
        assertEquals("a waiting song is replaced by the shorter one and does make room",
            listOf(waiting, another), LanQueueBatch(listOf(waiting, another), queue).songs)
    }

    @Test
    fun `a member's own song is not taken for a different song of the host with the same media library number`() {
        val address = "content://media/external/audio/media/42"
        // 已发布的房主把地址直接算成编号
        val id = MessageDigest.getInstance("SHA-256").digest(address.toByteArray()).toHexString()
        val hostSong = ListenTogetherTrack("local:$id", "local", id, name = "Host song", artist = "Host")
        val mine = SongItem(42, "My song", "Me", "", 0, 120_000, null, mediaUri = address)
        val isHost = LanPlaybackBinding.isHost
        try {
            LanPlaybackBinding.isHost = { false }

            assertEquals("the room would show my title and play the host's file",
                emptyList<SongItem>(), LanQueueBatch(listOf(mine), roomOf(listOf(hostSong))).songs)

            val shared = lanStreamSessionSong(hostSong)
            assertEquals("the host's song itself can still be moved",
                listOf(shared), LanQueueBatch(listOf(shared), roomOf(listOf(track(0), hostSong))).songs)
        } finally { LanPlaybackBinding.isHost = isHost }
    }

    /** 塞到一首短的也放不下为止，正在播放的是第一首，它的信息很长 */
    private fun fullRoom(): LanQueueState {
        var queue = LanQueueState()
        for (candidates in listOf(List(1_500) { song(it, LONG) }, List(50) { song(3_000 + it, "") })) {
            val tracks = candidates.map { requireNotNull(LanPlaybackBinding.track(it)) }
            while (true) {
                val queued = queue.entries.map { it.track }
                val more = LanQueueCapacity.fitting(queue, tracks - queued.toSet())
                if (more.isEmpty()) break
                queue = roomOf(queued + more)
            }
        }
        return queue
    }

    private fun roomOf(tracks: List<ListenTogetherTrack>) = LanQueueState(
        revision = 1, entries = tracks.mapIndexed { index, track -> LanQueueEntry(index.toString(36), track) },
        currentId = "0", acceptsBatch = true
    )

    private fun track(id: Int) = requireNotNull(LanPlaybackBinding.track(song(id, "")))

    private fun song(id: Int, text: String) =
        SongItem(id + 1L, "Song $id$text", "Artist$text", "Album$text", 0, 120_000, null, channelId = "netease", audioId = "${id + 1}")

    private companion object {
        val LONG = "x".repeat(490)
    }
}
