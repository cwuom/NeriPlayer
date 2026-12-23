package moe.ouom.neriplayer.data.local.library

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class LocalLibraryRepositoryTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `songs outside every playlist are indexed only while requested`() = runBlocking {
        val inLibrary = localSong("/storage/emulated/0/Music/a.flac")
        val downloaded = localSong("/storage/emulated/0/Download/b.flac")
        val later = localSong("/storage/emulated/0/Music/c.flac")
        val context = mock(Context::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getString(anyInt())).thenReturn("Unknown")
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val playlists = MutableStateFlow(listOf(LocalPlaylist(id = 5L, name = "Mine", songs = mutableListOf(inLibrary))))
        val store = LocalTrackTagStore(File(temporaryFolder.root, "tags.json"))
        val reads = ConcurrentHashMap.newKeySet<String>()
        val repository = LocalLibraryRepository(
            context, playlists, MutableStateFlow(true), scope, store,
            readRecord = { song -> reads += song.name; LocalTrackTagRecord(LocalTrackTags(trackNumber = 1), 1L) }
        )
        val screen = scope.launch { repository.snapshot.collect {} }

        withTimeout(20.seconds) {
            store.records.first { it.size == 1 }
            assertEquals(setOf("a"), reads)

            val request = scope.launch { repository.keepTagsIndexed(listOf(downloaded)) }
            store.records.first { localTrackTagKey(downloaded) in it }
            // 只为排序读标签，专辑和文件夹页里不会多出不在歌单里的歌
            assertEquals(listOf(inLibrary), repository.snapshot.filterNotNull().first().songs)

            request.cancelAndJoin()
            store.retainOnly(setOf(localTrackTagKey(inLibrary)!!))
            playlists.value = listOf(LocalPlaylist(id = 5L, name = "Mine", songs = mutableListOf(inLibrary, later)))
            store.records.first { localTrackTagKey(later) in it }
            assertFalse(localTrackTagKey(downloaded) in store.records.value)
        }
        screen.cancel()
        scope.cancel()
    }
}
