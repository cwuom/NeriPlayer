package moe.ouom.neriplayer.data.local.playlist.favorites

import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class NeteaseFavoriteReconciliationTest {
    @Test
    fun `initial divergence merges items without removals`() {
        val plan = planNeteaseFavoriteChanges(
            local = setOf(1L, 2L),
            remote = setOf(2L, 3L),
            previouslyShared = emptySet()
        )

        assertEquals(setOf(3L), plan.addLocal)
        assertEquals(emptySet<Long>(), plan.removeLocal)
        assertEquals(setOf(1L), plan.addRemote)
        assertEquals(emptySet<Long>(), plan.removeRemote)
    }

    @Test
    fun `later sync removes previously shared deletions and merges new items`() {
        val plan = planNeteaseFavoriteChanges(
            local = setOf(10L, 30L),
            remote = setOf(20L, 40L),
            previouslyShared = setOf(10L, 20L)
        )

        assertEquals(setOf(40L), plan.addLocal)
        assertEquals(setOf(10L), plan.removeLocal)
        assertEquals(setOf(30L), plan.addRemote)
        assertEquals(setOf(20L), plan.removeRemote)
    }

    @Test
    fun `retained lyric-matched local copy preserves shared NetEase membership`() {
        val remote = SongItem(
            id = 42L,
            name = "Song 42",
            artist = "Artist",
            album = "Album",
            albumId = 0L,
            durationMs = 1_000L,
            coverUrl = null,
            channelId = "netease",
            audioId = "42"
        )
        val local = SongItem(
            id = 99L,
            name = "Song 42",
            artist = "Artist",
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
            albumId = 0L,
            durationMs = 1_000L,
            coverUrl = null,
            mediaUri = "/music/local.mp3",
            localFilePath = "/music/local.mp3",
            channelId = "local",
            matchedLyricSource = MusicPlatform.CLOUD_MUSIC,
            matchedSongId = "42"
        )
        val merged = FavoritesPlaylist.mergedSongs(
            listOf(
                LocalPlaylist(
                    id = FavoritesPlaylist.SYSTEM_ID,
                    name = "我喜欢的音乐",
                    songs = mutableListOf(remote, local)
                )
            )
        )

        val localMap = localNeteaseFavoriteSongs(merged)
        val retainedPlan = planNeteaseFavoriteChanges(
            local = localMap.keys,
            remote = setOf(42L),
            previouslyShared = setOf(42L)
        )
        val remoteRemovedPlan = planNeteaseFavoriteChanges(
            local = localMap.keys,
            remote = emptySet(),
            previouslyShared = setOf(42L)
        )

        assertEquals(setOf(42L), localMap.keys)
        assertEquals(emptySet<Long>(), retainedPlan.removeRemote)
        assertEquals(emptySet<Long>(), retainedPlan.addLocal)
        assertEquals(setOf(42L), remoteRemovedPlan.removeLocal)
        assertEquals(merged, remoteRemovedPlan.removeLocal.flatMap { localMap[it].orEmpty() })
    }

    @Test
    fun rechecksLocalStateBeforeEachRemoteRemoval() = runBlocking {
        var local = emptySet<Long>()
        val remote = linkedSetOf(42L, 99L)
        val previouslyShared = linkedSetOf(42L, 99L)
        val unliked = mutableListOf<Long>()

        applyNeteaseRemoteFavoriteRemovals(
            candidates = linkedSetOf(42L, 99L),
            remote = remote,
            previouslyShared = previouslyShared,
            report = NeteaseFavoriteSyncReport(),
            isLocallyFavorited = { id -> id in local },
            removeRemote = { id ->
                unliked += id
                if (id == 42L) local = setOf(42L, 99L)
            }
        )

        assertEquals(listOf(42L), unliked)
        assertEquals(setOf(99L), remote)
        val nextPlan = planNeteaseFavoriteChanges(
            local = local,
            remote = remote,
            previouslyShared = previouslyShared
        )
        assertEquals(setOf(42L), nextPlan.addRemote)
        assertEquals(emptySet<Long>(), nextPlan.removeLocal)
    }
}
