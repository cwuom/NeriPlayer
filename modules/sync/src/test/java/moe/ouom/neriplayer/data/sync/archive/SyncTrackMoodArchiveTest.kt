package moe.ouom.neriplayer.data.sync.archive

import java.io.File
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.insight.InsightRevision
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncTrackMood
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.merge.dataset.SyncDatasetMerger
import moe.ouom.neriplayer.data.sync.merge.engine.SyncDataMerger
import moe.ouom.neriplayer.data.sync.merge.engine.TestSyncMergeHost
import moe.ouom.neriplayer.data.sync.runtime.dataset.readForTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 情绪跟着收听统计写进归档、合并，并且各台设备最后停在同一份 */
class SyncTrackMoodArchiveTest {
    @get:Rule val temporary = TemporaryFolder()

    private val local = SyncTrackMood("local", "sad,700;calm,300", bpm = 90, revision = InsightRevision.LOCAL)
    private val netease = SyncTrackMood("netease", "happy,1000", "流行\n电子", 120, "9", 2)

    private fun library(vararg moods: Pair<Int, List<SyncTrackMood>>): SyncData {
        val known = moods.toMap()
        return SyncData(deviceId = "fixture", deviceName = "fixture", lastModified = 1_700_000_000_000, playbackStats = (100..699).map {
            SyncTrackStat(identityKey = "track-$it", id = it.toLong(), name = "歌曲$it", playCount = 3, totalListenMs = 90_000,
                firstPlayedAt = 100, lastPlayedAt = 200, moods = known[it].orEmpty())
        })
    }

    @Test fun moodsSurviveTheArchive() = runBlocking {
        val data = library(100 to listOf(local, netease), 699 to listOf(netease))
        val files = export(data)
        val restored = SyncArchiveRepository(temporary.newFolder()).read(files.getValue(SyncArchiveRepository.MANIFEST_FILE_NAME)) {
            Result.success(files.getValue(it))
        }.getOrThrow()
        assertEquals(data.playbackStats, restored.playbackStats)
        val destination = System.getenv("NERI_CODEC_FIXTURE_DIR") ?: return@runBlocking
        val directory = File(destination, "v5-moods").apply { deleteRecursively(); mkdirs() }
        files.forEach { (path, bytes) -> File(directory, path).writeBytes(bytes) }
    }

    @Test fun twoDevicesEndUpWithTheSameMoodsAndThenStayQuiet() = runBlocking {
        val store = FileSyncPlaybackDatasetStore(temporary.newFolder())
        val merger = SyncDatasetMerger(SyncDataMerger(TestSyncMergeHost()) { 100L }, store)
        val other = local.copy(moods = "angry,1000")
        val phone = library(100 to listOf(local), 200 to listOf(netease))
        val tablet = library(100 to listOf(other), 300 to listOf(local))
        store.fromLegacy(phone).use { mine -> store.fromLegacy(tablet).use { remote ->
            merger.merge(mine, remote, 0L).dataset.use { merged ->
                val moods = merged.readForTest().playbackStats.filter { it.moods.isNotEmpty() }.associate { it.id to it.moods }
                assertEquals(mapOf(100L to listOf(local), 200L to listOf(netease), 300L to listOf(local)), moods)
                assertTrue(merger.changed(remote, merged, false))
                assertTrue(merged.playbackOffersMoods)
                merger.merge(remote, merged, 0L).dataset.use { again ->
                    assertFalse("the tablet must not rewrite what the phone settled", merger.changed(merged, again, false))
                    assertTrue(again.playbackOffersMoods)
                }
                merger.merge(merged, merged, 0L).dataset.use { settled ->
                    assertFalse(merger.changed(merged, settled, false))
                    assertTrue(settled.playbackMatchesCaptured)
                    assertFalse(settled.playbackOffersMoods)
                }
            }
        } }
    }

    /** 不能记下的结论留在归档里，既不重写归档，也不每次都重新应用一遍 */
    @Test fun moodsThisVersionCannotUseAreCarriedWithoutRepeatedWork() = runBlocking {
        val store = FileSyncPlaybackDatasetStore(temporary.newFolder())
        val merger = SyncDatasetMerger(SyncDataMerger(TestSyncMergeHost()) { 100L }, store)
        val newer = library(100 to listOf(local.copy(revision = InsightRevision.LOCAL + 1)))
        store.fromLegacy(library(100 to listOf(local))).use { mine -> store.fromLegacy(newer).use { remote ->
            merger.merge(mine, remote, 0L).dataset.use { merged ->
                assertEquals(newer.playbackStats, merged.readForTest().playbackStats)
                assertFalse(merger.changed(remote, merged, false))
                assertTrue(merged.playbackMatchesCaptured)
                assertFalse(merged.playbackOffersMoods)
            }
        } }
    }

    /** 只多了情绪时，统计不必重写一遍 */
    @Test fun moodsAloneDoNotRewriteTheStatistics() = runBlocking {
        val store = FileSyncPlaybackDatasetStore(temporary.newFolder())
        val merger = SyncDatasetMerger(SyncDataMerger(TestSyncMergeHost()) { 100L }, store)
        store.fromLegacy(library()).use { mine -> store.fromLegacy(library(100 to listOf(local))).use { remote ->
            merger.merge(mine, remote, 0L).dataset.use { merged ->
                assertTrue(merged.playbackMatchesCaptured)
                assertTrue(merged.playbackOffersMoods)
            }
        } }
    }

    private suspend fun export(data: SyncData): Map<String, ByteArray> {
        val repository = SyncArchiveRepository(temporary.newFolder())
        return repository.playbackDatasets.fromLegacy(data).use { dataset ->
            repository.prepareV5(dataset).use { prepared ->
                prepared.objects.associate { it.path to it.content } + (SyncArchiveRepository.MANIFEST_FILE_NAME to prepared.content)
            }
        }
    }
}
