package moe.ouom.neriplayer.core.download.storage.operation.content

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.storage.commit.ManagedDownloadStorageCommitWriter
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

@RunWith(AndroidJUnit4::class)
class PendingAudioPromotionTest {
    @get:Rule
    val directory = TemporaryFolder()

    private lateinit var files: PendingAudioPromotionTestSupport

    @Before
    fun setUp() {
        files = PendingAudioPromotionTestSupport(directory.root)
    }

    @After
    fun tearDown() {
        ManagedDownloadStorage.directoryAccessForTest().clearTreeDirectoryCache()
    }

    @Test
    fun `staging rejects a stale title and preserves pending metadata through retry`() = with(files) {
        val writer = mock(ManagedDownloadStorageCommitWriter::class.java)
        val content = payload("Song (2).flac")
        val stale = JSONObject(content).put("name", "Earlier title").toString()
        `when`(writer.writeRootText(context, root, stagedFile.name, content, expectedAbsent = true))
            .thenAnswer {
                stagedFile.writeText(stale)
                stagedFile.toStoredEntry()
            }

        assertFalse(stage(core(writer)))

        assertEquals(stale, stagedFile.readText())
        assertEquals(payload("Song.flac"), pendingFile.readText())

        assertTrue(stage(core()))
        assertEquals("Current title", JSONObject(stagedFile.readText()).getString("name"))
        assertEquals(payload("Song.flac"), pendingFile.readText())
    }

    @Test
    fun `retry refreshes the staged name and keeps pending metadata when audio promotion stops`() = runTest {
        with(files) {
            stagedFile.writeText(JSONObject(payload("Song (2).flac")).put("name", "Earlier title").toString())
            val promotion = mock(ManagedDownloadStorageAudioPromotion::class.java)

            val result = finalization(promotion).promoteCoreCommittedPendingAudio(
                context, audio, promotePendingMetadata = true, useDefaultRootWhenDirectoryUriMissing = true
            )

            assertNull(result)
            verify(promotion).promotePendingAudio(context, root, audio, "Song (2).flac")
            assertEquals("Current title", JSONObject(stagedFile.readText()).getString("name"))
            assertFalse(File(root.dir, "Song.flac.npmeta.json").exists())
            assertEquals(payload("Song.flac"), pendingFile.readText())
            assertEquals("audio", audioFile.readText())
        }
    }

    @Test
    fun `pending metadata survives staging until its audio source is released`() = runTest {
        with(files) {
            val core = core()
            assertTrue(stage(core))
            val staged = stagedFile.readText()
            assertEquals("Song (2).flac", JSONObject(staged).getString("audioFileName"))
            assertEquals(payload("Song.flac"), pendingFile.readText())

            core.cleanupPendingCoreMetadataAfterAudioPromotion(context, root, audio, pending)
            assertEquals(payload("Song.flac"), pendingFile.readText())

            assertTrue(audioFile.renameTo(File(root.dir, "Song (2).flac")))
            core.cleanupPendingCoreMetadataAfterAudioPromotion(context, root, audio, pending)
            assertFalse(pendingFile.exists())
            assertEquals(staged, stagedFile.readText())
        }
    }
}
