package moe.ouom.neriplayer.core.player.persistence.metadata

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.songinfo.OnlineSongInfoStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.platform.completion.SongCompletion
import moe.ouom.neriplayer.platform.completion.SongCompletionLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
    private var kept = mutableListOf<SongItem>()
    private val notStored = mutableSetOf<Long>()
    private val lyricLookups = mutableListOf<Int>()
    private val writer = SongCompletionWriter(
        nowPlaying, queue,
        publication = mock(SongMetadataPublication::class.java, Answer { call ->
            if (call.method.name.startsWith("updateSongsInAllPlaces")) {
                assertTrue("the change has to reach the other devices", call.getArgument(1))
                val changes = call.getArgument<List<Pair<SongItem, SongItem>>>(0)
                published += changes
                changes.map { it.first.id !in notStored }
            } else Answers.RETURNS_DEFAULTS.answer(call)
        }),
        mutations = SongMetadataMutations(),
        localRepo = {
            mock(LocalPlaylistRepository::class.java, Answer { call ->
                when (call.method.name) {
                    "nextUserLyricSyncRevisions" -> call.getArgument<List<SongItem>>(0).map { 35L + it.id }
                    "getPlaylists" -> MutableStateFlow(listOf(LocalPlaylist(id = 1L, name = "收藏", songs = kept)))
                    else -> Answers.RETURNS_DEFAULTS.answer(call)
                }
            })
        },
        savedInfo = { saved },
        savedLyrics = { keys -> overrides.also { lyricLookups += keys.size } }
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
        assertTrue(published.all { it.first.identity() == listed.identity() && it.second.customName == "晴天" })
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
    fun `a change made during the review is not undone`() = runBlocking {
        val reviewed = listed.copy(customName = "认错了", matchedLyric = "[00:01.00]旧的", lyricSyncEdited = true, lyricSyncRevision = 1L)
        saved = store(listed.copy(customName = "晴天"))
        overrides = listOf(
            SyncSong(
                id = listed.id, album = listed.album, channelId = listed.channelId, audioId = listed.audioId,
                matchedLyric = "[00:01.00]故事", lyricSyncEdited = true, lyricSyncRevision = 5L
            )
        )
        writer.complete(reviewed, SongCompletion(coverUrl = "https://album/cover.jpg"))
        assertEquals("晴天" to "[00:01.00]故事", published.last().second.run { customName to matchedLyric })

        kept += listed.copy(customName = "本地歌单里改的")
        writer.complete(reviewed, SongCompletion(coverUrl = "https://album/cover.jpg"))
        assertEquals("本地歌单里改的", published.last().second.customName)
    }

    @Test
    fun `a downloaded copy in the queue does not swallow what is saved for the online song`() = runBlocking {
        val file = listed.copy(
            name = "晴天", mediaUri = "file:///music/7.m4a", localFilePath = "/music/7.m4a", localFileName = "7.m4a",
            channelId = "local", sourceStableKey = listed.stableKey()
        )
        assertEquals("both are the same song", listed.identity(), file.identity())
        queue.publish(listOf(file), 0)
        val info = store(listed.copy(customArtist = "周杰伦")).also { saved = it }

        assertTrue(writer.complete(listed, SongCompletion(title = "晴天", coverUrl = "https://album/cover.jpg")))

        val queued = published.single().second
        assertEquals("the queue keeps playing the file", "/music/7.m4a", queued.localFilePath)
        assertEquals("other playlists still have the video title", "晴天", queued.customName)
        val online = info.applyTo(listed)
        assertEquals(listOf("晴天", "周杰伦", "https://album/cover.jpg"), listOf(online.customName, online.customArtist, online.customCoverUrl))
        assertEquals(null, online.localFilePath)

        assertTrue(writer.complete(listed, SongCompletion(lyrics = lyrics)))
        assertEquals("adding lyrics keeps the saved name", "晴天", info.applyTo(listed).customName)
    }

    @Test
    fun `the copy that was reviewed is completed when a download of it is queued first`() = runBlocking {
        val file = listed.copy(mediaUri = "/music/7.m4a", localFilePath = "/music/7.m4a", sourceStableKey = listed.stableKey())
        queue.publish(listOf(file, listed.copy(durationMs = 1L)), 0)
        writer.complete(listOf(listed to SongCompletion(title = "晴天"), file to SongCompletion(title = "晴天")))

        assertEquals(listOf(null, "/music/7.m4a"), published.map { it.second.localFilePath })
        assertEquals("the newest copy of each", listOf(1L, 269_000L), published.map { it.second.durationMs })
        assertEquals(listOf("晴天", "晴天"), published.map { it.second.customName })
    }

    @Test
    fun `other copies only follow what was ticked when just a download of the song is queued`() = runBlocking {
        fun SongItem.details() = listOf(customName, customArtist, customCoverUrl, userLyricOffsetMs)
        val reviewed = listed.copy(customName = "我改的", customArtist = "周杰伦", userLyricOffsetMs = 300L)
        val file = listed.copy(
            mediaUri = "/music/7.m4a", localFilePath = "/music/7.m4a", sourceStableKey = listed.stableKey(),
            customName = "晴天", customCoverUrl = "https://album/file.jpg"
        )
        queue.publish(listOf(file), 0)
        writer.complete(reviewed, SongCompletion(lyrics = lyrics))
        val (before, after) = published.single()
        assertEquals("the names were not ticked", before.details().take(3), after.details().take(3))
        assertNotEquals("an offset made for the old lyrics goes everywhere", before.userLyricOffsetMs, after.userLyricOffsetMs)

        writer.complete(reviewed, SongCompletion(title = "晴天", artist = "周杰伦"))
        val changed = published.last().let { (old, new) -> old.details().zip(new.details()) { was, now -> was != now } }
        assertEquals("a ticked title counts even when the file already has it", listOf(true, true, false, false), changed)
    }

    @Test
    fun `a name that only a mod shows is still saved and the rest stays as shown`() = runBlocking {
        val video = listed.copy(id = 70_001L, audioId = "70001", album = "Bilibili|BV70001")
        val shown = SongLabels.remember(video, video.copy(name = "晴天", artist = "周杰伦"))
        queue.publish(listOf(shown), 0)

        writer.complete(video, SongCompletion(title = "晴天"))

        val queued = published.single().second
        assertEquals("the mod may be turned off later", "晴天", queued.customName)
        assertEquals("still shown the way the mod wants it", "晴天" to "周杰伦", queued.name to queued.artist)
        assertEquals(listOf(video.name, video.artist), listOf(queued.originalName, queued.originalArtist))
        val stored = SongLabels.original(queued)
        assertEquals(listOf(video.name, video.artist, "晴天"), listOf(stored.name, stored.artist, stored.customName))
    }

    @Test
    fun `a song that could not be stored is reported`() = runBlocking {
        notStored += listed.id
        assertFalse(writer.complete(listed, SongCompletion(title = "晴天")))
    }

    @Test
    fun `songs saved together each keep their own state`() = runBlocking {
        val second = listed.copy(id = 8L, audioId = "8", album = "Bilibili|BV8")
        val third = listed.copy(id = 9L, audioId = "9", album = "Bilibili|BV9")
        saved = store(second.copy(customName = "七里香"))
        kept += third.copy(customName = "本地歌单里改的")
        notStored += second.id

        val stored = writer.complete(
            listOf(
                listed to SongCompletion(title = "晴天"),
                second to SongCompletion(lyrics = lyrics),
                third to SongCompletion(lyrics = lyrics)
            )
        )

        assertEquals(listOf(true, false, true), stored)
        assertEquals(listOf(listed, second, third), published.map { it.first })
        assertEquals(listOf("晴天", "七里香", "本地歌单里改的"), published.map { it.second.customName })
        assertEquals("only new lyrics move the revision", listOf(0L, 43L, 44L), published.map { it.second.lyricSyncRevision })
        assertEquals("one lookup for the songs that are only on the platform", listOf(2), lyricLookups)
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

    private suspend fun SongCompletionWriter.complete(song: SongItem, completion: SongCompletion) = complete(listOf(song to completion)).single()

    private suspend fun store(song: SongItem) =
        OnlineSongInfoStore(File(folder.root, "info.jsonl"), CoroutineScope(Dispatchers.IO)).also { it.remember(song) }
}
