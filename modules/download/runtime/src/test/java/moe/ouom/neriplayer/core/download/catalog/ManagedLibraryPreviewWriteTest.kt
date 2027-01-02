package moe.ouom.neriplayer.core.download.catalog

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.ManagedLibraryItemEntity
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 整表替换、增量和单曲三个入口写出来的行必须一样 */
@RunWith(AndroidJUnit4::class)
class ManagedLibraryPreviewWriteTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databases = mutableListOf<NeriUserDataDatabase>()
    private val store = ManagedLibraryItemRoomStore

    @After
    fun tearDown() = databases.forEach(NeriUserDataDatabase::close)

    @Test
    fun `every way of writing a song stores the same row`() = runTest {
        val songs = listOf(
            song("a", mediaUri = "content://tree/a", customName = "Renamed", customArtist = "Somebody"),
            song(" b ", fileSize = 0L, downloadTime = 0L)
        )

        val replaced = newDatabase().also { store.replacePreviews(context, songs, it, metadataRevision = 7L) }
        val delta = newDatabase().also { store.applyPreviewDelta(context, songs, emptySet(), it, metadataRevision = 7L) }
        val single = newDatabase().also { database ->
            songs.forEach { store.upsertPreview(context, it, metadataRevision = 7L, database = database) }
        }

        val rows = rows(replaced)
        assertEquals(rows, rows(delta))
        assertEquals(rows, rows(single))
        val (first, second) = rows
        assertEquals("content://tree/a", first.audioReference)
        assertEquals("content://tree/a", first.locatorHint)
        assertEquals("a.mp3", first.audioName)
        assertEquals("Renamed" to "Somebody", first.titlePreview to first.artistPreview)
        assertEquals("FINALIZED", first.state)
        assertFalse(first.needsReconcile)
        assertEquals("b", second.stableKey)
        assertEquals("/music/b.mp3", second.audioReference)
        assertNull(second.downloadedAtMs)
        assertEquals(7L, second.metadataRevision)
    }

    @Test
    fun `restoring download previews keeps the latest known subtitle across partial and stale writes`() = runTest {
        val database = newDatabase()
        val track = song("a")
        store.replacePreviews(context, listOf(track), database, metadataRevision = 1L)
        assertNull(requireNotNull(store.restore(context, database)).single().subtitle)

        store.upsertPreview(context, track.copy(subtitle = "译名"), metadataRevision = 3L, database = database)
        store.upsertPreview(context, track.copy(subtitle = "旧译名"), metadataRevision = 2L, database = database)
        store.applyPreviewDelta(context, listOf(track), emptySet(), database, metadataRevision = 4L)
        assertEquals("译名", requireNotNull(store.restore(context, database)).single().subtitle)
    }

    @Test
    fun `an unfinished song is marked for another check on both list paths`() = runTest {
        val songs = listOf(song("a"))
        val replaced = newDatabase().also { store.replacePreviews(context, songs, it, stateForSong = { "CORE_COMMITTED" }) }
        val delta = newDatabase().also {
            store.applyPreviewDelta(context, songs, emptySet(), it, stateForSong = { "CORE_COMMITTED" })
        }

        listOf(replaced, delta).forEach { database ->
            assertEquals("CORE_COMMITTED", rows(database).single().state)
            assertTrue(rows(database).single().needsReconcile)
        }
    }

    @Test
    fun `a song without an identity or a file is skipped and the rest is written`() = runTest {
        val songs = listOf(song(null), song("  "), song("lost").copy(filePath = " ", mediaUri = ""), song("kept"))
        val replaced = newDatabase().also { store.replacePreviews(context, songs, it) }
        val delta = newDatabase().also { store.applyPreviewDelta(context, songs, emptySet(), it) }
        val single = newDatabase().also { database -> songs.forEach { store.upsertPreview(context, it, database = database) } }

        listOf(replaced, delta, single).forEach { database ->
            assertEquals(listOf("kept"), rows(database).map(ManagedLibraryItemEntity::stableKey))
        }
    }

    @Test
    fun `writing a known song again keeps a size that is no longer known and takes the new place and name`() = runTest {
        val old = song("a", customName = "Old")
        val moved = old.copy(filePath = "/other/a.flac", customName = "New", fileSize = 0L, downloadTime = 0L)
        val replaced = newDatabase()
        val delta = newDatabase()
        listOf(replaced, delta).forEach { store.upsertPreview(context, old, metadataRevision = 1L, database = it) }

        store.replacePreviews(context, listOf(moved), replaced, metadataRevision = 2L)
        store.applyPreviewDelta(context, listOf(moved), emptySet(), delta, metadataRevision = 2L)

        assertEquals(rows(replaced), rows(delta))
        val row = rows(delta).single()
        assertEquals("/other/a.flac", row.audioReference)
        assertEquals("New", row.titlePreview)
        assertEquals(5L to 9L, row.fileSize to row.downloadedAtMs)
        assertEquals(2L, row.metadataRevision)
    }

    @Test
    fun `a removed song stays removed until it is written again`() = runTest {
        val database = newDatabase()
        val libraryId = ManagedDownloadStorage.currentSnapshotCacheKey(context)
        store.applyPreviewDelta(context, listOf(song("a"), song("b")), emptySet(), database)

        store.applyPreviewDelta(context, emptyList(), setOf("a"), database)
        assertEquals(listOf("b"), rows(database).map(ManagedLibraryItemEntity::stableKey))
        assertEquals(setOf("a"), store.deletedStableKeys(database, libraryId))

        store.replacePreviews(context, listOf(song("a")), database)
        assertEquals("the snapshot no longer has b", listOf("a"), rows(database).map(ManagedLibraryItemEntity::stableKey))
        assertEquals(setOf("b"), store.deletedStableKeys(database, libraryId))
    }

    private fun newDatabase(): NeriUserDataDatabase =
        Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also(databases::add)

    private suspend fun rows(database: NeriUserDataDatabase): List<ManagedLibraryItemEntity> =
        database.managedLibraryItemDao().findAll(ManagedDownloadStorage.currentSnapshotCacheKey(context))
            .sortedBy(ManagedLibraryItemEntity::stableKey)

    private fun song(
        stableKey: String?,
        mediaUri: String? = null,
        customName: String? = null,
        customArtist: String? = null,
        fileSize: Long = 5L,
        downloadTime: Long = 9L
    ) = DownloadedSong(
        id = 1L, name = "Song", artist = "Artist", album = "Album",
        filePath = "/music/${stableKey?.trim()}.mp3", fileSize = fileSize, downloadTime = downloadTime,
        mediaUri = mediaUri, customName = customName, customArtist = customArtist, stableKey = stableKey,
        localFileName = "${stableKey?.trim()}.mp3"
    )
}
