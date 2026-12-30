package moe.ouom.neriplayer.core.player.persistence
import moe.ouom.neriplayer.data.model.playback.PersistedPlaybackState
import moe.ouom.neriplayer.data.model.playback.PersistedSongItem
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class PlaybackStatePersistenceSnapshotTest {
    @Test
    fun `unselected user lyric edits survive queue persistence`() {
        val edited = song(2L).copy(matchedLyric = "edit", matchedRomanizedLyric = "romanized", lyricSyncEdited = true, lyricSyncRevision = 20L)
        val cached = song(1L).copy(matchedLyric = "cache", lyricSyncEdited = false)
        val persisted = edited.toPersistedSongItem(includeLyrics = false)
        assertEquals("edit", persisted.toSongItem().matchedLyric)
        assertEquals("romanized", persisted.toSongItem().matchedRomanizedLyric)
        assertEquals(20L, persisted.toSongItem().lyricSyncRevision)
        assertNull(cached.toPersistedSongItem(includeLyrics = false).matchedLyric)
    }

    @Test
    fun `unselected legacy overrides retain full lyrics until provenance migration`() {
        val legacy = song(2L).copy(
            matchedLyric = "old user edit", originalLyric = "base",
            matchedTranslatedLyric = "edited translation", originalTranslatedLyric = "base translation",
            matchedRomanizedLyric = "edited romanized", originalRomanizedLyric = "base romanized"
        )
        val restored = legacy.toPersistedSongItem(includeLyrics = false).toSongItem()
        assertEquals("old user edit", restored.matchedLyric)
        assertEquals("edited translation", restored.matchedTranslatedLyric)
        assertEquals("edited romanized", restored.matchedRomanizedLyric)
        assertEquals("base", restored.originalLyric)
        assertNull(restored.lyricSyncEdited)
        assertNull(song(1L).copy(matchedLyric = "cache", originalLyric = "cache", lyricSyncEdited = false)
            .toPersistedSongItem(includeLyrics = false).matchedLyric)
        val unconfirmed = song(1L).copy(matchedLyric = "unknown", originalLyric = "unknown")
        assertEquals(unconfirmed, unconfirmed.toPersistedSongItem(includeLyrics = false).toSongItem())
    }
    @Test
    fun `empty snapshots clear storage once and clear again when playback state changes`() {
        val empty = PlayerQueueSnapshot.EMPTY
        val previous = PlaybackStatePersistenceSnapshot(empty, PersistedPlaybackState(-1), null, -1)
        val changed = PlaybackStatePersistenceSnapshot(empty, PersistedPlaybackState(-1, positionMs = 1L), null, -1)
        val nonempty = PlaybackStatePersistenceSnapshot(
            PlayerQueueSnapshot.from(listOf(song(1L)), 0), PersistedPlaybackState(0), null, -1
        )

        assertEquals(PlaybackStateWrite.CLEAR, previous.writeAfter(null))
        assertEquals(PlaybackStateWrite.CLEAR, previous.writeAfter(nonempty))
        assertEquals(PlaybackStateWrite.NONE, previous.writeAfter(previous))
        assertEquals(PlaybackStateWrite.CLEAR, changed.writeAfter(previous))
    }

    @Test
    fun `restore selection prefers current identity and otherwise preserves an available fallback`() {
        val restore = listOf(song(2L), song(1L))
        val cases = listOf(
            Triple(listOf(song(1L)), 0, 1),
            Triple(listOf(song(3L)), 0, 0),
            Triple(listOf(song(1L)), -1, 0)
        )
        cases.forEach { (songs, selected, expected) ->
            val state = PlaybackStatePersistenceSnapshot(
                PlayerQueueSnapshot.from(songs, selected),
                PersistedPlaybackState(selected, shuffleEnabled = true), restore, 0
            ).toPersistedState()
            assertEquals(expected, state.shuffleRestoreIndex)
        }
        val withoutFallback = PlaybackStatePersistenceSnapshot(
            PlayerQueueSnapshot.from(listOf(song(3L)), 0),
            PersistedPlaybackState(0, shuffleEnabled = true), restore, -1
        ).toPersistedState()
        assertNull(withoutFallback.shuffleRestoreIndex)
    }

    @Test
    fun `a song repeated in the original order is restored at the copy that was playing`() {
        val restore = listOf(song(1L), song(2L), song(1L), song(3L))
        for ((fallback, expected) in listOf(2 to 2, 0 to 0, 1 to 0, 9 to 0)) {
            val state = PlaybackStatePersistenceSnapshot(
                PlayerQueueSnapshot.from(listOf(song(1L), song(3L)), 0),
                PersistedPlaybackState(0, shuffleEnabled = true), restore, fallback
            ).toPersistedState()
            assertEquals(expected, state.shuffleRestoreIndex)
        }
    }

    @Test
    fun `another copy of a repeated song is saved at its own place`() {
        val restore = listOf(song(1L), song(2L), song(1L), song(3L))
        val queue = listOf(song(1L), song(3L), song(2L), song(1L))
        for ((start, expected) in listOf(2 to 0, 0 to 2)) {
            val state = PlaybackStatePersistenceSnapshot(
                PlayerQueueSnapshot.from(queue, 3), PersistedPlaybackState(3, shuffleEnabled = true), restore, start
            ).toPersistedState()
            assertEquals(expected, state.shuffleRestoreIndex)
        }
    }

    @Test
    fun `moving the restore position updates one row while copied playlist storage requires replacement`() {
        val queue = PlayerQueueSnapshot.from(listOf(song(1L)), -1)
        val playback = PersistedPlaybackState(-1, shuffleEnabled = true)
        val previous = PlaybackStatePersistenceSnapshot(queue, playback, listOf(song(1L)), 0)
        val fallbackChanged = PlaybackStatePersistenceSnapshot(queue, playback, listOf(song(1L)), 1)
        val copiedQueue = PlaybackStatePersistenceSnapshot(
            PlayerQueueSnapshot.from(queue.playlist, -1), playback, listOf(song(1L)), 0
        )

        assertEquals(PlaybackStateWrite.UPDATE_PLAYBACK, fallbackChanged.writeAfter(previous))
        assertEquals(PlaybackStateWrite.REPLACE_QUEUE, copiedQueue.writeAfter(previous))
    }

    @Test
    fun `persistence rejects mismatched selection and negative progress`() {
        val queue = PlayerQueueSnapshot.from(listOf(song(1L)), 0)
        assertThrows(IllegalArgumentException::class.java) {
            PlaybackStatePersistenceSnapshot(queue, PersistedPlaybackState(-1), null, -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PlaybackStatePersistenceSnapshot(queue, PersistedPlaybackState(0, positionMs = -1L), null, -1)
        }
    }

    @Test
    fun `what a mod only shows is not saved, neither in the queue nor in the order before shuffling`() {
        val original = song(60_001L)
        val shown = original.copy(name = "shown", coverUrl = "https://a.test/shown.jpg").also { SongLabels.remember(original, it) }
        val state = PlaybackStatePersistenceSnapshot(
            PlayerQueueSnapshot.from(listOf(shown, song(1L)), 0), PersistedPlaybackState(0, shuffleEnabled = true), listOf(song(1L), shown), 0
        ).toPersistedState()

        assertEquals(listOf(original.name, song(1L).name), state.playlist.map { it.name })
        assertEquals(listOf(song(1L).coverUrl, original.coverUrl), state.shuffleRestorePlaylist?.map { it.coverUrl })
        assertEquals(1, state.shuffleRestoreIndex)
    }

    @Test
    fun `selection only updates retain the queue reference for incremental persistence`() {
        val store = PlayerQueueStateStore(AppQueueSongIdentity)
        store.publish(listOf(song(1L), song(2L)), 0)
        val before = store.sessionSnapshot()
        val previous = PlaybackStatePersistenceSnapshot(before, PersistedPlaybackState(0), true)
        store.select(1)
        val after = store.sessionSnapshot()
        val updated = PlaybackStatePersistenceSnapshot(after, PersistedPlaybackState(1), true)

        assertSame(before.queue.playlist, after.queue.playlist)
        assertEquals(PlaybackStateWrite.UPDATE_PLAYBACK, updated.writeAfter(previous))
    }

    @Test
    fun `disabled mode persistence omits both session shuffle mode and its restore order`() {
        val store = PlayerQueueStateStore(AppQueueSongIdentity)
        store.publish(listOf(song(1L), song(2L)), 1)
        store.setLocalShuffle(true, song(2L)) { it.reverse() }
        val session = store.sessionSnapshot()
        val state = PlaybackStatePersistenceSnapshot(
            session, PersistedPlaybackState(session.queue.currentIndex), keepShuffleMode = false
        ).toPersistedState()

        assertEquals(listOf(2L, 1L), state.playlist.map { it.id })
        assertEquals(false, state.shuffleEnabled)
        assertNull(state.shuffleRestorePlaylist)
        assertNull(state.shuffleRestoreIndex)
    }

    @Test
    fun `captured queue selection and shuffle order survive later list changes`() {
        val first = song(1L).copy(matchedLyric = "first lyrics", lyricSyncEdited = false)
        val second = song(2L).copy(matchedLyric = "second lyrics", lyricSyncEdited = false)
        val restore = mutableListOf(second, first)
        val queue = PlayerQueueSnapshot.from(listOf(first, second), 0)
        val snapshot = PlaybackStatePersistenceSnapshot(
            queue,
            PersistedPlaybackState(0, positionMs = 42_000L, shuffleEnabled = true),
            restore,
            1
        )
        restore.clear()

        val state = snapshot.toPersistedState()
        assertEquals(listOf(1L, 2L), state.playlist.map { it.id })
        assertEquals(0, state.index)
        assertEquals(42_000L, state.positionMs)
        assertEquals("first lyrics", state.playlist[0].matchedLyric)
        assertNull(state.playlist[1].matchedLyric)
        assertEquals(listOf(2L, 1L), state.shuffleRestorePlaylist?.map { it.id })
        assertEquals(1, state.shuffleRestoreIndex)
        assertNull(state.shuffleRestorePlaylist?.get(0)?.matchedLyric)
        assertEquals("first lyrics", state.shuffleRestorePlaylist?.get(1)?.matchedLyric)
    }

    @Test
    fun `changing only the restore queue still requires a full queue write`() {
        val first = song(1L)
        val second = song(2L)
        val queue = PlayerQueueSnapshot.from(listOf(first, second), 0)
        val playback = PersistedPlaybackState(0, shuffleEnabled = true)
        val previous = PlaybackStatePersistenceSnapshot(queue, playback, listOf(first, second), 0)
        val updated = PlaybackStatePersistenceSnapshot(queue, playback, listOf(second, first), 1)

        assertEquals(PlaybackStateWrite.REPLACE_QUEUE, updated.writeAfter(previous))
    }

    @Test
    fun `only playback changes use the incremental write plan`() {
        val queue = PlayerQueueSnapshot.from(listOf(song(1L)), 0)
        val playback = PersistedPlaybackState(0, positionMs = 1_000L)
        val previous = PlaybackStatePersistenceSnapshot(queue, playback, null, -1)
        val updated = PlaybackStatePersistenceSnapshot(queue, playback.copy(positionMs = 2_000L), null, -1)

        assertEquals(PlaybackStateWrite.REPLACE_QUEUE, previous.writeAfter(null))
        assertEquals(PlaybackStateWrite.NONE, previous.writeAfter(previous))
        assertEquals(PlaybackStateWrite.UPDATE_PLAYBACK, updated.writeAfter(previous))
    }

    @Test
    fun `disabling shuffle omits its obsolete restore data`() {
        val song = song(1L)
        val snapshot = PlaybackStatePersistenceSnapshot(
            PlayerQueueSnapshot.from(listOf(song), 0),
            PersistedPlaybackState(0, shuffleEnabled = false),
            listOf(song),
            0
        )

        assertNull(snapshot.toPersistedState().shuffleRestorePlaylist)
        assertNull(snapshot.toPersistedState().shuffleRestoreIndex)
    }

    @Test
    fun `every copy of a song loses its stored lyrics once another song is playing`() {
        fun played(id: Long) = song(id).copy(matchedLyric = "lyrics $id", lyricSyncEdited = false)
        val first = played(1L)
        val second = played(2L)
        val again = first.copy()
        val rest = listOf(played(4L), played(3L), played(6L), played(5L))
        val beforeShuffle = listOf(first, second, again) + (3L..6L).map(::played)
        fun saved(songs: List<SongItem>, playing: SongItem) = songs.indexOfFirst { it === playing }.let { index ->
            PlaybackStatePersistenceSnapshot(
                PlayerQueueSnapshot.from(songs, index), PersistedPlaybackState(index, shuffleEnabled = true),
                beforeShuffle, beforeShuffle.indexOfFirst { it === playing }
            )
        }
        // 随机播放时第一首放完，正在放第二首，这时把第一首拖到自己的另一份后面
        val written = saved(listOf(first, second, again) + rest, first)
        val now = saved(listOf(second, again, first) + rest, second)

        val rows = checkNotNull(now.changedSongsSince(written))

        assertEquals(now.toPersistedState().playlist, written.toPersistedState().playlist.with(rows.filterNot { it.beforeShuffle }))
        val order = checkNotNull(written.toPersistedState().shuffleRestorePlaylist).with(rows.filter { it.beforeShuffle })
        assertEquals("a copy with leftover lyrics is taken for another version of the song", now.toPersistedState().shuffleRestorePlaylist, order)
    }

    private fun List<PersistedSongItem>.with(rows: List<PersistedQueueSong>): List<PersistedSongItem> =
        toMutableList().also { songs -> rows.forEach { songs[it.position] = it.song } }

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "Album", id, 180_000L, null)
}
