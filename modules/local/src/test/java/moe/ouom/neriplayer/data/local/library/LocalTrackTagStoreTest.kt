package moe.ouom.neriplayer.data.local.library

import java.io.File
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import moe.ouom.neriplayer.platform.netease.mapping.NeteaseAlbumPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalTrackTagStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val full = LocalTrackTagRecord(
        LocalTrackTags(trackNumber = 3, discNumber = 2, year = 2020, albumArtist = "ヨルシカ", directory = "/a/b", albumMissing = true),
        modifiedAtMs = 1_700_000_000_000L,
        placement = NeteaseAlbumPlacement("幻燈", "ヨルシカ", trackNumber = 3, discNumber = 1)
    )
    private val empty = LocalTrackTagRecord(LocalTrackTags())
    private val unnumbered = empty.copy(placement = NeteaseAlbumPlacement("", null, null, null))

    @Test
    fun `records survive an encode decode round trip`() {
        val records = mapOf("/music/a.flac" to full, "content://media/1" to empty, "/music/b.flac" to unnumbered)

        assertEquals(records, decodeRecords(encodeRecords(records)))
    }

    @Test
    fun `records from before the catalog lookup still have to be looked up`() {
        val record = decodeRecords("""{"v":1,"e":{"a":[3,2,2020,"A",null,5,false]}}""").getValue("a")

        assertEquals(LocalTrackTagRecord(LocalTrackTags(3, 2, 2020, "A"), modifiedAtMs = 5L), record)
    }

    @Test
    fun `records written by another format version are discarded`() {
        assertTrue(decodeRecords("""{"v":99,"e":{"a":[1,1,1,null,null,null]}}""").isEmpty())
    }

    @Test
    fun `persisted records are loaded by a new store`() = runTest {
        val file = File(temporaryFolder.root, "tags.json")
        val song = localSong("/storage/emulated/0/Music/a.flac")
        val key = localTrackTagKey(song)!!
        LocalTrackTagStore(file).apply {
            ensureLoaded()
            putAll(mapOf(key to full))
            persist()
        }

        val reopened = LocalTrackTagStore(file)
        assertNull(reopened.tagsFor(song))
        reopened.ensureLoaded()
        assertEquals(full.tags, reopened.tagsFor(song))
    }

    @Test
    fun `retainOnly drops records of files that left the library`() = runTest {
        val store = LocalTrackTagStore(File(temporaryFolder.root, "tags.json"))
        store.ensureLoaded()
        store.putAll(mapOf("a" to full, "b" to empty))

        store.retainOnly(setOf("b"))

        assertEquals(setOf("b"), store.records.value.keys)
    }
}
