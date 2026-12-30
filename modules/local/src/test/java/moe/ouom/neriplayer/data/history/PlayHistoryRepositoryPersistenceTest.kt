@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package moe.ouom.neriplayer.data.history

import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.store.InMemoryPlayHistoryDao
import moe.ouom.neriplayer.data.local.database.store.InlineTransactionDatabase
import moe.ouom.neriplayer.data.local.database.store.PlayHistoryRoomStore
import moe.ouom.neriplayer.data.local.database.store.mockPlayHistoryRoomStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeContentLabel
import moe.ouom.neriplayer.data.sync.CoverUrlMapper
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.store.secure.SyncStorageUnavailableException
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentPreferences
import moe.ouom.neriplayer.platform.youtube.settings.visiblePlaylistSongs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class PlayHistoryRepositoryPersistenceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `favorites from reloaded history respect each YouTube filter and keep unlabelled songs`() = runTest {
        val room = InlineTransactionDatabase()
        doReturn(InMemoryPlayHistoryDao()).`when`(room.database).playHistoryDao()
        val store = PlayHistoryRoomStore(room.database)
        store.replaceAll(emptyList())
        val labels = listOf(
            YouTubeContentLabel.EXPLICIT, YouTubeContentLabel.MUSIC_VIDEO,
            YouTubeContentLabel.EXPLICIT_MUSIC_VIDEO, null
        )
        Fixture(store, this).use { fixture ->
            labels.forEachIndexed { index, label ->
                val id = index + 1L
                val song = entry(id).toSongItem().copy(
                    album = "YouTube Music", channelId = "youtubeMusic", audioId = "video$id", youtubeContentLabel = label
                )
                fixture.repository.record(song, now = id)
            }
            runCurrent()
            assertEquals(labels.size, store.readIfRoomPrimary()?.size)
        }

        Fixture(store, this).use { reopened ->
            val playlists = LocalPlaylistRepository.createForTest(reopened.context, File(temporary.root, "favorites.json"))
            playlists.updatePlaylists(listOf(LocalPlaylist(FavoritesPlaylist.SYSTEM_ID, "Favorites")))
            reopened.repository.historyFlow.value.forEach { playlists.addToFavorites(it.toSongItem()) }
            val favorites = playlists.playlists.value.single().songs
            fun visible(explicit: Boolean, videos: Boolean) =
                YouTubeContentPreferences(hideExplicit = explicit, hideMusicVideos = videos)
                    .visiblePlaylistSongs(favorites).map { it.id }.sorted()

            assertEquals(listOf(1L, 2L, 3L, 4L), visible(false, false))
            assertEquals(listOf(2L, 4L), visible(true, false))
            assertEquals(listOf(1L, 4L), visible(false, true))
            assertEquals(listOf(4L), visible(true, true))
        }
    }

    @Test
    fun `replay edits and restores keep the last known YouTube label for the same song`() = runTest {
        val room = mockPlayHistoryRoomStore()
        val unknown = entry(7).toSongItem().copy(album = "YouTube Music", channelId = "youtubeMusic", audioId = "video7")
        val explicit = unknown.copy(youtubeContentLabel = YouTubeContentLabel.EXPLICIT)
        `when`(room.readIfRoomPrimary()).thenReturn(listOf(unknown.toPlayedEntry(1)))
        Fixture(room, this).use { fixture ->
            val repository = fixture.repository
            repository.record(explicit, now = 2)
            repository.record(unknown, now = 3)
            runCurrent()
            assertEquals(YouTubeContentLabel.EXPLICIT, repository.syncSnapshot().single().toSongItem().youtubeContentLabel)

            val video = unknown.copy(youtubeContentLabel = YouTubeContentLabel.MUSIC_VIDEO)
            repository.updateSongMetadata(unknown, video, triggerSync = false)
            repository.updateSongMetadata(video, unknown.copy(name = "Edited"), triggerSync = false)
            runCurrent()
            assertEquals(YouTubeContentLabel.MUSIC_VIDEO, repository.syncSnapshot().single().toSongItem().youtubeContentLabel)

            repository.mergeRestoredHistory(listOf(unknown.toPlayedEntry(4)))
            assertEquals(YouTubeContentLabel.MUSIC_VIDEO, repository.syncSnapshot().single().toSongItem().youtubeContentLabel)
            assertTrue(repository.updateHistoryIfUnchanged(listOf(unknown.toPlayedEntry(5)), expectedMutationVersion = 7L))
            assertEquals(YouTubeContentLabel.MUSIC_VIDEO, repository.syncSnapshot().single().toSongItem().youtubeContentLabel)
            repository.updateHistory(listOf(unknown.toPlayedEntry(6), entry(7)))
            val restored = repository.syncSnapshot().associate { it.album to it.toSongItem().youtubeContentLabel }
            assertEquals(mapOf("YouTube Music" to YouTubeContentLabel.MUSIC_VIDEO, "netease" to null), restored)
            repository.updateHistory(listOf(explicit.toPlayedEntry(7)))
            assertEquals(YouTubeContentLabel.EXPLICIT, repository.syncSnapshot().single().toSongItem().youtubeContentLabel)
        }
    }

    @Test
    fun `new plays look up a missing label at most once and keep separate history rows`() = runTest {
        val search = entry(7).copy(album = "Search", mediaUri = buildYouTubeMusicMediaUri("video7"))
        val playlist = search.copy(album = "Playlist", mediaUri = buildYouTubeMusicMediaUri("video7", "PL7"))
        val known = search.copy(youtubeContentLabel = YouTubeContentLabel.EXPLICIT_MUSIC_VIDEO)
        val older = playlist.copy(playedAt = 5, youtubeContentLabel = YouTubeContentLabel.MUSIC_VIDEO)
        val rows = listOf(known, older) + (10_000L downTo 1L).map { entry(it).copy(playedAt = 0) }
        var reads = 0
        val history = object : AbstractList<PlayedEntry>() {
            override val size = rows.size
            override fun get(index: Int): PlayedEntry {
                if (index == size / 2) reads++
                return rows[index]
            }
        }
        suspend fun record(song: PlayedEntry, maxReads: Int): PlayedEntry {
            val room = mockPlayHistoryRoomStore()
            `when`(room.readIfRoomPrimary()).thenReturn(history)
            Fixture(room, this).use { fixture ->
                reads = 0
                fixture.repository.record(song.toSongItem(), now = 20_000)
                runCurrent()
                // 原始身份查找和重建列表各读一遍，只有缺标签的新视频记录可以再读一遍
                assertTrue("middle row read $reads times", reads in 1..maxReads)
                val saved = fixture.repository.syncSnapshot()
                assertEquals(if (song == search) rows.size else rows.size + 1, saved.size)
                return saved.first()
            }
        }

        val other = playlist.copy(album = "Other", mediaUri = buildYouTubeMusicMediaUri("video7", "PL8"))
        assertEquals(YouTubeContentLabel.EXPLICIT_MUSIC_VIDEO, record(other, 3).youtubeContentLabel)
        assertEquals(YouTubeContentLabel.EXPLICIT_MUSIC_VIDEO, record(search, 1).youtubeContentLabel)
        assertEquals(YouTubeContentLabel.EXPLICIT, record(other.copy(youtubeContentLabel = YouTubeContentLabel.EXPLICIT), 2).youtubeContentLabel)
        assertNull(record(entry(20_001), 2).youtubeContentLabel)
    }

    @Test
    fun `position restore and sync reuse only the latest nonempty label for the video`() = runTest {
        val search = entry(7).copy(album = "Search", mediaUri = buildYouTubeMusicMediaUri("video7"))
        val playlist = search.copy(album = "Playlist", mediaUri = buildYouTubeMusicMediaUri("video7", "PL7"))
        val label = YouTubeContentLabel.EXPLICIT_MUSIC_VIDEO
        val known = search.copy(youtubeContentLabel = label)
        val older = playlist.copy(playedAt = 5, youtubeContentLabel = YouTubeContentLabel.MUSIC_VIDEO)
        val unknown = search.copy(album = "Unknown", playedAt = 9)
        val room = mockPlayHistoryRoomStore()
        `when`(room.readIfRoomPrimary()).thenReturn(listOf(unknown, known, older))
        Fixture(room, this).use { fixture ->
            val repository = fixture.repository
            val restored = playlist.copy(playedAt = 10)
            repository.mergeRestoredHistory(listOf(restored))
            assertEquals(listOf(restored.copy(youtubeContentLabel = label), unknown, known), repository.syncSnapshot())

            val resumed = playlist.copy(album = "Long play", playedAt = 11, resumePositionMs = 50)
            repository.updateRememberedPlaybackPosition(resumed.toSongItem(), 50, now = 11)
            runCurrent()
            assertEquals(resumed.copy(youtubeContentLabel = label), repository.syncSnapshot().first())

            val remote = search.copy(id = 77, album = "Sync", playedAt = 12)
            val unrelated = remote.copy(mediaUri = buildYouTubeMusicMediaUri("video8"), playedAt = 13)
            assertTrue(repository.updateHistoryIfUnchanged(listOf(remote, unrelated), 7))
            assertEquals(listOf(unrelated, remote.copy(youtubeContentLabel = label)), repository.syncSnapshot())
        }
    }

    @Test
    fun `backup history merge retains playback queued before it acquires the repository lock`() = runTest {
        val room = mockPlayHistoryRoomStore()
        var primary = listOf(entry(1))
        `when`(room.readIfRoomPrimary()).thenAnswer { primary }
        doAnswer { invocation -> primary = invocation.getArgument(1); Unit }
            .`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        Fixture(room, this).use { fixture ->
            val repository = fixture.repository
            val lock = repository.historyMutexForTest()
            lock.lock()
            val restoring = try {
                repository.record(entry(3).toSongItem(), now = 3)
                runCurrent()
                async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    repository.mergeRestoredHistory(listOf(entry(2)))
                }
            } finally {
                lock.unlock()
            }
            runCurrent()
            restoring.await()

            assertEquals(listOf(3L, 2L, 1L), repository.syncSnapshot().map { it.id })
            Fixture(room).use { reopened ->
                assertEquals(listOf(3L, 2L, 1L), reopened.repository.syncSnapshot().map { it.id })
            }
        }
    }

    @Test
    fun `a name a mod only shows never gets into the history`() = runTest {
        val room = mockPlayHistoryRoomStore()
        `when`(room.readIfRoomPrimary()).thenReturn(emptyList())
        Fixture(room, this).use { fixture ->
            val song = entry(80_001L).toSongItem().copy(name = "song (official video)")
            val shown = song.copy(name = "song").also { SongLabels.remember(song, it) }
            fixture.repository.record(shown, now = 1)
            fixture.repository.updateRememberedPlaybackPosition(shown, 5_000L, now = 2)
            fixture.repository.updateSongMetadata(shown, shown.copy(customName = "mine"))
            runCurrent()

            val saved = fixture.repository.historyFlow.value.single()
            assertEquals(listOf(song.name, "mine", 5_000L), listOf(saved.name, saved.customName, saved.resumePositionMs))
        }
    }

    @Test
    fun `a position does not bring back a song that was withheld`() = runTest {
        val room = mockPlayHistoryRoomStore()
        `when`(room.readIfRoomPrimary()).thenReturn(emptyList())
        Fixture(room, this).use { fixture ->
            val repository = fixture.repository
            val (old, new, last) = listOf(1L, 2L, 3L).map { entry(it).toSongItem() }
            repository.record(old, now = 1)
            repository.record(last, now = 3)
            listOf(old, new).forEach(repository::withhold)
            repository.updateRememberedPlaybackPosition(new, 5_000L, now = 10)
            repository.updateRememberedPlaybackPosition(old, 6_000L, now = 11)
            runCurrent()
            val kept = repository.historyFlow.value
            assertEquals("the old entry stays where it was", listOf(3L to 3L, 1L to 1L), kept.map { it.id to it.playedAt })
            assertEquals("its position is still remembered", 6_000L, repository.rememberedPlaybackPosition(old))

            repository.record(new, now = 20)
            runCurrent()
            assertEquals("where it got while the mod was thinking", 5_000L, repository.rememberedPlaybackPosition(new))
            repository.updateRememberedPlaybackPosition(new, 7_000L, now = 21)
            runCurrent()
            val recorded = repository.historyFlow.value.first()
            assertEquals(listOf(2L, 21L, 7_000L), listOf(recorded.id, recorded.playedAt, recorded.resumePositionMs))
        }
    }

    @Test
    fun `a late answer does not decide about a newer play of the same song`() = runTest {
        val room = mockPlayHistoryRoomStore()
        `when`(room.readIfRoomPrimary()).thenReturn(emptyList())
        Fixture(room, this).use { fixture ->
            val repository = fixture.repository
            val song = entry(1L).toSongItem()
            val first = repository.withhold(song)
            val second = repository.withhold(song)
            repository.record(song, now = 10, withheldPlay = first)
            repository.updateRememberedPlaybackPosition(song, 4_000L, now = 30)
            runCurrent()
            assertEquals("the second play is still undecided", listOf(10L), repository.historyFlow.value.map { it.playedAt })
            repository.record(song, now = 25, withheldPlay = second)
            repository.record(song, now = 10, withheldPlay = first)
            runCurrent()
            assertEquals("an older play never wins", listOf(25L), repository.historyFlow.value.map { it.playedAt })
        }
    }

    @Test
    fun `only the latest withheld songs are kept in mind`() {
        val withheld = WithheldPlays()
        val songs = (1L..40L).map { entry(it).toSongItem().identity() }
        songs.forEach(withheld::add)
        assertEquals(songs.takeLast(32), songs.filter { it in withheld })
        withheld.keep(songs.last(), 3_000L)
        assertEquals(3_000L, withheld.release(songs.last()))
        assertFalse(songs.last() in withheld)
        assertEquals("nothing was held back", 0L, withheld.release(songs.first()))
    }

    @Test
    fun `replaceScopeForTest returns the previous scope and runs later history work on the replacement`() = runTest {
        val room = mockPlayHistoryRoomStore()
        `when`(room.readIfRoomPrimary()).thenReturn(emptyList())
        Fixture(room).use { fixture ->
            val repository = fixture.repository
            val paused = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            val previous = repository.replaceScopeForTest(paused)
            try {
                repository.record(entry(1).toSongItem(), now = 1)
                assertTrue(repository.historyFlow.value.isEmpty())
                runCurrent()
                assertEquals(listOf(1L), repository.historyFlow.value.map { it.id })
            } finally {
                assertSame(paused, repository.replaceScopeForTest(previous))
                paused.cancel()
            }
        }
    }

    @Test
    fun `record keeps saved history and old deletion when secure cleanup is unavailable and retries after recovery`() = runTest {
        assertSavedHistoryOnCleanupFailure { repository, song, now -> repository.record(song, now) }
    }

    @Test
    fun `remembered position keeps saved history and old deletion when secure cleanup is unavailable and retries after recovery`() = runTest {
        assertSavedHistoryOnCleanupFailure(expectedPosition = 50L) { repository, song, now ->
            repository.updateRememberedPlaybackPosition(song, now / 2L, now)
        }
    }

    @Test
    fun `unrelated deletion cleanup errors remain visible instead of being treated as a keystore outage`() = runTest {
        assertSavedHistoryOnCleanupFailure(failure = IllegalStateException("unexpected cleanup failure")) { repository, song, now ->
            repository.record(song, now)
        }
    }

    @Test
    fun `history clear preserves local rows and deletion records when secure device identity cannot be read`() = runTest {
        assertRejectedSecureHistoryChange(
            fail = { storage -> doAnswer { throw SyncStorageUnavailableException() }.`when`(storage).getOrCreateDeviceId() },
            change = PlayHistoryRepository::clear
        )
    }

    @Test
    fun `history removal preserves local rows and prior deletion records when a new deletion cannot be stored`() = runTest {
        assertRejectedSecureHistoryChange(
            fail = { storage -> doAnswer { throw SyncStorageUnavailableException() }.`when`(storage).addRecentPlayDeletions(anyList()) },
            change = { repository -> repository.removeSongs(listOf(entry(1).toSongItem())) }
        )
    }

    @Test
    fun `history metadata remains unchanged when its durable lyric override cannot be recorded`() = runTest {
        CoverUrlMapper.installForTest(CoverUrlMapper.createForTest())
        try {
            val storage = assertRejectedSecureHistoryChange(
                fail = { storage ->
                    doAnswer { throw SyncStorageUnavailableException() }.`when`(storage)
                        .recordLyricOverrides(anyList())
                },
                change = { repository ->
                    val song = entry(1).toSongItem()
                    repository.updateSongMetadata(song, song.copy(name = "edited", lyricSyncEdited = true,
                        lyricSyncRevision = 10L, matchedLyric = "edited lyric"), triggerSync = false)
                }
            )
            verify(storage).recordLyricOverrides(anyList())
        } finally {
            CoverUrlMapper.installForTest(null)
        }
    }

    @Test
    fun `songs edited together are written to the history once`() = runTest {
        CoverUrlMapper.installForTest(CoverUrlMapper.createForTest())
        try {
            val room = mockPlayHistoryRoomStore()
            var primary = listOf(entry(3), entry(2), entry(1))
            `when`(room.readIfRoomPrimary()).thenAnswer { primary }
            var writes = 0
            doAnswer { primary = it.getArgument(1); writes++; Unit }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
            Fixture(room, this).use { fixture ->
                val edits = listOf(1L, 3L, 9L).map { id ->
                    entry(id).toSongItem().let { it to it.copy(customName = "edited $id", lyricSyncEdited = true, lyricSyncRevision = id, matchedLyric = "lyric $id") }
                }
                fixture.repository.updateSongsMetadata(edits, triggerSync = false)
                runCurrent()

                assertEquals(listOf("edited 3", null, "edited 1"), primary.map { it.customName })
                assertEquals(1, writes)
                val recorded = mockingDetails(fixture.storage).invocations.single { it.method.name == "recordLyricOverrides" }
                assertEquals("also for songs that were never played", listOf("lyric 1", "lyric 3", "lyric 9"),
                    recorded.getArgument<List<SyncSong>>(0).map { it.matchedLyric })
            }
        } finally {
            CoverUrlMapper.installForTest(null)
        }
    }

    @Test
    fun `an edit that comes from another copy of the song keeps the row's own source and position`() = runTest {
        CoverUrlMapper.installForTest(CoverUrlMapper.createForTest())
        try {
            val online = entry(1).copy(resumePositionMs = 1_000L)
            val path = "/music/1.mp3"
            val file = online.copy(
                name = "file name", album = "Downloads", mediaUri = path, localFilePath = path, localFileName = "1.mp3",
                sourceStableKey = online.toSongItem().stableKey(), playedAt = 2L, resumePositionMs = 2_000L
            )
            val moved = file.copy(id = 9L, mediaUri = "/music/9.mp3", localFilePath = "/music/9.mp3", playedAt = 3L)
            assertTrue("all are the same song", listOf(file, moved).all { it.toSongItem().sameIdentityAs(online.toSongItem()) })
            val room = mockPlayHistoryRoomStore()
            var primary = listOf(moved, file, online)
            `when`(room.readIfRoomPrimary()).thenAnswer { primary }
            doAnswer { primary = it.getArgument(1); Unit }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
            Fixture(room, this).use { fixture ->
                val edited = file.toSongItem().copy(customName = "Edited", matchedLyric = "lyric")
                for (row in listOf(online, moved)) {
                    fixture.repository.updateSongMetadata(row.toSongItem(), edited, triggerSync = false)
                }
                runCurrent()

                assertEquals(
                    listOf(moved.copy(customName = "Edited", matchedLyric = "lyric"), file, online.copy(customName = "Edited", matchedLyric = "lyric")),
                    primary
                )
                // 同一个文件读出来的新信息仍然整个换上
                fixture.repository.updateSongMetadata(file.toSongItem(), file.toSongItem().copy(album = "Real album"), triggerSync = false)
                runCurrent()
                assertEquals(listOf("Downloads", "Real album", "netease"), primary.map { it.album })
            }
        } finally {
            CoverUrlMapper.installForTest(null)
        }
    }

    private suspend fun TestScope.assertSavedHistoryOnCleanupFailure(
        expectedPosition: Long = 0L,
        failure: Exception = SyncStorageUnavailableException(),
        change: (PlayHistoryRepository, SongItem, Long) -> Unit
    ) {
        val room = mockPlayHistoryRoomStore()
        var primary = emptyList<PlayedEntry>()
        `when`(room.readIfRoomPrimary()).thenAnswer { primary }
        doAnswer { primary = it.getArgument(1); Unit }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        var unavailable = true
        val storage = historyStorageWithDurableDeletions { failure.takeIf { unavailable } }
        val deletion = SyncRecentPlayDeletion(3L, "netease", deletedAt = 2L, deviceId = "other-device")
        storage.addRecentPlayDeletions(listOf(deletion))
        val failures = mutableListOf<Throwable>()
        Fixture(room, this, storage, uncaughtFailures = failures).use { fixture ->
            val song = entry(3).toSongItem()
            change(fixture.repository, song, 100L)
            runCurrent()

            assertEquals(expectedPosition, primary.single().resumePositionMs)
            assertEquals(100L, primary.single().playedAt)
            assertEquals(primary, fixture.repository.syncSnapshot())
            assertEquals(listOf(deletion), storage.getRecentPlayDeletions())
            assertEquals(if (failure is SyncStorageUnavailableException) emptyList() else listOf(failure), failures)
            Fixture(room, storageOverride = storage).use { restarted ->
                assertEquals(primary, restarted.repository.syncSnapshot())
                assertEquals(listOf(deletion), restarted.storage.getRecentPlayDeletions())
            }

            unavailable = false
            change(fixture.repository, song, 200L)
            runCurrent()
            assertTrue(storage.getRecentPlayDeletions().isEmpty())
            assertEquals(200L, primary.single().playedAt)
            assertEquals(primary, fixture.repository.syncSnapshot())
        }
    }

    private suspend fun TestScope.assertRejectedSecureHistoryChange(
        fail: (SecureTokenStorage) -> Unit,
        change: (PlayHistoryRepository) -> Unit
    ): SecureTokenStorage {
        val original = listOf(entry(2), entry(1))
        val room = mockPlayHistoryRoomStore()
        var primary = original
        `when`(room.readIfRoomPrimary()).thenAnswer { primary }
        doAnswer { primary = it.getArgument(1); Unit }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        val storage = historyStorageWithDurableDeletions()
        val priorDeletion = SyncRecentPlayDeletion(9L, "netease", deletedAt = 2L, deviceId = "other-device")
        storage.addRecentPlayDeletions(listOf(priorDeletion))
        val failures = mutableListOf<Throwable>()
        Fixture(room, this, storage, uncaughtFailures = failures).use { fixture ->
            fail(storage)
            change(fixture.repository)
            runCurrent()

            assertEquals(original, primary)
            assertEquals(original, fixture.repository.syncSnapshot())
            assertEquals(listOf(priorDeletion), storage.getRecentPlayDeletions())
            assertEquals(emptyList<Throwable>(), failures)
        }
        return storage
    }

    @Test
    fun `recording and updating scanned history keeps its selected source after Room reload`() = runTest {
        val reference = "content://media/external/audio/media/3"
        val source = entry(3).toSongItem().copy(
            mediaUri = reference, channelId = "netease", audioId = "3",
            explicitLocalSourceReference = reference
        )
        val room = mockPlayHistoryRoomStore()
        var primary = listOf(source.copy(explicitLocalSourceReference = null).toPlayedEntry(1L))
        `when`(room.readIfRoomPrimary()).thenAnswer { primary }
        doAnswer { primary = it.getArgument(1); Unit }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())

        Fixture(room, testScope = this).use { fixture ->
            fixture.repository.record(source, now = 2L)
            runCurrent()
            assertEquals(reference, fixture.repository.historyFlow.value.single().toSongItem().explicitLocalSourceReference)

            fixture.repository.record(source.copy(name = "Updated title", explicitLocalSourceReference = null), now = 3L)
            runCurrent()
            assertEquals(reference, primary.single().toSongItem().explicitLocalSourceReference)
            Fixture(room).use { restarted ->
                assertEquals(reference, restarted.repository.historyFlow.value.single().toSongItem().explicitLocalSourceReference)
                assertEquals("Updated title", restarted.repository.historyFlow.value.single().name)
            }
        }
    }

    @Test
    fun `changing a history source clears both valid old and stale unrelated provenance`() = runTest {
        val originalReference = "content://media/external/audio/media/3"
        val replacementReference = "content://media/external/audio/media/4"
        val source = entry(3).toSongItem().copy(mediaUri = originalReference,
            explicitLocalSourceReference = originalReference)
        listOf(originalReference, replacementReference).forEach { oldMarker ->
            val room = mockPlayHistoryRoomStore()
            var primary = listOf(source.toPlayedEntry(1L).copy(explicitLocalSourceReference = oldMarker))
            `when`(room.readIfRoomPrimary()).thenAnswer { primary }
            doAnswer { primary = it.getArgument(1); Unit }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())

            Fixture(room, testScope = this).use { fixture ->
                val replacement = source.copy(mediaUri = replacementReference, explicitLocalSourceReference = null)
                fixture.repository.updateSongMetadata(source, replacement, triggerSync = false)
                runCurrent()

                assertEquals(replacementReference, primary.single().mediaUri)
                assertNull(primary.single().explicitLocalSourceReference)
                assertNull(primary.single().toSongItem().explicitLocalSourceReference)
            }
        }
    }

    @Test
    fun `unreadable Room primary cannot replace history from a stale JSON snapshot`() = runTest {
        val room = mockPlayHistoryRoomStore()
        val stale = File(temporary.root, "play_history.json").also { it.writeText(com.google.gson.Gson().toJson(listOf(entry(1)))) }
        val originalBytes = stale.readBytes()
        `when`(room.readIfRoomPrimary()).thenAnswer { throw IOException("primary temporarily unavailable") }

        Fixture(room).use { fixture ->
            assertTrue(fixture.repository.historyFlow.value.isEmpty())
            assertFalse(fixture.repository.updateHistoryIfUnchanged(listOf(entry(2)), 7))
            assertTrue(originalBytes.contentEquals(stale.readBytes()))
            verify(room, never()).writeIncremental(anyList(), anyList(), anyLong())
            verify(room, never()).importLegacyAndPromote(anyList(), anyLong())
            verify(room, never()).markLegacyJsonPrimary(anyLong())
        }
    }

    @Test
    fun `history recovery retries the same primary and publishes every recovered identity`() = runTest {
        val room = mockPlayHistoryRoomStore()
        var unavailable = true
        val complete = listOf(entry(2), entry(1))
        `when`(room.readIfRoomPrimary()).thenAnswer {
            if (unavailable) throw IOException("primary unavailable") else complete
        }
        Fixture(room).use { fixture ->
            assertFalse(fixture.repository.awaitInitialized())
            assertTrue(runCatching { fixture.repository.syncSnapshot() }.exceptionOrNull() is IOException)
            unavailable = false
            assertTrue(fixture.repository.awaitInitialized())
            assertEquals(complete, fixture.repository.syncSnapshot())
            verify(room, never()).importLegacyAndPromote(anyList(), anyLong())
            verify(room, never()).markLegacyJsonPrimary(anyLong())
        }
    }

    @Test
    fun `unknown history refuses local replacement without changing primary or legacy bytes`() = runTest {
        val room = mockPlayHistoryRoomStore()
        `when`(room.readIfRoomPrimary()).thenAnswer { throw IOException("primary unavailable") }
        Fixture(room).use { fixture ->
            assertTrue(runCatching { fixture.repository.updateHistory(listOf(entry(2))) }.exceptionOrNull() is IOException)
            assertTrue(fixture.repository.historyFlow.value.isEmpty())
            assertFalse(File(temporary.root, "play_history.json").exists())
            verify(room, never()).writeIncremental(anyList(), anyList(), anyLong())
            verify(room, never()).importLegacyAndPromote(anyList(), anyLong())
            verify(fixture.storage, never()).markSyncMutation()
        }
    }

    @Test
    fun `history recovery cancellation propagates and cannot import legacy`() = runTest {
        val room = mockPlayHistoryRoomStore()
        `when`(room.readIfRoomPrimary()).thenAnswer { throw IOException("primary unavailable") }
        Fixture(room).use { fixture ->
            val cancelled = CancellationException("recovery cancelled")
            doAnswer { throw cancelled }.`when`(room).readIfRoomPrimary()
            assertCancellation(cancelled, runCatching { fixture.repository.awaitInitialized() }.exceptionOrNull())
            assertTrue(fixture.repository.historyFlow.value.isEmpty())
            verify(room, never()).importLegacyAndPromote(anyList(), anyLong())
            verify(room, never()).markLegacyJsonPrimary(anyLong())
        }
    }

    @Test
    fun `invalid history JSON cannot promote an empty database and repaired JSON can recover`() = runTest {
        val room = mockPlayHistoryRoomStore()
        val file = File(temporary.root, "play_history.json").also { it.writeText("null") }
        Fixture(room).use { fixture ->
            assertFalse(fixture.repository.awaitInitialized())
            verify(room, never()).importLegacyAndPromote(anyList(), anyLong())
            assertEquals("null", file.readText())
            file.writeText(com.google.gson.Gson().toJson(listOf(entry(1))))
            assertTrue(fixture.repository.awaitInitialized())
            assertEquals(listOf(entry(1)), fixture.repository.syncSnapshot())
            verify(room).importLegacyAndPromote(org.mockito.ArgumentMatchers.eq(listOf(entry(1))) ?: emptyList(), anyLong())
        }
    }

    @Test
    fun `ordinary failed history save stays pending until the complete current snapshot is durable`() = runTest {
        val room = mockPlayHistoryRoomStore()
        var primary = listOf(entry(1))
        var roomPrimary = true
        var markerFails = true
        `when`(room.readIfRoomPrimary()).thenAnswer { if (roomPrimary) primary else null }
        doAnswer { throw IOException("Room write unavailable") }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        doAnswer { throw IOException("import unavailable") }.`when`(room).importLegacyAndPromote(anyList(), anyLong())
        doAnswer {
            if (markerFails) throw IOException("primary marker unavailable")
            roomPrimary = false
            Unit
        }.`when`(room).markLegacyJsonPrimary(anyLong())
        Fixture(room).use { fixture ->
            val current = listOf(entry(2), entry(1))
            fixture.repository.updateHistory(current)
            assertEquals(current, fixture.repository.historyFlow.value)
            assertTrue(runCatching { fixture.repository.syncSnapshot() }.exceptionOrNull() is IOException)
            assertFalse(fixture.repository.awaitInitialized())
            assertEquals(listOf(entry(1)), primary)
            markerFails = false
            assertTrue(fixture.repository.awaitInitialized())
            assertEquals(current, fixture.repository.syncSnapshot())
            repeat(2) { assertTrue(fixture.repository.awaitInitialized()) }
            Fixture(room).use { restarted -> assertEquals(current, restarted.repository.syncSnapshot()) }
        }
    }

    @Test
    fun `failed history clear keeps permanent deletions but cannot acknowledge an uncommitted empty snapshot`() = runTest {
        val room = mockPlayHistoryRoomStore()
        var roomPrimary = true
        var markerFails = true
        `when`(room.readIfRoomPrimary()).thenAnswer { if (roomPrimary) listOf(entry(1)) else null }
        doAnswer { throw IOException("Room clear unavailable") }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        doAnswer {
            if (markerFails) throw IOException("marker unavailable")
            roomPrimary = false
            Unit
        }.`when`(room).markLegacyJsonPrimary(anyLong())
        Fixture(room, this).use { fixture ->
            fixture.repository.clear()
            runCurrent()
            assertTrue(fixture.repository.historyFlow.value.isEmpty())
            verify(fixture.storage).addRecentPlayDeletions(anyList())
            assertTrue(runCatching { fixture.repository.syncSnapshot() }.exceptionOrNull() is IOException)
            assertFalse(fixture.repository.awaitInitialized())
            markerFails = false
            assertTrue(fixture.repository.awaitInitialized())
            assertTrue(fixture.repository.syncSnapshot().isEmpty())
            Fixture(room).use { restarted -> assertTrue(restarted.repository.historyFlow.value.isEmpty()) }
        }
    }

    @Test
    fun `committed then cancelled history sync recovers actual rows before later clear`() = runTest {
        val room = mockPlayHistoryRoomStore()
        var primary = listOf(entry(1))
        var cancelAfterCommit = true
        val cancelled = CancellationException("committed before cancellation delivery")
        `when`(room.readIfRoomPrimary()).thenAnswer { primary }
        doAnswer {
            val previous = it.getArgument<List<PlayedEntry>>(0).associateBy { row -> row.id }
            val next = it.getArgument<List<PlayedEntry>>(1).associateBy { row -> row.id }
            val rows = primary.associateBy { row -> row.id }.toMutableMap()
            (previous.keys - next.keys).forEach(rows::remove)
            next.forEach { (id, row) -> if (previous[id] != row) rows[id] = row }
            primary = rows.values.sortedByDescending { row -> row.playedAt }
            if (cancelAfterCommit) { cancelAfterCommit = false; throw cancelled }
            Unit
        }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        Fixture(room, this).use { fixture ->
            assertCancellation(cancelled, runCatching { fixture.repository.updateHistoryIfUnchanged(listOf(entry(2)), 7) }.exceptionOrNull())
            assertEquals(listOf(entry(2)), primary)
            assertTrue(runCatching { fixture.repository.syncSnapshot() }.exceptionOrNull() is IOException)
            assertTrue(fixture.repository.awaitInitialized())
            assertEquals(primary, fixture.repository.syncSnapshot())
            fixture.repository.clear()
            runCurrent()
            assertTrue(fixture.repository.awaitInitialized())
            assertTrue(primary.isEmpty())
            assertTrue(fixture.repository.syncSnapshot().isEmpty())
            verify(room, never()).markLegacyJsonPrimary(anyLong())
        }
    }

    @Test
    fun `committed then cancelled history fallback marker restores actual JSON authority`() = runTest {
        val room = mockPlayHistoryRoomStore()
        var roomPrimary = true
        var cancelAfterMarker = true
        val cancelled = CancellationException("marker committed before cancellation delivery")
        `when`(room.readIfRoomPrimary()).thenAnswer { if (roomPrimary) listOf(entry(1)) else null }
        doAnswer { throw IOException("Room write unavailable") }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        doAnswer {
            roomPrimary = false
            if (cancelAfterMarker) { cancelAfterMarker = false; throw cancelled }
            Unit
        }.`when`(room).markLegacyJsonPrimary(anyLong())
        Fixture(room).use { fixture ->
            assertCancellation(cancelled, runCatching { fixture.repository.updateHistoryIfUnchanged(listOf(entry(2)), 7) }.exceptionOrNull())
            assertTrue(runCatching { fixture.repository.syncSnapshot() }.exceptionOrNull() is IOException)
            assertTrue(fixture.repository.awaitInitialized())
            assertEquals(listOf(entry(2)), fixture.repository.syncSnapshot())
            assertEquals(listOf(entry(2)), fixture.repository.historyFlow.value)
        }
    }

    @Test
    fun `ordinary committed history cancellation retains UI intent and recovers before the next delta`() = runTest {
        val room = mockPlayHistoryRoomStore()
        var primary = listOf(entry(1))
        var unavailable = false
        val previousWrites = mutableListOf<List<PlayedEntry>>()
        val cancelled = CancellationException("ordinary save committed before cancellation")
        `when`(room.readIfRoomPrimary()).thenAnswer {
            if (unavailable) throw IOException("authority temporarily unavailable")
            primary
        }
        doAnswer {
            val previous = it.getArgument<List<PlayedEntry>>(0)
            val next = it.getArgument<List<PlayedEntry>>(1)
            previousWrites += previous
            val rows = primary.associateBy { row -> row.id }.toMutableMap()
            (previous.map { row -> row.id }.toSet() - next.map { row -> row.id }.toSet()).forEach(rows::remove)
            next.forEach { row -> if (row !in previous) rows[row.id] = row }
            primary = rows.values.sortedByDescending { row -> row.playedAt }
            if (previousWrites.size == 1) throw cancelled
            Unit
        }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        Fixture(room).use { fixture ->
            assertCancellation(cancelled, runCatching { fixture.repository.updateHistory(listOf(entry(2))) }.exceptionOrNull())
            unavailable = true
            assertFalse(fixture.repository.awaitInitialized())
            assertTrue(runCatching { fixture.repository.syncSnapshot() }.exceptionOrNull() is IOException)
            assertTrue(runCatching { fixture.repository.updateHistory(listOf(entry(3))) }.exceptionOrNull() is IOException)
            assertEquals(listOf(entry(2)), fixture.repository.historyFlow.value)
            unavailable = false
            assertTrue(fixture.repository.awaitInitialized())
            assertEquals(1, previousWrites.size)
            fixture.repository.updateHistory(listOf(entry(3)))
            assertEquals(listOf(entry(2)), previousWrites.last())
            assertEquals(listOf(entry(3)), primary)
            assertEquals(primary, fixture.repository.syncSnapshot())
            verify(room, never()).markLegacyJsonPrimary(anyLong())
        }
    }

    @Test
    fun `ordinary clear committed then cancelled keeps tombstones and recovers empty authority on reopen`() = runTest {
        val room = mockPlayHistoryRoomStore()
        var primary = listOf(entry(2), entry(1))
        var writes = 0
        val storage = historyStorageWithDurableDeletions()
        `when`(room.readIfRoomPrimary()).thenAnswer { primary }
        doAnswer {
            primary = applyHistoryDelta(primary, it.getArgument(0), it.getArgument(1))
            writes++
            if (writes == 1) throw CancellationException("clear committed before cancellation")
            Unit
        }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        Fixture(room, this, storage).use { fixture ->
            fixture.repository.clear()
            runCurrent()
            assertTrue(primary.isEmpty())
            assertTrue(runCatching { fixture.repository.syncSnapshot() }.exceptionOrNull() is IOException)
            val deletions = storage.getRecentPlayDeletions()
            assertEquals(setOf(1L, 2L), deletions.map { it.songId }.toSet())
            assertTrue(deletions.all { it.deletedAt > 0 && it.deviceId == "device" })
            assertTrue(fixture.repository.awaitInitialized())
            assertTrue(fixture.repository.syncSnapshot().isEmpty())
            assertEquals(1, writes)
            Fixture(room, storageOverride = storage).use { reopened ->
                assertTrue(reopened.repository.syncSnapshot().isEmpty())
                assertEquals(deletions, reopened.storage.getRecentPlayDeletions())
                reopened.repository.updateHistory(listOf(entry(3)))
                assertEquals(listOf(entry(3)), primary)
            }
            assertEquals(deletions, storage.getRecentPlayDeletions())
            verify(room, never()).markLegacyJsonPrimary(anyLong())
        }
    }

    @Test
    fun `ordinary partial remove committed then cancelled retains surviving rows and deletion across reopen`() = runTest {
        val room = mockPlayHistoryRoomStore()
        var primary = listOf(entry(2), entry(1))
        var writes = 0
        val storage = historyStorageWithDurableDeletions()
        `when`(room.readIfRoomPrimary()).thenAnswer { primary }
        doAnswer {
            primary = applyHistoryDelta(primary, it.getArgument(0), it.getArgument(1))
            writes++
            if (writes == 1) throw CancellationException("partial removal committed before cancellation")
            Unit
        }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        Fixture(room, this, storage).use { fixture ->
            fixture.repository.removeSongs(listOf(entry(2).toSongItem()))
            runCurrent()
            assertEquals(listOf(entry(1)), primary)
            assertTrue(runCatching { fixture.repository.syncSnapshot() }.exceptionOrNull() is IOException)
            val deletions = storage.getRecentPlayDeletions()
            assertEquals(listOf(2L), deletions.map { it.songId })
            assertTrue(deletions.single().deletedAt > 0)
            assertEquals("device", deletions.single().deviceId)
            assertTrue(fixture.repository.awaitInitialized())
            assertEquals(primary, fixture.repository.syncSnapshot())
            assertEquals(1, writes)
            Fixture(room, storageOverride = storage).use { reopened ->
                assertEquals(listOf(entry(1)), reopened.repository.syncSnapshot())
                assertEquals(deletions, reopened.storage.getRecentPlayDeletions())
                reopened.repository.updateHistory(listOf(entry(3), entry(1)))
                assertEquals(listOf(entry(3), entry(1)), primary)
            }
            assertEquals(deletions, storage.getRecentPlayDeletions())
            verify(room, never()).markLegacyJsonPrimary(anyLong())
        }
    }

    @Test
    fun `failed fallback marker never acknowledges and same epoch retries before restart`() = runTest {
        val room = mockPlayHistoryRoomStore()
        val original = listOf(entry(1))
        val replacement = listOf(entry(2))
        var roomPrimary = true
        var markerFails = true
        var markerAttempts = 0
        `when`(room.readIfRoomPrimary()).thenAnswer { if (roomPrimary) original else null }
        doAnswer { throw IOException("Room write failed") }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        doAnswer { throw IOException("Room import unavailable") }.`when`(room).importLegacyAndPromote(anyList(), anyLong())
        doAnswer {
            markerAttempts++
            if (markerFails) throw IOException("marker write failed")
            roomPrimary = false
            Unit
        }.`when`(room).markLegacyJsonPrimary(anyLong())

        Fixture(room).use { fixture ->
            repeat(2) {
                assertTrue(runCatching { fixture.repository.updateHistoryIfUnchanged(replacement, 7) }.exceptionOrNull() is IOException)
                assertEquals(original, fixture.repository.historyFlow.value)
                Fixture(room).use { restarted -> assertEquals(original, restarted.repository.historyFlow.value) }
            }
            assertEquals(2, markerAttempts)
            assertEquals(7L, fixture.storage.getSyncMutationVersion())
            markerFails = false
            assertTrue(fixture.repository.updateHistoryIfUnchanged(replacement, 7))
            assertEquals(replacement, fixture.repository.historyFlow.value)
            Fixture(room).use { restarted -> assertEquals(replacement, restarted.repository.historyFlow.value) }
        }
    }

    @Test
    fun `failed JSON cannot switch primary and repaired JSON can retry same epoch`() = runTest {
        val room = mockPlayHistoryRoomStore()
        val original = listOf(entry(1))
        `when`(room.readIfRoomPrimary()).thenReturn(original)
        doAnswer { throw IOException("Room write failed") }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        val file = File(temporary.root, "play_history.json")
        assertTrue(file.mkdir())
        val blocker = File(file, "blocker").also { it.writeText("blocked") }
        Fixture(room).use { fixture ->
            repeat(2) {
                assertTrue(runCatching { fixture.repository.updateHistoryIfUnchanged(listOf(entry(2)), 7) }.exceptionOrNull() is IOException)
                assertEquals(original, fixture.repository.historyFlow.value)
            }
            verify(room, never()).markLegacyJsonPrimary(anyLong())
            Fixture(room).use { restarted -> assertEquals(original, restarted.repository.historyFlow.value) }
            assertTrue(blocker.delete())
            assertTrue(file.delete())
            assertTrue(fixture.repository.updateHistoryIfUnchanged(listOf(entry(2)), 7))
            verify(room).markLegacyJsonPrimary(anyLong())
        }
    }

    @Test
    fun `cancelled Room write preserves cancellation and cannot write fallback`() = runTest {
        val room = mockPlayHistoryRoomStore()
        val original = listOf(entry(1))
        val cancellation = CancellationException("cancelled Room write")
        `when`(room.readIfRoomPrimary()).thenReturn(original)
        doAnswer { throw cancellation }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        Fixture(room).use { fixture ->
            repeat(2) {
                assertCancellation(cancellation, runCatching { fixture.repository.updateHistoryIfUnchanged(listOf(entry(2)), 7) }.exceptionOrNull())
                assertEquals(original, fixture.repository.historyFlow.value)
            }
            assertFalse(File(temporary.root, "play_history.json").exists())
            verify(room, never()).markLegacyJsonPrimary(anyLong())
        }
    }

    @Test
    fun `cancelled fallback marker is not acknowledged and retries without replacing memory`() = runTest {
        val room = mockPlayHistoryRoomStore()
        val original = listOf(entry(1))
        val cancellation = CancellationException("cancelled marker write")
        `when`(room.readIfRoomPrimary()).thenReturn(original)
        doAnswer { throw IOException("Room write failed") }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        doAnswer { throw cancellation }.`when`(room).markLegacyJsonPrimary(anyLong())
        Fixture(room).use { fixture ->
            repeat(2) {
                assertCancellation(cancellation, runCatching { fixture.repository.updateHistoryIfUnchanged(listOf(entry(2)), 7) }.exceptionOrNull())
                assertEquals(original, fixture.repository.historyFlow.value)
            }
        }
    }

    @Test
    fun `successful Room save publishes and persists without legacy fallback`() = runTest {
        val room = mockPlayHistoryRoomStore()
        var primary = listOf(entry(1))
        `when`(room.readIfRoomPrimary()).thenAnswer { primary }
        doAnswer { primary = it.getArgument(1); Unit }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        Fixture(room).use { fixture ->
            assertTrue(fixture.repository.updateHistoryIfUnchanged(listOf(entry(2)), 7))
            assertEquals(primary, fixture.repository.historyFlow.value)
            Fixture(room).use { restarted -> assertEquals(primary, restarted.repository.historyFlow.value) }
            assertFalse(File(temporary.root, "play_history.json").exists())
            verify(room, never()).markLegacyJsonPrimary(anyLong())
        }
    }

    @Test
    fun `cancelled ordinary save retries the same Flow and epoch before acknowledging durability`() = runTest {
        val room = mockPlayHistoryRoomStore()
        var primary = listOf(entry(1))
        var roomPrimary = true
        var attempts = 0
        val cancellation = CancellationException("ordinary Room save cancelled")
        `when`(room.readIfRoomPrimary()).thenAnswer { if (roomPrimary) primary else null }
        doAnswer {
            attempts++
            if (attempts == 1) throw cancellation
            val previous = it.getArgument<List<PlayedEntry>>(0)
            val next = it.getArgument<List<PlayedEntry>>(1)
            if (previous != next) primary = next
            Unit
        }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())
        doAnswer { throw IOException("Room import unavailable") }.`when`(room).importLegacyAndPromote(anyList(), anyLong())
        doAnswer { roomPrimary = false; Unit }.`when`(room).markLegacyJsonPrimary(anyLong())

        Fixture(room).use { fixture ->
            val replacement = listOf(entry(2))
            assertCancellation(cancellation, runCatching { fixture.repository.updateHistory(replacement) }.exceptionOrNull())
            assertEquals(replacement, fixture.repository.historyFlow.value)
            assertEquals(listOf(entry(1)), primary)
            assertFalse(File(temporary.root, "play_history.json").exists())
            verify(room, never()).markLegacyJsonPrimary(anyLong())
            Fixture(room).use { restarted -> assertEquals(primary, restarted.repository.historyFlow.value) }

            assertTrue(runCatching { fixture.repository.syncSnapshot() }.exceptionOrNull() is IOException)
            assertTrue(fixture.repository.awaitInitialized())
            assertTrue(fixture.repository.updateHistoryIfUnchanged(fixture.repository.historyFlow.value, 7))
            assertEquals(2, attempts)
            assertEquals(7L, fixture.storage.getSyncMutationVersion())
            Fixture(room).use { restarted -> assertEquals(replacement, restarted.repository.historyFlow.value) }
        }
    }

    @Test
    fun `construction does not wait for the history read and an early write merges into it`() = runTest {
        val room = mockPlayHistoryRoomStore()
        val readStarted = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val persisted = CountDownLatch(1)
        val stored = listOf(entry(2), entry(1))
        val writes = mutableListOf<Pair<List<PlayedEntry>, List<PlayedEntry>>>()
        `when`(room.readIfRoomPrimary()).thenAnswer {
            readStarted.countDown()
            releaseRead.await()
            stored
        }
        doAnswer { invocation ->
            writes += invocation.getArgument<List<PlayedEntry>>(0) to invocation.getArgument<List<PlayedEntry>>(1)
            persisted.countDown()
            Unit
        }.`when`(room).writeIncremental(anyList(), anyList(), anyLong())

        Fixture(room, awaitInitialLoad = false).use { fixture ->
            assertTrue(readStarted.await(5, TimeUnit.SECONDS))
            assertTrue(fixture.repository.historyFlow.value.isEmpty())
            fixture.repository.updateRememberedPlaybackPosition(entry(3).toSongItem(), 1_000L, now = 3L)
            releaseRead.countDown()

            assertTrue(persisted.await(5, TimeUnit.SECONDS))
            val recent = entry(3).toSongItem().toPlayedEntry(3L).copy(resumePositionMs = 1_000L)
            assertEquals(listOf(stored to listOf(recent) + stored), writes)
            assertTrue(fixture.repository.awaitInitialized())
            assertEquals(listOf(recent) + stored, fixture.repository.syncSnapshot())
        }
    }

    private fun assertCancellation(expected: CancellationException, actual: Throwable?) {
        assertTrue(actual is CancellationException)
        assertEquals(expected.message, actual?.message)
    }

    private fun historyStorageWithDurableDeletions(removeFailure: () -> Exception? = { null }): SecureTokenStorage {
        val storage = mock(SecureTokenStorage::class.java)
        var deletions = emptyList<SyncRecentPlayDeletion>()
        `when`(storage.getRecentPlayDeletions()).thenAnswer { deletions }
        doAnswer {
            deletions = (deletions + it.getArgument<List<SyncRecentPlayDeletion>>(0))
                .distinctBy { deletion -> deletion.songId }
            Unit
        }.`when`(storage).addRecentPlayDeletions(anyList())
        doAnswer {
            removeFailure()?.let { error -> throw error }
            val identity = it.getArgument<SongIdentity>(0)
            deletions = deletions.filterNot { deletion ->
                SongIdentity(deletion.songId, deletion.album, deletion.mediaUri) == identity
            }
            Unit
        }.`when`(storage).removeRecentPlayDeletion(any(SongIdentity::class.java) ?: SongIdentity(0L, "", null))
        doAnswer { deletions = emptyList(); Unit }.`when`(storage).clearAll()
        return storage
    }

    private fun applyHistoryDelta(
        primary: List<PlayedEntry>, previous: List<PlayedEntry>, next: List<PlayedEntry>
    ): List<PlayedEntry> {
        val rows = primary.associateBy { it.id }.toMutableMap()
        val nextIds = next.map { it.id }.toSet()
        previous.filter { it.id !in nextIds }.forEach { rows.remove(it.id) }
        next.filter { it !in previous }.forEach { rows[it.id] = it }
        return rows.values.sortedByDescending { it.playedAt }
    }

    private inner class Fixture(
        room: PlayHistoryRoomStore,
        testScope: TestScope? = null,
        storageOverride: SecureTokenStorage? = null,
        awaitInitialLoad: Boolean = true,
        uncaughtFailures: MutableList<Throwable>? = null
    ) : Closeable {
        val storage = storageOverride ?: mock(SecureTokenStorage::class.java)
        val context = mock(Context::class.java)
        val repository: PlayHistoryRepository
        private val ownedScope: CoroutineScope
        private val initialScope: CoroutineScope
        init {
            `when`(context.applicationContext).thenReturn(context)
            `when`(context.filesDir).thenReturn(temporary.root)
            `when`(storage.getSyncMutationVersion()).thenReturn(7L)
            `when`(storage.getOrCreateDeviceId()).thenReturn("device")
            repository = PlayHistoryRepository.createForTest(context, room, storageFactory = { storage })
            if (awaitInitialLoad) runBlocking { repository.awaitInitialLoad() }
            ownedScope = CoroutineScope(
                if (testScope == null) SupervisorJob() + Dispatchers.IO
                else SupervisorJob(testScope.backgroundScope.coroutineContext[Job]) + StandardTestDispatcher(testScope.testScheduler) +
                    if (uncaughtFailures == null) EmptyCoroutineContext else CoroutineExceptionHandler { _, error -> uncaughtFailures += error }
            )
            initialScope = repository.replaceScopeForTest(ownedScope)
            // 没有测试调度器时初始加载可能仍在原作用域上运行，留到 close 再取消
            if (testScope != null) initialScope.cancel()
        }
        override fun close() {
            initialScope.cancel()
            ownedScope.cancel()
        }
    }

    private fun entry(id: Long) = PlayedEntry(id = id, name = "song $id", artist = "artist", album = "netease",
        albumId = 1L, durationMs = 100L, coverUrl = null, playedAt = id)
}
