package moe.ouom.neriplayer.data.sync.runtime.random

import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 随机生成几台设备的编辑、断网、抢先上传和中断，再检查同步必须守住的规则
 *
 * 种子固定，每次跑的都是同一批场景。失败时会打印去掉无关操作后的最短步骤，可以直接写成普通测试
 */
class SyncRandomDevicesTest {
    @Test
    fun `edits of songs reach every device and removed songs stay removed`() =
        verify(listOf(Action.ADD, Action.ADD, Action.ADD, Action.REMOVE, Action.REMOVE, Action.CLEAR, Action.REORDER, Action.REORDER_PLAYLISTS, Action.SYNC, Action.SYNC))

    @Test
    fun `lost upload races and interrupted syncs lose nothing`() =
        verify(listOf(Action.ADD, Action.ADD, Action.REMOVE, Action.SYNC, Action.SYNC_AFTER_LOST_RACE, Action.SYNC_INTERRUPTED))

    @Test
    fun `deleted and renamed playlists do not disturb the rest of the library`() = verify(PLAYLIST_ACTIONS)

    @Test
    fun `two sync targets on the same devices settle on one library`() =
        verify(PLAYLIST_ACTIONS, targets = 2)

    @Test
    fun `song edits reach every device and replaced titles stay replaced`() =
        verify(listOf(Action.ADD, Action.ADD, Action.EDIT_SONG, Action.EDIT_SONG, Action.RESET_SONG, Action.REORDER, Action.REORDER_PLAYLISTS, Action.SYNC, Action.SYNC))

    @Test
    fun `song edits survive lost races and interruptions among all other edits`() =
        verify(Action.entries - setOf(Action.SYNC_UNANSWERED, Action.SYNC_NOT_SENT))

    // 次序每轮都一样时，几台设备的改动才会沿着两个目标互相追赶，打乱次序碰不到
    @Test
    fun `two sync targets settle when every device syncs them in the same order`() =
        verify(PLAYLIST_EDITS, targets = 2, order = SyncOrder.IN_TURN)

    @Test
    fun `two sync targets settle when the devices take turns at every target`() =
        verify(PLAYLIST_EDITS, targets = 2, order = SyncOrder.INTERLEAVED)

    @Test
    fun `one device without the update still settles with the others`() =
        verify(PLAYLIST_EDITS, targets = 2, order = SyncOrder.IN_TURN, outdated = 1)

    private fun verify(
        actions: List<Action>,
        targets: Int = 1,
        order: SyncOrder = SyncOrder.SHUFFLED,
        outdated: Int = 0
    ) = runTest(timeout = 5.minutes) {
        // 换一段种子，不认“轮到过的版本”时，后面这段里有几个场景停不下来
        val first = if (order == SyncOrder.SHUFFLED) 0 else SCENARIOS
        for (seed in first until first + SCENARIOS) {
            val random = Random(seed)
            val devices = random.nextInt(2, 5)
            val steps = randomSteps(random, devices, STEPS, actions)
            val replay: suspend (List<Step>) -> String? = { problem(SyncSimulation(devices, targets, outdated), it, seed, order) }
            if (replay(steps) != null) {
                val shortest = shrink(steps) { replay(it) != null }
                throw AssertionError("seed $seed, $devices devices, $targets targets, $order: ${replay(shortest)}\n${shortest.joinToString(",\n")}")
            }
        }
    }

    /** 返回第一条被违反的规则，全部守住时返回 null */
    private suspend fun problem(simulation: SyncSimulation, steps: List<Step>, seed: Int, order: SyncOrder): String? {
        simulation.run(steps)
        simulation.settle(Random(seed), order)
        val libraries = simulation.devices.map { it.playlists() } + simulation.remotePlaylists()
        val settled = simulation.remoteVersions()
        simulation.settle(Random(if (order == SyncOrder.SHUFFLED) seed + 1 else seed), order)
        return when {
            libraries.map(::shown).distinct().size > 1 -> "devices and targets disagree: ${libraries.map(::shown)}"
            simulation.remoteVersions() != settled -> "uploads never stop although nobody edits"
            else -> contentProblem(simulation, libraries.first())
        }
    }

    private fun contentProblem(simulation: SyncSimulation, library: List<SyncPlaylist>): String? {
        val visible = library.filterNot(SyncPlaylist::isDeleted).map(SyncPlaylist::id).toSet()
        val expected = simulation.expectedPlaylists()
        if (visible != expected) return "playlists are $visible instead of $expected"
        val titles = simulation.returnedTitles(library)
        if (titles.isNotEmpty()) return "replaced titles came back: $titles"
        val returned = simulation.returnedSongs(library)
        if (returned.isNotEmpty()) return "removed songs came back: $returned"
        val missing = simulation.missingSongs(library)
        return if (missing.isEmpty()) null else "songs disappeared: $missing"
    }

    /** 歌单的先后、里面的歌和歌名；两台设备同时改名时各自保留名称等用户决定，所以不比较名称 */
    private fun shown(library: List<SyncPlaylist>): List<Pair<Long, List<Triple<Long, List<SyncCausalToken>, String?>>>> =
        library.filterNot(SyncPlaylist::isDeleted).map { playlist ->
            playlist.id to playlist.songs.map { Triple(it.id, it.syncMembershipTokens, it.customName) }
        }

    @Test
    fun `shrinking keeps only the steps a failure needs`() = runTest {
        val needed = listOf(Step(0, Action.ADD, 0, 1), Step(1, Action.REMOVE, 0, 1))
        val noise = randomSteps(Random(5), 3, 30, listOf(Action.SYNC, Action.RENAME))
        val shortest = shrink(noise.take(9) + needed[0] + noise.drop(9) + needed[1]) { it.containsAll(needed) }
        assertEquals(needed, shortest)
    }

    private companion object {
        val PLAYLIST_ACTIONS = Action.entries - setOf(Action.EDIT_SONG, Action.RESET_SONG)
        const val SCENARIOS = 120
        const val STEPS = 40

        /** 歌单里的改动和拖动歌单，同步多一些，让改动经常只到了其中一个目标 */
        val PLAYLIST_EDITS = listOf(
            Action.ADD, Action.RENAME, Action.REMOVE, Action.REORDER, Action.REORDER_PLAYLISTS, Action.SYNC, Action.SYNC, Action.SYNC
        )
    }
}
