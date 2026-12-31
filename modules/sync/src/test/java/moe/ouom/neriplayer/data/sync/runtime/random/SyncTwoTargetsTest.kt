package moe.ouom.neriplayer.data.sync.runtime.random

import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 两台设备都开着 GitHub 和 WebDAV，其中一次同步只到了一个目标。
 *
 * 从一个目标收到的内容，在另一个目标看来像是本机的改动；几个版本沿着两个目标互相覆盖时，
 * 必须能认出来并停下，不能每轮都上传
 */
class SyncTwoTargetsTest {
    @Test
    fun `new names do not chase each other after one of them missed a target`() = verify(
        Step(1, Action.RENAME, 0, 2), Step(1, Action.SYNC, 0, GITHUB), Step(1, Action.RENAME, 0, 3), Step(1, Action.SYNC, 0, WEBDAV),
        Step(0, Action.SYNC, 0, WEBDAV), Step(0, Action.RENAME, 0, 2)
    )

    @Test
    fun `new names do not chase each other when the devices overlap`() = verify(
        Step(0, Action.RENAME, 0, 0), Step(0, Action.SYNC, 0, GITHUB), Step(0, Action.RENAME, 0, 2), Step(0, Action.SYNC, 0, WEBDAV),
        Step(1, Action.SYNC, 0, WEBDAV), Step(1, Action.RENAME, 0, 1)
    )

    @Test
    fun `song orders do not chase each other after one of them missed a target`() = verify(
        Step(1, Action.REORDER, 0, 0), Step(1, Action.SYNC, 0, WEBDAV), Step(0, Action.REORDER, 0, 0), Step(1, Action.REORDER_PLAYLISTS, 0, 0)
    )

    @Test
    fun `song orders do not chase each other when the devices overlap`() = verify(
        Step(0, Action.REORDER, 0, 0), Step(0, Action.SYNC, 0, GITHUB), Step(0, Action.REORDER_PLAYLISTS, 0, 0),
        Step(1, Action.REORDER, 0, 0), Step(0, Action.REORDER_PLAYLISTS, 0, 0)
    )

    private fun verify(vararg edits: Step) = runTest {
        for (order in listOf(SyncOrder.IN_TURN, SyncOrder.INTERLEAVED)) for (seed in 0 until INTERLEAVINGS) {
            val simulation = SyncSimulation(deviceCount = 2, targetCount = 2)
            simulation.run(SYNCED + edits)
            simulation.settle(Random(seed), order)
            val settled = simulation.remoteVersions()
            simulation.settle(Random(seed), order)

            assertEquals("$order $seed: nobody edits, so nothing may be uploaded", settled, simulation.remoteVersions())
            val libraries = simulation.devices.map { it.playlists() } + simulation.remotePlaylists()
            assertEquals("$order $seed: $libraries", 1, libraries.map(::shown).distinct().size)
            val active = libraries.first().filterNot(SyncPlaylist::isDeleted)
            assertEquals(simulation.expectedPlaylists(), active.map { it.id }.toSet())
            assertTrue(simulation.missingSongs(active).isEmpty())
            val expectedOrder = if (edits.any { it.action == Action.REORDER }) listOf(2L, 1L, 3L) else listOf(3L, 2L, 1L)
            assertEquals(expectedOrder, active.single { it.id == SyncSimulation.playlistId(0) }.songs.map { it.id })
        }
    }

    /** 第一个目标合并以后，歌单时间会变得和第二个目标一样，这时改回旧名仍然是真的改动 */
    @Test
    fun `renaming back reaches both targets although another device drags playlists later`() = runTest {
        val simulation = SyncSimulation(deviceCount = 2, targetCount = 2)
        val (first, second) = simulation.devices
        simulation.run(SYNCED)
        repeat(2) {
            for (name in listOf(1, 4)) {
                simulation.run(listOf(Step(0, Action.RENAME, 0, name)))
                simulation.settle(Random(0), SyncOrder.IN_TURN)
            }
        }

        simulation.run(listOf(Step(0, Action.RENAME, 0, 1), Step(1, Action.REORDER_PLAYLISTS, 0, 0)))
        repeat(2) { listOf(second, first).forEach { device -> repeat(2) { device.sync(it) } } }
        for (library in simulation.devices.map { it.playlists() } + simulation.remotePlaylists()) {
            assertEquals("device-0 renamed 1", library.first { it.id == SyncSimulation.playlistId(0) }.name)
        }
    }

    private fun shown(library: List<SyncPlaylist>) = library.filterNot(SyncPlaylist::isDeleted)
        .map { playlist -> Triple(playlist.id, playlist.name, playlist.songs.map { it.id to it.addedAt }) }

    private companion object {
        const val GITHUB = 0
        const val WEBDAV = 1
        const val INTERLEAVINGS = 12

        /** 两个歌单在两台设备和两个目标上都已经一样 */
        val SYNCED = listOf(
            Step(0, Action.ADD, 0, 0), Step(0, Action.ADD, 0, 1), Step(0, Action.ADD, 0, 2), Step(0, Action.ADD, 1, 0),
            Step(0, Action.SYNC, 0, GITHUB), Step(0, Action.SYNC, 0, WEBDAV), Step(1, Action.SYNC, 0, GITHUB), Step(1, Action.SYNC, 0, WEBDAV)
        )
    }
}
