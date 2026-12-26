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
    fun `deleted and renamed playlists do not disturb the rest of the library`() = verify(Action.entries)

    // 已知的缺口：两台设备同时改了同一个歌单（歌曲先后、名字）、修改时间又被拖动歌单刷成一样时，
    // 固定的同步先后会让改动在两个目标之间来回换，不丢歌，这里的种子没有碰到
    @Test
    fun `two sync targets on the same devices settle on one library`() =
        verify(Action.entries, targets = 2)

    private fun verify(actions: List<Action>, targets: Int = 1) = runTest(timeout = 5.minutes) {
        repeat(SCENARIOS) { seed ->
            val random = Random(seed)
            val devices = random.nextInt(2, 5)
            val steps = randomSteps(random, devices, STEPS, actions)
            if (problem(devices, targets, steps, seed) != null) {
                val shortest = shrink(steps) { problem(devices, targets, it, seed) != null }
                throw AssertionError("seed $seed, $devices devices, $targets targets: ${problem(devices, targets, shortest, seed)}\n${shortest.joinToString(",\n")}")
            }
        }
    }

    /** 返回第一条被违反的规则，全部守住时返回 null */
    private suspend fun problem(devices: Int, targets: Int, steps: List<Step>, seed: Int): String? {
        val simulation = SyncSimulation(devices, targets)
        simulation.run(steps)
        simulation.settle(Random(seed))
        val libraries = simulation.devices.map { it.playlists() }
        val settled = simulation.remoteVersions()
        simulation.settle(Random(seed + 1))
        return when {
            libraries.map(::shown).distinct().size > 1 -> "devices disagree: ${libraries.map(::shown)}"
            simulation.remoteVersions() != settled -> "uploads never stop although nobody edits"
            else -> contentProblem(simulation, libraries.first())
        }
    }

    private fun contentProblem(simulation: SyncSimulation, library: List<SyncPlaylist>): String? {
        val visible = library.filterNot(SyncPlaylist::isDeleted).map(SyncPlaylist::id).toSet()
        val expected = simulation.expectedPlaylists()
        if (visible != expected) return "playlists are $visible instead of $expected"
        val returned = simulation.returnedSongs(library)
        if (returned.isNotEmpty()) return "removed songs came back: $returned"
        val missing = simulation.missingSongs(library)
        return if (missing.isEmpty()) null else "songs disappeared: $missing"
    }

    /** 歌单的先后和里面的歌；两台设备同时改名时各自保留名称等用户决定，所以不比较名称 */
    private fun shown(library: List<SyncPlaylist>): List<Pair<Long, List<Pair<Long, List<SyncCausalToken>>>>> =
        library.filterNot(SyncPlaylist::isDeleted).map { playlist ->
            playlist.id to playlist.songs.map { it.id to it.syncMembershipTokens }
        }

    @Test
    fun `shrinking keeps only the steps a failure needs`() = runTest {
        val needed = listOf(Step(0, Action.ADD, 0, 1), Step(1, Action.REMOVE, 0, 1))
        val noise = randomSteps(Random(5), 3, 30, listOf(Action.SYNC, Action.RENAME))
        val shortest = shrink(noise.take(9) + needed[0] + noise.drop(9) + needed[1]) { it.containsAll(needed) }
        assertEquals(needed, shortest)
    }

    private companion object {
        const val SCENARIOS = 120
        const val STEPS = 40
    }
}
