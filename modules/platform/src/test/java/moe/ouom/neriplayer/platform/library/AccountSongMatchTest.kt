package moe.ouom.neriplayer.platform.library

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.scoreImportTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSongMatchTest {
    private val queries = mutableListOf<String>()

    private fun song(title: String, artist: String, durationMs: Long = 200_000) =
        SongItem(title.hashCode().toLong(), title, artist, "", 0L, durationMs, null)

    private suspend fun match(wanted: ImportTrackCandidate, answers: (String) -> List<SongItem>) = bestMatch(
        wanted, { query -> queries += query; answers(query) },
        { entry, song -> scoreImportTrack(entry, song.asCandidate()).score }, { it }
    )

    @Test
    fun `the same song is found at once and needs no second search`() = runTest {
        val found = match(ImportTrackCandidate("晴天", "周杰伦", durationMs = 200_000)) {
            listOf(song("晴天 (Live)", "周杰伦"), song("晴天", "周杰伦"), song("晴天", "别人"))
        }

        assertEquals("晴天", found?.song?.name)
        assertEquals("周杰伦", found?.song?.artist)
        assertTrue(checkNotNull(found).sure)
        assertEquals(listOf("晴天 周杰伦"), queries)
    }

    @Test
    fun `an uncertain first search is repeated with a plainer query`() = runTest {
        val found = match(ImportTrackCandidate("晴天 (2003 Remaster)", "周杰伦 / Someone")) { query ->
            if ("Remaster" in query) emptyList() else listOf(song("晴天", "周杰伦"))
        }

        assertEquals(2, queries.size)
        assertEquals("晴天", found?.song?.name)
    }

    @Test
    fun `a video title that names the artist beats the name of the uploader`() = runTest {
        val found = match(ImportTrackCandidate("周杰伦 - 晴天", "音乐搬运工")) { listOf(song("晴天", "周杰伦")) }

        assertTrue(checkNotNull(found).sure)
    }

    @Test
    fun `another song is no match`() = runTest {
        assertNull(match(ImportTrackCandidate("晴天", "周杰伦")) { listOf(song("Completely Different", "Nobody")) })
        assertNull(match(ImportTrackCandidate("晴天", "周杰伦")) { emptyList() })
    }

    @Test
    fun `the closest of several songs is named by its position`() {
        val wanted = ImportTrackCandidate("晴天", "周杰伦", durationMs = 200_000)
        val closest = closestSong(
            wanted, listOf(ImportTrackCandidate("雨天", "孙燕姿"), ImportTrackCandidate("晴天", "周杰伦", durationMs = 201_000))
        )

        assertEquals(1, closest?.index)
        assertTrue(checkNotNull(closest).sure)
        assertFalse(checkNotNull(closestSong(wanted, listOf(ImportTrackCandidate("晴天", "翻唱的人")))).sure)
        assertNull(closestSong(wanted, emptyList()))
        assertNull(closestSong(wanted, listOf(ImportTrackCandidate("Other", "Nobody"))))
    }
}
