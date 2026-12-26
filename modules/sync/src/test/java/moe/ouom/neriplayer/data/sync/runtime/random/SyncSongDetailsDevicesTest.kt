package moe.ouom.neriplayer.data.sync.runtime.random

import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** 几台设备各改各的，自定义歌名听真的改过它的那一台，不看歌单时间 */
class SyncSongDetailsDevicesTest {
    @Test
    fun `a title survives a later edit of the playlist on another device`() = runTest {
        val later = listOf(
            Step(1, Action.REORDER_PLAYLISTS, 0, 0),
            Step(1, Action.REORDER, 0, 0),
            Step(1, Action.ADD, 0, 2),
            Step(1, Action.EDIT_SONG, 0, 1),
        )
        for (change in later) {
            val simulation = syncedPair()
            simulation.run(listOf(Step(0, Action.EDIT_SONG, 0, 0), change, SYNC_SECOND))
            settle(simulation)
            assertEquals("after ${change.action}", listOf("title 1", "title 1"), simulation.titles())
        }
    }

    @Test
    fun `a title taken away stays away after a later drag on another device`() = runTest {
        val simulation = syncedPair()
        simulation.run(listOf(Step(0, Action.EDIT_SONG, 0, 0), SYNC_FIRST, SYNC_SECOND))
        assertEquals(listOf("title 1", "title 1"), simulation.titles())
        simulation.run(listOf(Step(0, Action.RESET_SONG, 0, 0), Step(1, Action.REORDER_PLAYLISTS, 0, 0), SYNC_SECOND))
        settle(simulation)
        assertEquals(listOf(null, null), simulation.titles())
    }

    @Test
    fun `two titles for one song settle on the later one whoever syncs first`() = runTest {
        for (first in listOf(SYNC_FIRST, SYNC_SECOND)) {
            val simulation = syncedPair()
            simulation.run(listOf(Step(0, Action.EDIT_SONG, 0, 0), Step(1, Action.EDIT_SONG, 0, 0), first))
            settle(simulation)
            assertEquals(listOf("title 2", "title 2"), simulation.titles())
        }
    }

    // 上传成功、本机却没有写回：已经传上去的歌名要记下，否则随后再改会被当成两边都改过
    @Test
    fun `a title edited again after an interrupted sync survives a later drag`() = runTest {
        for (synced in listOf(true, false)) {
            val simulation = if (synced) syncedPair() else SyncSimulation(deviceCount = 2).apply { run(LIBRARY) }
            simulation.run(listOf(
                Step(0, Action.EDIT_SONG, 0, 0), Step(0, Action.SYNC_INTERRUPTED, 0, 4), Step(0, Action.EDIT_SONG, 0, 0),
                SYNC_SECOND, Step(1, Action.REORDER_PLAYLISTS, 0, 0), SYNC_SECOND
            ))
            settle(simulation)
            assertEquals("synced before: $synced", listOf("title 2", "title 2"), simulation.titles())
        }
    }

    // 上传其实成功了，本机却没等到结果：之后改回原来的歌名或再换一个，都不能被自己传上去的那个盖掉，
    // 别的设备收到以后拖动过歌单也一样
    @Test
    fun `a title edited again after an unanswered upload survives`() = runTest {
        val unanswered = Step(0, Action.SYNC_UNANSWERED, 0, 0)
        val notSent = Step(0, Action.SYNC_NOT_SENT, 0, 0)
        val edit = Step(0, Action.EDIT_SONG, 0, 0)
        val drag = listOf(SYNC_SECOND, Step(1, Action.REORDER_PLAYLISTS, 0, 0), SYNC_SECOND)
        for (last in listOf(edit, Step(0, Action.RESET_SONG, 0, 0))) for (later in listOf(emptyList(), drag)) {
            for (attempts in listOf(listOf(unanswered), listOf(unanswered, notSent), listOf(notSent, unanswered))) {
                val simulation = syncedPair()
                simulation.run(attempts.flatMap { listOf(edit, it) } + last + later)
                val title = if (last == edit) "title ${attempts.size + 1}" else null
                settle(simulation)
                assertEquals("$attempts $last $later", listOf(title, title), simulation.titles())
            }
        }
    }

    // 已知的缺口：一台还没等到上传结果时，另一台收到后又改了同一首歌，这次改动可能被前一台盖回去，
    // 因为它分不清远端是没收到，还是收到后又被改过；所以有设备在等结果时，只让它自己改歌名
    @Test
    fun `replaced titles stay replaced when answers get lost`() = runTest(timeout = 5.minutes) {
        repeat(300) { seed ->
            val random = Random(seed)
            val simulation = SyncSimulation(deviceCount = random.nextInt(2, 4))
            simulation.run(LIBRARY)
            simulation.settle(random)
            val waiting = HashSet<Int>()
            for (step in randomSteps(random, simulation.devices.size, count = 40, SONG_ACTIONS)) {
                when (step.action) {
                    Action.EDIT_SONG, Action.RESET_SONG -> if (waiting.any { it != step.device }) continue
                    Action.SYNC -> waiting -= step.device
                    Action.SYNC_UNANSWERED, Action.SYNC_NOT_SENT -> waiting += step.device
                    else -> Unit
                }
                simulation.run(listOf(step.copy(playlist = 0, song = 0)))
            }
            settle(simulation)
            assertEquals("seed $seed", emptySet<String>(), simulation.returnedTitles(simulation.devices[0].playlists()))
        }
    }

    // 远端始终没有收到，别的设备又改成了另外的歌名：仍算两边都改过，留歌单时间较晚的
    @Test
    fun `an upload that never arrived does not hide an edit from another device`() = runTest {
        val own = Step(0, Action.EDIT_SONG, 0, 0)
        val other = Step(1, Action.EDIT_SONG, 0, 0)
        for (edits in listOf(listOf(own, other), listOf(other, own))) {
            val simulation = syncedPair()
            simulation.run(listOf(own, Step(0, Action.SYNC_NOT_SENT, 0, 0)) + edits + SYNC_SECOND)
            settle(simulation)
            assertEquals(listOf("title 3", "title 3"), simulation.titles())
        }
    }

    // 第一次上传后本机没有写回，歌单名又来自远端：歌名仍要记下
    @Test
    fun `a title is recorded although the playlist name came from another device`() = runTest {
        val simulation = SyncSimulation(deviceCount = 2)
        simulation.run(LIBRARY + SYNC_FIRST + SYNC_SECOND + Step(1, Action.RENAME, 0, 0) + SYNC_SECOND)
        simulation.devices[0].forgetCheckpoint()
        simulation.run(listOf(
            Step(0, Action.EDIT_SONG, 0, 0), Step(0, Action.SYNC_INTERRUPTED, 0, 4), Step(0, Action.EDIT_SONG, 0, 0),
            SYNC_SECOND, Step(1, Action.REORDER_PLAYLISTS, 0, 0), SYNC_SECOND
        ))
        settle(simulation)
        assertEquals(listOf("title 2", "title 2"), simulation.titles())
    }

    // 升级后第一次同步，或另一台还是旧版：听哪边可以看时间，但不能来回上传
    @Test
    fun `devices without a record of song details stop uploading`() = runTest {
        for (outdated in listOf(setOf(0), setOf(1), setOf(0, 1))) for (editor in 0..1) {
            val simulation = syncedPair(outdated)
            // 两台都没有记录时，当作刚好一起更新了
            if (outdated.size == 2) simulation.devices.forEach { it.outdated = false }
            simulation.run(listOf(Step(editor, Action.EDIT_SONG, 0, 0), Step(1 - editor, Action.REORDER_PLAYLISTS, 0, 0), SYNC_SECOND))
            settle(simulation)
        }
    }

    // 自动同步总是先 GitHub 后 WebDAV，两个不同的歌名会沿着两个目标互相追赶
    @Test
    fun `two titles do not chase each other through two sync targets`() = runTest {
        val simulation = SyncSimulation(deviceCount = 2, targetCount = 2)
        simulation.run(LIBRARY)
        syncInOrder(simulation, rounds = 2)
        simulation.run(listOf(
            Step(0, Action.EDIT_SONG, 0, 0), Step(1, Action.EDIT_SONG, 0, 0),
            Step(1, Action.SYNC, 0, 1), Step(1, Action.REORDER_PLAYLISTS, 0, 0)
        ))
        syncInOrder(simulation, rounds = 4)
        val settled = simulation.remoteVersions()
        syncInOrder(simulation, rounds = 4)
        assertEquals(settled, simulation.remoteVersions())
        assertEquals(1, simulation.titles().distinct().size)
    }

    // 自动同步总是按同一个次序同步全部设备和目标；从另一个目标收到的旧歌名可能胜出，所以只要求停得下来、各设备一致
    @Test
    fun `random song edits settle on two sync targets`() = runTest(timeout = 5.minutes) {
        repeat(120) { seed ->
            val random = Random(seed)
            val simulation = SyncSimulation(deviceCount = random.nextInt(2, 4), targetCount = 2)
            simulation.run(LIBRARY)
            syncInOrder(simulation, rounds = 2)
            simulation.run(randomSteps(random, simulation.devices.size, count = 30, SONG_ACTIONS))
            syncInOrder(simulation, rounds = 8)
            val settled = simulation.remoteVersions()
            syncInOrder(simulation, rounds = 4)
            assertEquals("seed $seed: uploads never stop", settled, simulation.remoteVersions())
            val titles = simulation.devices.map { device -> device.playlists().map { list -> list.songs.map { it.id to it.customName } } }
            assertEquals("seed $seed: devices disagree on $titles", 1, titles.distinct().size)
        }
    }

    // 旧版只开了一个目标，其余两台两个都开：时间相同时要和旧版选出同一个，否则会一直来回上传
    @Test
    fun `an outdated device on one target settles with others on two`() = runTest(timeout = 5.minutes) {
        repeat(120) { seed ->
            val random = Random(seed)
            val simulation = SyncSimulation(deviceCount = 3, targetCount = 2)
            simulation.devices[0].outdated = true
            simulation.run(LIBRARY)
            suspend fun syncAll(rounds: Int) = repeat(rounds) {
                for ((index, device) in simulation.devices.withIndex()) for (target in 0..minOf(index, 1)) device.sync(target)
            }
            syncAll(rounds = 2)
            simulation.run(randomSteps(random, simulation.devices.size, count = 30, SONG_ACTIONS)
                .map { if (it.device == 0) it.copy(song = 0) else it })
            syncAll(rounds = 8)
            val settled = simulation.remoteVersions()
            syncAll(rounds = 4)
            assertEquals("seed $seed: uploads never stop", settled, simulation.remoteVersions())
        }
    }

    private suspend fun syncedPair(outdated: Set<Int> = emptySet()): SyncSimulation {
        val simulation = SyncSimulation(deviceCount = 2)
        outdated.forEach { simulation.devices[it].outdated = true }
        simulation.run(LIBRARY + listOf(SYNC_FIRST, SYNC_SECOND, SYNC_FIRST))
        return simulation
    }

    private suspend fun settle(simulation: SyncSimulation) {
        simulation.settle(Random(1))
        val settled = simulation.remoteVersions()
        simulation.settle(Random(2))
        assertEquals("uploads never stop", settled, simulation.remoteVersions())
        assertEquals(1, simulation.titles().distinct().size)
    }

    private suspend fun syncInOrder(simulation: SyncSimulation, rounds: Int) = repeat(rounds) {
        simulation.devices.forEach { device -> for (target in 0..1) device.sync(target) }
    }

    /** 每台设备上第一个歌单里第一首歌的自定义歌名 */
    private fun SyncSimulation.titles(): List<String?> = devices.map { device ->
        val playlist = device.playlists().single { it.id == SyncSimulation.playlistId(0) }
        playlist.songs.single { it.id == SyncSimulation.songId(0) }.customName
    }

    private companion object {
        val SONG_ACTIONS = listOf(
            Action.EDIT_SONG, Action.EDIT_SONG, Action.RESET_SONG, Action.REORDER_PLAYLISTS, Action.SYNC, Action.SYNC,
            Action.SYNC_UNANSWERED, Action.SYNC_NOT_SENT
        )
        val SYNC_FIRST = Step(0, Action.SYNC, 0, 0)
        val SYNC_SECOND = Step(1, Action.SYNC, 0, 0)
        val LIBRARY = listOf(Step(0, Action.ADD, 0, 0), Step(0, Action.ADD, 0, 1), Step(0, Action.ADD, 1, 0))
    }
}
