package moe.ouom.neriplayer.core.player.persistence

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.Gson
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.PLAYBACK_QUEUE_MAIN
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PersistedPlaybackState
import moe.ouom.neriplayer.data.model.playback.PersistedSongItem
import moe.ouom.neriplayer.data.model.playback.PersistedState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackQueueRoomStoreRobolectricTest {
    private lateinit var database: NeriUserDataDatabase
    private lateinit var store: PlaybackQueueRoomStore

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Application>(),
            NeriUserDataDatabase::class.java
        ).allowMainThreadQueries().build()
        store = PlaybackQueueRoomStore(database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `snapshot is only read once room is the primary store`() = runBlocking {
        assertFalse(store.isRoomPrimary())
        assertNull(store.readSnapshotIfRoomPrimary())

        store.clear(now = 10L)

        assertTrue(store.isRoomPrimary())
        assertNull(store.readIfRoomPrimary())
    }

    @Test
    fun `shuffled queue round trips with its restore playlist`() = runBlocking {
        val state = PersistedState(
            playlist = listOf(song(1L, MusicPlatform.QQ_MUSIC), song(2L, null)),
            index = 1,
            mediaUrl = "https://example.test/2",
            positionMs = 3_000L,
            shouldResumePlayback = true,
            repeatMode = 2,
            shuffleEnabled = true,
            shuffleRestorePlaylist = listOf(song(2L, null), song(1L, MusicPlatform.QQ_MUSIC)),
            shuffleRestoreIndex = 0
        )

        store.replaceSnapshot(state, now = 20L)
        val snapshot = store.readSnapshotIfRoomPrimary()

        assertEquals(state, snapshot?.state)
        assertEquals(20L, snapshot?.updatedAt)
    }

    @Test
    fun `queues longer than one read page keep every song in order`() = runBlocking {
        val playlist = (1L..200L).map { song(it, null) }
        val state = PersistedState(
            playlist = playlist, index = 150,
            shuffleEnabled = true, shuffleRestorePlaylist = playlist.reversed() + song(201L, null), shuffleRestoreIndex = 49
        )

        store.replaceSnapshot(state, now = 20L)

        assertEquals(state, store.readIfRoomPrimary())
    }

    @Test
    fun `main and shuffle queues share the labels of their songs after a restore`() = runBlocking {
        val songs = (1L..150L).map { song(it, null).copy(artist = "one artist", album = "one album", coverUrl = "https://example.test/c.jpg") }
        val state = PersistedState(
            playlist = songs, index = 0, shuffleEnabled = true, shuffleRestorePlaylist = songs.reversed(), shuffleRestoreIndex = 0
        )
        store.replaceSnapshot(state, now = 20L)

        val restored = requireNotNull(store.readIfRoomPrimary())

        assertEquals(state, restored)
        val before = requireNotNull(restored.shuffleRestorePlaylist).reversed()
        restored.playlist.forEachIndexed { index, song ->
            assertSame(restored.playlist[0].artist, song.artist)
            assertSame(restored.playlist[0].album, song.album)
            assertSame(restored.playlist[0].coverUrl, song.coverUrl)
            assertSame(song.name, before[index].name)
        }
    }

    @Test
    fun `main and shuffle queues share lyric text after a restore`() = runBlocking {
        val lyric = "[00:01.00]队列里的同一段歌词\n".repeat(20)
        val edited = song(1L, MusicPlatform.QQ_MUSIC).copy(
            matchedLyric = lyric, matchedTranslatedLyric = lyric, matchedRomanizedLyric = lyric,
            originalLyric = lyric, originalTranslatedLyric = lyric, originalRomanizedLyric = lyric
        )
        store.replaceSnapshot(
            PersistedState(
                playlist = listOf(edited), index = 0,
                shuffleEnabled = true, shuffleRestorePlaylist = listOf(edited), shuffleRestoreIndex = 0
            ),
            now = 20L
        )

        val state = requireNotNull(store.readSnapshotIfRoomPrimary()).state
        val restored = state.playlist + requireNotNull(state.shuffleRestorePlaylist)

        val expected = restored.first().matchedLyric
        assertEquals(lyric, expected)
        restored.forEach { song ->
            listOf(
                song.matchedLyric, song.matchedTranslatedLyric, song.matchedRomanizedLyric,
                song.originalLyric, song.originalTranslatedLyric, song.originalRomanizedLyric
            ).forEach { assertSame(expected, it) }
        }
    }

    @Test
    fun `room main and shuffle queues retain explicit sources across incremental playback updates`() = runBlocking {
        val reference = "content://media/external/audio/media/7"
        val scanned = SongItem(
            id = 7L, name = "Scanned", artist = "Artist", album = "Album", albumId = 0L,
            durationMs = 180_000L, coverUrl = null, mediaUri = reference,
            localFilePath = "/storage/emulated/0/Music/scanned.flac", channelId = "netease", audioId = "7",
            explicitLocalSourceReference = reference, subtitle = "译名"
        )
        store.replaceSnapshot(PersistedState(
            playlist = listOf(scanned.toPersistedSongItem()), index = 0, shuffleEnabled = true,
            shuffleRestorePlaylist = listOf(scanned.toPersistedSongItem()), shuffleRestoreIndex = 0
        ), now = 21L)
        store.updatePlaybackState(PersistedPlaybackState(index = 0, positionMs = 1_500L,
            shouldResumePlayback = true, shuffleEnabled = true), shuffleRestoreIndex = 0, now = 22L)

        val restored = requireNotNull(store.readIfRoomPrimary())

        assertEquals(reference, restored.playlist.single().toSongItem().explicitLocalSourceReference)
        assertEquals("译名", restored.playlist.single().toSongItem().subtitle)
        assertEquals("译名", restored.shuffleRestorePlaylist?.single()?.toSongItem()?.subtitle)
        assertEquals(reference, restored.shuffleRestorePlaylist?.single()?.toSongItem()?.explicitLocalSourceReference)
        assertEquals(1_500L, restored.positionMs)
        assertTrue(restored.shouldResumePlayback)
    }

    @Test
    fun `room drops stale explicit markers on both write and read boundaries`() = runBlocking {
        val reference = "content://media/external/audio/media/7"
        val stale = "content://media/external/audio/media/8"
        val selected = song(7L, null).copy(mediaUri = reference, explicitLocalSourceReference = stale)

        store.replaceSnapshot(PersistedState(playlist = listOf(selected), index = 0), now = 23L)

        assertNull(store.readIfRoomPrimary()?.playlist?.single()?.explicitLocalSourceReference)
        val dao = database.playbackQueueDao()
        assertNull(dao.getSongs(PLAYBACK_QUEUE_MAIN).single().explicitLocalSourceReference)
        dao.upsertSongs(dao.getSongs(PLAYBACK_QUEUE_MAIN).map { it.copy(explicitLocalSourceReference = stale) })
        assertNull(store.readIfRoomPrimary()?.playlist?.single()?.explicitLocalSourceReference)
    }

    @Test
    fun `playback updates store the shuffle restore index only while shuffle stays on`() = runBlocking {
        store.replaceSnapshot(
            PersistedState(
                playlist = listOf(song(1L, null)),
                index = 0,
                shuffleEnabled = true,
                shuffleRestorePlaylist = listOf(song(1L, null)),
                shuffleRestoreIndex = 0
            ),
            now = 30L
        )

        store.updatePlaybackState(PersistedPlaybackState(index = 0, positionMs = 500L, shuffleEnabled = true), shuffleRestoreIndex = 2, now = 31L)
        val stillShuffled = store.readIfRoomPrimary()
        store.updatePlaybackState(PersistedPlaybackState(index = 0, shuffleEnabled = false), shuffleRestoreIndex = 2, now = 32L)
        val unshuffled = store.readIfRoomPrimary()

        assertEquals(2, stillShuffled?.shuffleRestoreIndex)
        assertEquals(500L, stillShuffled?.positionMs)
        assertNull(unshuffled?.shuffleRestoreIndex)
        assertNull(unshuffled?.shuffleRestorePlaylist)
    }

    @Test
    fun `saving only the changed songs leaves the same queue as writing all of them`() = runBlocking {
        val random = Random(20_261_229)
        val queue = PlayerQueueStateStore(AppQueueSongIdentity)
        // 有几首歌排了两次，后一份还没有缓存歌词
        queue.publish((1L..30L).map(::playedSong) + (1L..10L).map { playedSong(it).copy(matchedLyric = null) }, 0)
        val writer = PlaybackStateWriter()
        val files = ApplicationProvider.getApplicationContext<Application>().cacheDir
        val legacy = PlaybackQueueLegacyStore(File(files, "queue.json"), File(files, "playback.json"), Gson())
        var partialWrites = 0
        val counted = object : PlaybackQueueStateStore by store {
            override suspend fun updateSongs(
                songs: List<PersistedQueueSong>, state: PersistedPlaybackState, shuffleRestoreIndex: Int?, now: Long
            ) {
                partialWrites++
                store.updateSongs(songs, state, shuffleRestoreIndex, now)
            }
        }
        suspend fun save(positionMs: Long): PlaybackStatePersistenceSnapshot {
            val session = queue.sessionSnapshot()
            val playback = PersistedPlaybackState(session.queue.currentIndex, positionMs = positionMs)
            return PlaybackStatePersistenceSnapshot(session, playback, keepShuffleMode = true).also { writer.write(it, counted, legacy) }
        }

        repeat(120) { step ->
            queue.changeRandomly(random, step)
            save(positionMs = step * 2L)
            queue.updateSongMatching(queue.snapshot().playlist.random(random)) { it.copy(name = "Edit $step", matchedLyric = "[00:00.00]edit $step") }
            val saved = save(positionMs = step * 2L + 1L)

            assertEquals("step $step", saved.toPersistedState(), store.readIfRoomPrimary())
        }
        assertTrue("one edited song must not rewrite the queue, partial writes: $partialWrites", partialWrites >= 120)
    }

    private fun PlayerQueueStateStore.changeRandomly(random: Random, step: Int) {
        val now = snapshot()
        val songs = now.playlist
        when (random.nextInt(5)) {
            0 -> select(random.nextInt(songs.size))
            1 -> select((now.currentIndex + 1) % songs.size)
            2 -> publish(songs.toMutableList().also { it.add(random.nextInt(songs.size), it.removeAt(random.nextInt(songs.size))) }, now.currentIndex)
            3 -> publish(songs + playedSong(1_000L + step), now.currentIndex)
            else -> setLocalShuffle(!sessionSnapshot().shuffleEnabled, songs[now.currentIndex]) { it.shuffle(random) }
        }
    }

    /** 双数的歌只在播放时才存歌词 */
    private fun playedSong(id: Long) = SongItem(
        id, "Song $id", "Artist", "Album", 0L, 120_000L, null,
        matchedLyric = "[00:00.00]line $id", lyricSyncEdited = false.takeIf { id % 2L == 0L }
    )

    @Test
    fun `playback update on an empty store creates a fresh state`() = runBlocking {
        store.updatePlaybackState(PersistedPlaybackState(index = 3, shuffleEnabled = true), shuffleRestoreIndex = null, now = 40L)

        val state = store.readIfRoomPrimary()

        assertEquals(3, state?.index)
        assertNull(state?.shuffleRestoreIndex)
        assertEquals(emptyList<PersistedSongItem>(), state?.playlist)
    }

    @Test
    fun `unknown stored lyric source is dropped and legacy cutover hides the snapshot`() = runBlocking {
        store.replaceSnapshot(PersistedState(playlist = listOf(song(5L, MusicPlatform.CLOUD_MUSIC)), index = 0), now = 50L)
        val dao = database.playbackQueueDao()
        dao.upsertSongs(dao.getSongs(PLAYBACK_QUEUE_MAIN).map { it.copy(matchedLyricSource = "RETIRED_SOURCE") })

        assertNull(store.readIfRoomPrimary()?.playlist?.single()?.matchedLyricSource)

        store.markLegacyJsonPrimary(now = 51L)

        assertFalse(store.isRoomPrimary())
        assertNull(store.readIfRoomPrimary())
    }

    @Test
    fun `restored state prefers the newer of room and legacy snapshots`() {
        val room = PlaybackQueueRoomSnapshot(PersistedState(playlist = listOf(song(1L, null)), index = 0), updatedAt = 100L)
        val older = PlaybackQueueLegacySnapshot(PersistedState(playlist = listOf(song(2L, null)), index = 0), updatedAt = 99L)
        val sameAge = older.copy(updatedAt = 100L)

        assertEquals(older.state, selectRestoredPlaybackState(roomPrimary = false, roomSnapshot = room, legacySnapshot = older))
        assertNull(selectRestoredPlaybackState(roomPrimary = true, roomSnapshot = null, legacySnapshot = null))
        assertEquals(room.state, selectRestoredPlaybackState(roomPrimary = true, roomSnapshot = room, legacySnapshot = null))
        assertEquals(room.state, selectRestoredPlaybackState(roomPrimary = true, roomSnapshot = room, legacySnapshot = older))
        assertEquals(sameAge.state, selectRestoredPlaybackState(roomPrimary = true, roomSnapshot = room, legacySnapshot = sameAge))
    }

    private fun song(id: Long, lyricSource: MusicPlatform?) = PersistedSongItem(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 120_000L,
        coverUrl = null,
        matchedLyric = "[00:00.00]line",
        matchedLyricSource = lyricSource,
        matchedSongId = lyricSource?.let { "remote-$id" }
    )
}
