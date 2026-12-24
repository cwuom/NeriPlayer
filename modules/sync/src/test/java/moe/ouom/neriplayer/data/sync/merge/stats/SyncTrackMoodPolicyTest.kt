package moe.ouom.neriplayer.data.sync.merge.stats

import moe.ouom.neriplayer.data.model.insight.InsightRevision
import moe.ouom.neriplayer.data.model.sync.SyncTrackMood
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncTrackMoodPolicyTest {
    private val netease = SyncTrackMood("netease", "happy,1000", "流行", 120, "9", InsightRevision.NETEASE)
    private val local = SyncTrackMood("local", "sad,700;calm,300", bpm = 90, revision = InsightRevision.LOCAL)

    @Test
    fun `empty answers are dropped and each source keeps one entry`() {
        val messy = listOf(netease.copy(revision = 1), null, local, netease, local.copy(moods = " "), local.copy(source = ""))
        assertEquals(listOf(local, netease), SyncTrackMoodPolicy.normalize(messy))
        assertEquals(emptyList<SyncTrackMood>(), SyncTrackMoodPolicy.normalize(null))
        val tagsOnly = netease.copy(moods = "")
        assertEquals(listOf(tagsOnly), SyncTrackMoodPolicy.normalize(listOf(tagsOnly)))
        val tempoOnly = local.copy(moods = "")
        assertEquals(listOf(tempoOnly), SyncTrackMoodPolicy.normalize(listOf(tempoOnly, tempoOnly.copy(bpm = 0), tempoOnly.copy(bpm = null))))
    }

    /** 只有写法不同的两条，谁先谁后都要得到同一个结果 */
    @Test
    fun `different spellings of nothing are the same`() {
        val plain = local.copy(bpm = null)
        val spelled = plain.copy(bpm = 0, subject = "")
        for (pair in listOf(listOf(plain, spelled), listOf(spelled, plain))) {
            assertEquals(listOf(plain), SyncTrackMoodPolicy.normalize(pair))
        }
        assertTrue(SyncTrackMoodPolicy.lessons(listOf(plain), listOf(spelled)).isEmpty())
    }

    @Test
    fun `merging keeps both sources and gives the same answer in every order`() {
        val other = local.copy(moods = "angry,1000")
        val expected = listOf(local, netease)
        for ((left, right) in listOf(listOf(local) to listOf(other, netease), listOf(netease, other) to listOf(local))) {
            assertEquals(expected, SyncTrackMoodPolicy.merge(left, right))
        }
        assertEquals(expected, SyncTrackMoodPolicy.merge(expected, expected))
        assertEquals(listOf(other), SyncTrackMoodPolicy.merge(listOf(local.copy(revision = 5)), listOf(other)))
    }

    @Test
    fun `a device learns what it is missing and what beats its own answer`() {
        assertEquals(listOf(local, netease), SyncTrackMoodPolicy.lessons(emptyList(), listOf(netease, local)))
        assertEquals(listOf(local), SyncTrackMoodPolicy.lessons(listOf(local.copy(revision = 5), netease), listOf(local, netease)))
        assertTrue(SyncTrackMoodPolicy.lessons(listOf(local), listOf(local.copy(revision = 5))).isEmpty())
        assertTrue(SyncTrackMoodPolicy.lessons(listOf(local), listOf(local)).isEmpty())
    }

    @Test
    fun `a device leaves alone what it cannot use`() {
        val rematched = netease.copy(subject = "10", moods = "angry,1000")
        assertTrue(SyncTrackMoodPolicy.lessons(listOf(rematched), listOf(netease)).isEmpty())
        val future = listOf(local.copy(revision = InsightRevision.LOCAL + 1), netease.copy(source = "somewhere"))
        assertTrue(SyncTrackMoodPolicy.lessons(emptyList(), future).isEmpty())
    }

    @Test
    fun `merged statistics carry the moods of both devices`() {
        val left = SyncTrackStat(identityKey = "a", id = 1, moods = listOf(local))
        val merged = SyncPlaybackStatsMergePolicy.mergeTrack(left, left.copy(moods = listOf(netease)), 0L)
        assertEquals(listOf(local, netease), merged?.moods)
    }
}
