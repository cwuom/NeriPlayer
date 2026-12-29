package moe.ouom.neriplayer.data.local.library

import android.content.Context
import android.net.ConnectivityManager
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.mapping.NeteaseAlbumPlacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions

@OptIn(ExperimentalCoroutinesApi::class)
class LocalTrackCatalogFillerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val opener = downloaded(1L, "Strings in Owl", "Empty old City")
    private val duet = downloaded(3L, "Offline Saga", "Empty old City / 水槽")
    private val copied = LocalTrackTags(albumArtist = "Empty old City / 水槽")
    private val asked = mutableListOf<List<Long>>()

    private fun downloaded(id: Long, name: String, artist: String, album: String = ALBUM) =
        localSong("/storage/emulated/0/Music/$name.flac", album = album, artist = artist).copy(sourceStableKey = "$id|netease|")

    private fun placement(track: Int?, album: String = ALBUM, artist: String? = "Empty old City") =
        NeteaseAlbumPlacement(album, artist, track, discNumber = 1)

    private suspend fun TestScope.storeWith(vararg records: Pair<SongItem, LocalTrackTagRecord>) =
        LocalTrackTagStore(File(temporaryFolder.root, "tags.json"), StandardTestDispatcher(testScheduler)).apply {
            ensureLoaded()
            putAll(records.associate { (song, record) -> localTrackTagKey(song)!! to record })
        }

    private fun TestScope.filler(store: LocalTrackTagStore, answer: () -> Map<Long, NeteaseAlbumPlacement>?) =
        LocalTrackCatalogFiller(store, { asked += it; answer() }, testScheduler.timeSource)

    private fun LocalTrackTagStore.recordOf(song: SongItem) = records.value.getValue(localTrackTagKey(song)!!)

    @Test
    fun `older downloads get their album order and album artist once`() = runTest {
        val store = storeWith(
            opener to LocalTrackTagRecord(LocalTrackTags(albumArtist = "Empty old City"), 7L),
            duet to LocalTrackTagRecord(copied, 8L)
        )
        val songs = listOf(duet, opener)
        val filler = filler(store) { mapOf(1L to placement(1), 3L to placement(3)) }
        filler.fill(songs)
        filler.fill(songs)

        assertEquals(listOf(listOf(3L, 1L)), asked)
        // 查到的和文件里的分开存，读的时候才合在一起
        assertEquals(LocalTrackTagRecord(copied, 8L, placement(3)), store.recordOf(duet))
        assertEquals(LocalTrackTags(3, 1, albumArtist = "Empty old City"), store.tagsFor(duet))
        val album = buildLocalAlbums(songs, store::tagsFor, ::directoryOfPath, "Unknown").single()
        assertEquals(listOf(opener, duet), album.songs)

        // 写进了磁盘，下次启动不用再问
        val reopened = LocalTrackTagStore(File(temporaryFolder.root, "tags.json")).apply { ensureLoaded() }
        assertEquals(store.tagsFor(duet), reopened.tagsFor(duet))
    }

    /** issue #1253 里那张专辑：十首歌，两首的歌手写法和别的不一样 */
    @Test
    fun `a whole album downloaded by an older version comes back together and in order`() = runTest {
        val titles = listOf("Vivop", "Looma", "Offline Saga", "Aurora", "Pulse in Flora", "Moth", "Echo", "Zero", "Blue", "End")
        val songs = titles.mapIndexed { index, title ->
            val artist = when (index) { 2 -> "水槽 / Empty old City"; 4 -> "HoYoFair / Empty old City"; else -> "Empty old City" }
            downloaded(index + 1L, title, artist)
        }
        val shuffled = songs.sortedBy { it.name }
        val store = storeWith(*songs.map { it to LocalTrackTagRecord(LocalTrackTags(albumArtist = it.artist)) }.toTypedArray())
        filler(store) { songs.indices.associate { index -> index + 1L to placement(index + 1) } }.fill(shuffled)

        val album = buildLocalAlbums(shuffled, store::tagsFor, ::directoryOfPath, "Unknown").single()
        assertEquals("Empty old City", album.artist)
        assertEquals(songs, album.songs)
    }

    @Test
    fun `tags the file already has win over the catalog`() {
        val placement = placement(3, artist = "群星")
        val tagged = LocalTrackTags(trackNumber = 9, discNumber = 2, albumArtist = "Someone")

        assertEquals(tagged, tagged.filledFrom(placement, duet))
        assertEquals(tagged.copy(albumArtist = "水槽"), tagged.copy(albumArtist = "水槽").filledFrom(placement, duet))
        // 照抄单曲歌手的不可信
        listOf("水槽 / Empty old City", "Empty old City/水槽", null).forEach { artist ->
            assertEquals(LocalTrackTags(9, 2, albumArtist = "群星"), tagged.copy(albumArtist = artist).filledFrom(placement, duet))
        }
        // 文件自带曲目号，说明署名不是旧版本照抄的，平台没给时就留着
        assertEquals(copied.copy(9, 2), copied.copy(9, 2).filledFrom(placement(3, artist = null), duet))
    }

    @Test
    fun `a duet stays in its album when the platform only knows the position`() = runTest {
        val songs = listOf(opener, duet)
        val store = storeWith(*songs.map { it to LocalTrackTagRecord(LocalTrackTags(albumArtist = it.artist)) }.toTypedArray())
        assertEquals(songs.toSet(), buildLocalAlbums(songs, store::tagsFor, ::directoryOfPath, "Unknown").single().songs.toSet())

        filler(store) { mapOf(1L to placement(1), 3L to placement(3, artist = null)) }.fill(songs)
        val album = buildLocalAlbums(songs.reversed(), store::tagsFor, ::directoryOfPath, "Unknown").single()
        assertEquals("Empty old City", album.artist)
        assertEquals(songs, album.songs)
    }

    @Test
    fun `albums with the same name stay apart when the platform only knows the position`() = runTest {
        val songs = listOf(downloaded(1L, "One", "A", album = "Greatest Hits"), downloaded(2L, "Two", "B", album = "Greatest Hits"))
        val store = storeWith(*songs.map { it to LocalTrackTagRecord(LocalTrackTags(albumArtist = it.artist)) }.toTypedArray())
        filler(store) {
            mapOf(1L to placement(2, "Greatest Hits", artist = "A"), 2L to placement(5, "Greatest Hits", artist = null))
        }.fill(songs)

        val albums = buildLocalAlbums(songs, store::tagsFor, ::directoryOfPath, "Unknown")
        assertEquals(setOf("A", "B"), albums.map { it.artist }.toSet())
    }

    @Test
    fun `songs moved to another album are left alone until they come back`() = runTest {
        val moved = downloaded(5L, "Moved", "A", album = "My favourites")
        val store = storeWith(moved to LocalTrackTagRecord(LocalTrackTags()))
        val filler = filler(store) { mapOf(5L to placement(5)) }
        filler.fill(listOf(moved))
        filler.fill(listOf(moved))

        assertEquals(1, asked.size)
        assertEquals(LocalTrackTags(), store.tagsFor(moved))
        assertEquals(LocalTrackTags(5, 1, albumArtist = "Empty old City"), store.tagsFor(moved.copy(album = ALBUM)))
    }

    @Test
    fun `only downloads with missing tags are asked for`() = runTest {
        val foreign = localSong("/storage/emulated/0/Music/own.mp3", album = ALBUM)
        val complete = downloaded(6L, "Complete", "A / B")
        val unread = downloaded(7L, "Unread", "A")
        val store = storeWith(
            foreign to LocalTrackTagRecord(LocalTrackTags()),
            complete to LocalTrackTagRecord(LocalTrackTags(trackNumber = 6, discNumber = 1, albumArtist = "A"))
        )
        filler(store) { emptyMap() }.fill(listOf(foreign, complete, unread))

        assertTrue(asked.isEmpty())

        // 多碟专辑每碟都从 1 开始，只缺碟号也会排乱
        store.putAll(mapOf(localTrackTagKey(complete)!! to LocalTrackTagRecord(LocalTrackTags(trackNumber = 6, albumArtist = "A"))))
        filler(store) { emptyMap() }.fill(listOf(complete))
        assertEquals(listOf(listOf(6L)), asked)
    }

    @Test
    fun `without a network nothing is marked as looked up`() = runTest {
        val store = storeWith(duet to LocalTrackTagRecord(copied))
        var online = false
        val filler = filler(store) { if (online) mapOf(3L to placement(3)) else null }
        filler.fill(listOf(duet))
        assertEquals(LocalTrackTagRecord(copied), store.recordOf(duet))

        online = true
        filler.fill(listOf(duet))
        assertEquals(3, store.tagsFor(duet)?.trackNumber)
    }

    @Test
    fun `failed lookups wait before they are tried again`() = runTest {
        val store = storeWith(duet to LocalTrackTagRecord(copied))
        var failure: Exception? = IOException("offline")
        val filler = filler(store) { failure?.let { throw it } ?: mapOf(3L to placement(3)) }
        filler.fill(listOf(duet))
        failure = null
        filler.fill(listOf(duet))
        assertEquals(1, asked.size)
        assertNull(store.tagsFor(duet)?.trackNumber)

        advanceTimeBy(6.minutes)
        filler.fill(listOf(duet))
        assertEquals(3, store.tagsFor(duet)?.trackNumber)
    }

    @Test
    fun `a large library is regrouped once and a failure halfway keeps what was found`() = runTest {
        val songs = (1L..500L).map { downloaded(it, "Song $it", "Empty old City") }
        val store = storeWith(*songs.map { it to LocalTrackTagRecord(LocalTrackTags()) }.toTypedArray())
        val beforeLookups = store.records.value
        filler(store) {
            assertSame("the library was regrouped between two lookups", beforeLookups, store.records.value)
            if (asked.size == 3) throw IOException("offline")
            asked.last().associateWith { placement(it.toInt()) }
        }.fill(songs)
        assertEquals(listOf(200, 200, 100), asked.map { it.size })
        assertEquals((1..400).toList(), songs.mapNotNull { store.tagsFor(it)?.trackNumber })

        filler(store) { asked.last().associateWith { placement(it.toInt()) } }.fill(songs)
        assertEquals((401L..500L).toList(), asked.last())
        assertEquals((1..500).toList(), songs.mapNotNull { store.tagsFor(it)?.trackNumber })
    }

    @Test
    fun `songs the platform no longer has are asked for once per run`() = runTest {
        val store = storeWith(opener to LocalTrackTagRecord(LocalTrackTags()), duet to LocalTrackTagRecord(copied))
        val filler = filler(store) { mapOf(1L to placement(1)) }
        filler.fill(listOf(opener, duet))
        filler.fill(listOf(opener, duet))

        assertEquals(1, asked.size)
        assertNull(store.recordOf(duet).placement)
    }

    @Test
    fun `the indexer looks songs up right after reading their files`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = LocalTrackTagStore(File(temporaryFolder.root, "tags.json"), dispatcher)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val indexer = LocalTrackTagIndexer(
            store, scope, readRecord = { LocalTrackTagRecord(copied) }, modifiedAtOf = { null }, ioDispatcher = dispatcher,
            catalog = filler(store) { mapOf(3L to placement(3)) }
        )
        indexer.request(listOf(duet))
        advanceUntilIdle()

        assertEquals(LocalTrackTags(3, 1, albumArtist = "Empty old City"), store.tagsFor(duet))
        scope.cancel()
    }

    @Test
    fun `a request that is still running is not sent again when the library changes`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = LocalTrackTagStore(File(temporaryFolder.root, "tags.json"), dispatcher)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val catalog = LocalTrackCatalogFiller(store, { asked += it; delay(1.minutes); mapOf(3L to placement(3)) }, testScheduler.timeSource)
        val indexer = LocalTrackTagIndexer(
            store, scope, readRecord = { LocalTrackTagRecord(copied) }, modifiedAtOf = { null }, ioDispatcher = dispatcher, catalog = catalog
        )
        indexer.request(listOf(duet))
        advanceTimeBy(1.seconds)
        // 等结果的时候文件又被重新读过，新读到的标签不能被盖掉
        store.putAll(mapOf(localTrackTagKey(duet)!! to LocalTrackTagRecord(copied.copy(year = 2026), 9L)))
        indexer.request(listOf(duet))
        advanceUntilIdle()

        assertEquals(1, asked.size)
        assertEquals(LocalTrackTagRecord(copied.copy(year = 2026), 9L, placement(3)), store.recordOf(duet))
        scope.cancel()
    }

    @Test
    fun `the lookup never connects offline or while only local music is wanted`() = runTest {
        val context = mock(Context::class.java)
        val manager = mock(ConnectivityManager::class.java)
        val client = mock(NeteaseClient::class.java)
        val localOnly = MutableStateFlow(true)
        val lookUp = neteaseAlbumPlacementLookup(context, localOnly) { client }
        assertNull(lookUp(listOf(3L)))

        localOnly.value = false
        `when`(context.getSystemService(ConnectivityManager::class.java)).thenReturn(manager)
        assertNull(lookUp(listOf(3L)))
        verifyNoInteractions(client)

        `when`(context.getSystemService(ConnectivityManager::class.java)).thenReturn(null)
        `when`(client.getSongDetailByIdsCancellable(listOf(3L)))
            .thenReturn("""{"code":200,"songs":[{"id":3,"no":3,"disc":"1","album":{"name":"$ALBUM","artists":[{"name":"Empty old City"}]}}]}""")
        assertEquals(mapOf(3L to placement(3)), lookUp(listOf(3L)))
    }

    private companion object {
        const val ALBUM = "Strings in Owl"
    }
}
