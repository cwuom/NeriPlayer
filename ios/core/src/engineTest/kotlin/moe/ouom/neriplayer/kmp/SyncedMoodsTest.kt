package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.insight.InsightRevision
import moe.ouom.neriplayer.data.model.sync.SyncTrackMood
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.kmp.insight.SongInsights
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.netease.NeteaseSongFacts
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.kmp.playback.ListeningSession

/** 其他设备认出来的情绪，跟着听歌统计到这台设备 */
class SyncedMoodsTest {
    private var time = 1_790_000_000_000L
    private val clock = { time++ }
    private val local = SyncTrackMood("local", "sad,700;calm,300", bpm = 90, revision = InsightRevision.LOCAL)

    private fun netease(subject: String) = SyncTrackMood("netease", "happy,1000", "流行", 120, subject, InsightRevision.NETEASE)

    private fun Device.insights() = SongInsights(
        context, listening, NeteaseSongFacts(NeteaseTransport(FakeHttp { error("同步来的情绪不用再问平台") }))
    ) { _, _ -> emptyList() }

    private suspend fun Device.hear(vararg songs: Song) = songs.forEach { listening.record(it, 60_000, ListeningSession()) }

    private suspend fun Device.tracks(): List<SyncTrackStat> = sync.snapshot().use { dataset ->
        val cursor = dataset.playback.openTracks()
        try { cursor.nextPage() } finally { cursor.close() }
    }

    private suspend fun Device.sendTo(other: Device, change: (SyncTrackStat) -> SyncTrackStat = { it }) {
        val stats = tracks().map(change)
        other.sync.restoreStatistics(stats, emptyList(), 0)
    }

    @Test
    fun moodsArriveWithTheStatisticsAndTravelOn() = runTest {
        val phone = Device("手机", clock)
        val tablet = Device("平板", clock)
        val video = song("BV1GJ411x7h7", platform = Platform.BILIBILI)
        phone.hear(song("1"), video)
        phone.sendTo(tablet) { it.copy(moods = listOf(local, netease(if (it.id == 1L) "1" else "77"))) }

        val insights = tablet.insights()
        for (song in listOf(song("1"), video)) {
            val found = assertNotNull(insights.stored(song, 0))
            assertEquals("happy", found.moods.first().mood)
            assertTrue(found.usesPlatform && "流行" in found.tags)
        }
        assertEquals(2, insights.report(null).analyzedSongs)
        // 再传给第三台，内容不变；重复合并也不变
        val sent = tablet.tracks()
        assertEquals(setOf(listOf(local, netease("1")), listOf(local, netease("77"))), sent.map { it.moods }.toSet())
        tablet.sendTo(tablet)
        assertEquals(sent, tablet.tracks())
    }

    /** 用户在另一台设备上给这首歌换了匹配，那边的结论说的不是这首 */
    @Test
    fun anAnswerAboutAnotherSongIsOnlyPassedOn() = runTest {
        val phone = Device("手机", clock)
        val tablet = Device("平板", clock)
        phone.hear(song("1"))
        phone.sendTo(tablet) { it.copy(moods = listOf(netease("99"))) }
        assertNull(tablet.insights().stored(song("1"), 0))
        assertEquals(listOf(netease("99")), tablet.tracks().single().moods)
    }
}
