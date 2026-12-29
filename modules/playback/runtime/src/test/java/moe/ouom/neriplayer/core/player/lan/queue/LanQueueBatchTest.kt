package moe.ouom.neriplayer.core.player.lan.queue

import java.security.MessageDigest
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lan.track.lanStreamSessionSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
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

        val batch = LanQueueBatch(listOf(playing, another), queue, "next")

        assertEquals("the playing song is there already", listOf(playing), batch.songs)
        assertTrue("there is nothing to send", batch.edits().isEmpty())
        val waiting = song(1, "")
        assertEquals("a waiting song is replaced by the shorter one and does make room",
            listOf(waiting, another), LanQueueBatch(listOf(waiting, another), queue, "next").songs)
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
                emptyList<SongItem>(), LanQueueBatch(listOf(mine), roomOf(listOf(hostSong)), "end").songs)

            val shared = lanStreamSessionSong(hostSong)
            assertEquals("the host's song itself can still be moved",
                listOf(shared), LanQueueBatch(listOf(shared), roomOf(listOf(track(0), hostSong)), "end").songs)
        } finally { LanPlaybackBinding.isHost = isHost }
    }

    @Test
    fun `a long playlist added to an older host in several tries ends up in its own order`() {
        // 第 3 首和最后一首本来就在队列里，排在别的歌中间
        val before = listOf(0, 903, 700, 999)
        val playlist = List(148) { 902 + it }
        for (placement in listOf("end", "next")) {
            // 下一首播放后面还有别的歌时插不进去，另外有一条测试
            val waiting = if (placement == "end") before else before - 700
            var queue = olderRoom(waiting)
            val counted = List(3) {
                val batch = LanQueueBatch(playlist.map { song(it, "") }, queue, placement)
                assertTrue("the controls wait for ${batch.edits().size} messages", batch.edits().size <= 100)
                queue = olderHost(queue, batch.edits())
                assertEquals("only songs in their place are counted", batch.songs.map { it.id }, queue.idsAfterPlaying().takeLast(batch.songs.size))
                batch.songs.size
            }

            assertEquals(placement, listOf(100, 148, 148), counted)
            assertEquals(placement, ids(waiting - playlist.toSet() + playlist), queue.entries.map { it.track.audioId.toLong() })
            assertTrue("nothing is moved again once all of it is there", LanQueueBatch(playlist.map { song(it, "") }, queue, placement).edits().isEmpty())
        }
    }

    @Test
    fun `playing a long playlist next on an older host keeps the first hundred in order when others wait behind them`() {
        val playlist = List(150) { song(100 + it, "") }
        val first = LanQueueBatch(playlist, olderRoom(listOf(0, 1)), "next")
        val queue = olderHost(olderRoom(listOf(0, 1)), first.edits())
        assertEquals(ids(List(100) { 100 + it } + 1), queue.idsAfterPlaying())
        assertEquals(playlist.take(100), first.songs)

        val again = LanQueueBatch(playlist, queue, "next")
        assertTrue("the host cannot put songs behind them, right after the playing song they would be out of order", again.edits().isEmpty())
        assertEquals("the rest is told as not taken", playlist.take(100), again.songs)
    }

    @Test
    fun `a song that was played already counts for an older host only when it really moves`() {
        // 0 已经放过，正在播放 1，选中 0 和一百首新歌
        val chosen = listOf(song(0, "")) + List(100) { song(100 + it, "") }
        val room = olderRoom(listOf(0, 1)).copy(currentId = "1")
        val batch = LanQueueBatch(chosen, room, "next")

        assertEquals("the played song goes along, the last new one does not", chosen.dropLast(1), batch.songs)
        assertEquals(chosen.dropLast(1).map { it.id }, olderHost(room, batch.edits()).idsAfterPlaying())
    }

    @Test
    fun `adding a longer choice after a shorter one keeps its order on an older host`() {
        for (placement in listOf("end", "next")) {
            val room = olderRoom(listOf(0, 5))
            val short = olderHost(room, LanQueueBatch(listOf(song(11, ""), song(12, "")), room, placement).edits())
            val batch = LanQueueBatch(List(4) { song(11 + it, "") }, short, placement)

            assertEquals(4, batch.songs.size)
            val order = if (placement == "end") listOf(5, 11, 12, 13, 14) else listOf(11, 12, 13, 14, 5)
            assertEquals(placement, ids(order), olderHost(short, batch.edits()).idsAfterPlaying())
        }
    }

    private fun olderRoom(songs: List<Int>) = roomOf(songs.map(::track)).copy(acceptsBatch = false)

    /** 已发布的旧版主控：一条里只有一首歌，队列里已经有就挪第一份 */
    private fun olderHost(queue: LanQueueState, edits: List<LanQueueEdit>): LanQueueState = edits.fold(queue) { state, edit ->
        val track = edit.tracks.single()
        val moved = state.entries.firstOrNull { it.track.stableKey == track.stableKey } ?: LanQueueEntry("new${track.audioId}", track)
        val others = state.entries - moved
        val at = if (edit.placement == "next") others.indexOfFirst { it.id == state.currentId } + 1 else others.size
        state.copy(revision = state.revision + 1, entries = others.take(at) + moved + others.drop(at))
    }

    private fun LanQueueState.idsAfterPlaying(): List<Long> =
        entries.drop(entries.indexOfFirst { it.id == currentId } + 1).map { it.track.audioId.toLong() }

    /** 与 [song] 的编号对应 */
    private fun ids(songs: List<Int>) = songs.map { it + 1L }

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
