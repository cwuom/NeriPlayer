package moe.ouom.neriplayer.core.player.persistence.metadata

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.songinfo.OnlineSongInfoStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.platform.completion.SongCompletion
import moe.ouom.neriplayer.platform.completion.SongCompletionLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Answers
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

class SongCompletionWriterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val listed = SongItem(
        id = 7L, name = "【4K】晴天MV", artist = "搬运工", album = "Bilibili|BV1", albumId = 0L, durationMs = 269_000L,
        coverUrl = "https://video/7.jpg", channelId = "bilibili", audioId = "7"
    )
    private val published = mutableListOf<Pair<SongItem, SongItem>>()
    private val nowPlaying = NowPlayingStateOwner()
    private val queue = PlayerQueueStateStore(AppQueueSongIdentity)
    private var saved: OnlineSongInfoStore? = null
    private var overrides = emptyList<SyncSong>()
    private val writer = SongCompletionWriter(
        nowPlaying, queue,
        publication = mock(SongMetadataPublication::class.java, Answer { call ->
            if (call.method.name.startsWith("updateSongInAllPlaces")) {
                assertTrue("the change has to reach the other devices", call.getArgument(2))
                published += call.getArgument<SongItem>(0) to call.getArgument<SongItem>(1)
            }
            Answers.RETURNS_DEFAULTS.answer(call)
        }),
        mutations = SongMetadataMutations(),
        localRepo = {
            mock(LocalPlaylistRepository::class.java, Answer { call ->
                if (call.method.name == "nextUserLyricSyncRevision") 42L else Answers.RETURNS_DEFAULTS.answer(call)
            })
        },
        savedInfo = { saved },
        savedLyrics = { keys -> overrides.also { assertEquals(1, keys.size) } }
    )
    private val lyrics = SongCompletionLyrics("[00:01.00]故事", "[00:01.00]Story", EditableLyricMatchSource.QQ_MUSIC, "42")

    @Test
    fun `the newest copy of the song is completed`() = runBlocking {
        queue.publish(listOf(listed.copy(durationMs = 1L)), 0)
        writer.complete(listed, SongCompletion(title = "晴天", lyrics = lyrics))
        queue.publish(emptyList(), -1)
        nowPlaying.publishCurrentSong(listed.copy(durationMs = 2L))
        writer.complete(listed, SongCompletion(title = "晴天"))
        nowPlaying.publishCurrentSong(listed.copy(id = 8L, audioId = "8", album = "Bilibili|BV8"))
        writer.complete(listed, SongCompletion(title = "晴天"))

        assertEquals(listOf(1L, 2L, 269_000L), published.map { it.second.durationMs })
        assertTrue(published.all { it.first == listed && it.second.customName == "晴天" })
        assertEquals("only new lyrics move the revision", listOf(42L, 0L, 0L), published.map { it.second.lyricSyncRevision })
        assertEquals("[00:01.00]故事", published.first().second.matchedLyric)
    }

    @Test
    fun `adding lyrics keeps the name saved earlier`() = runBlocking {
        saved = store(listed.copy(customName = "晴天", customCoverUrl = "https://album/cover.jpg"))
        writer.complete(listed, SongCompletion(lyrics = lyrics))

        val song = published.single().second
        assertEquals("晴天" to "https://album/cover.jpg", song.customName to song.customCoverUrl)
        assertEquals("【4K】晴天MV", song.originalName)
    }

    @Test
    fun `songs of a platform playlist regain what was saved for them`() = runBlocking {
        assertEquals(listOf(listed), writer.withSaved(listOf(listed)))

        saved = store(listed.copy(customName = "晴天"))
        overrides = listOf(
            SyncSong(
                id = listed.id, album = listed.album, channelId = listed.channelId, audioId = listed.audioId,
                matchedLyric = "[00:01.00]故事", lyricSyncEdited = true, lyricSyncRevision = 5L
            )
        )
        val song = writer.withSaved(listOf(listed)).single()
        assertEquals("晴天" to "[00:01.00]故事", song.customName to song.matchedLyric)
    }

    private suspend fun store(song: SongItem) =
        OnlineSongInfoStore(File(folder.root, "info.jsonl"), CoroutineScope(Dispatchers.IO)).also { it.remember(song) }
}
