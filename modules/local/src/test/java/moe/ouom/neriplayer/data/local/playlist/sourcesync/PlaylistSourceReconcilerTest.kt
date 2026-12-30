package moe.ouom.neriplayer.data.local.playlist.sourcesync

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncTrackState
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.platform.bilibili.favorite.toCanonicalBiliSongItem
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistSourceReconcilerTest {
    private val neteaseA = song(id = 1L, album = "${SongSourceTags.NETEASE}A", channel = "netease")
    private val neteaseB = song(id = 2L, album = "${SongSourceTags.NETEASE}B", channel = "netease")
    private val neteaseC = song(id = 4L, album = "${SongSourceTags.NETEASE}C", channel = "netease")
    private val biliC = song(id = 3L, album = "${SongSourceTags.BILIBILI}|0|BV1test00003", channel = "bilibili")
    private val manualLocal = song(id = 99L, album = "Local", channel = "local")

    @Test
    fun `merges additions from NetEase and Bilibili while preserving manual songs`() {
        val plan = computePlaylistSourceReconcilePlan(
            currentSongs = listOf(manualLocal),
            enabledSourceKeys = listOf("netease:playlist:1", "bili:fav:2"),
            snapshots = mapOf(
                "netease:playlist:1" to PlaylistSourceFetchResult.Updated(listOf(neteaseA), "sig1"),
                "bili:fav:2" to PlaylistSourceFetchResult.Updated(listOf(biliC), "sig2")
            ),
            previousTracksBySource = emptyMap()
        )

        assertEquals(listOf(neteaseA, biliC), plan.songsToAdd)
        assertTrue(plan.songsToRemove.isEmpty())
        assertEquals(synced(neteaseA), plan.nextTracksBySource["netease:playlist:1"])
        assertEquals(synced(biliC), plan.nextTracksBySource["bili:fav:2"])
    }

    @Test
    fun `removes song only when dropped from all bound sources and never removes manual song`() {
        val plan = computePlaylistSourceReconcilePlan(
            currentSongs = listOf(neteaseA, neteaseB, biliC, manualLocal),
            enabledSourceKeys = listOf("netease:playlist:1", "netease:playlist:2", "bili:fav:3"),
            snapshots = mapOf(
                // neteaseA removed from playlist:1 but still present in playlist:2 -> MUST KEEP
                "netease:playlist:1" to PlaylistSourceFetchResult.Updated(emptyList(), "sig1-empty"),
                "netease:playlist:2" to PlaylistSourceFetchResult.Updated(listOf(neteaseA), "sig2"),
                // biliC removed from bili:fav:3 -> MUST REMOVE
                "bili:fav:3" to PlaylistSourceFetchResult.Updated(emptyList(), "sig3-empty")
            ),
            previousTracksBySource = mapOf(
                "netease:playlist:1" to synced(neteaseA, neteaseB),
                "netease:playlist:2" to synced(neteaseA),
                "bili:fav:3" to synced(biliC)
            )
        )

        assertTrue(plan.songsToAdd.isEmpty())
        assertEquals(setOf(neteaseB.stableKey(), biliC.stableKey()), plan.songsToRemove.map { it.stableKey() }.toSet())
    }

    @Test
    fun `failed or incomplete source keeps its managed songs untouched while healthy sibling syncs`() {
        val plan = computePlaylistSourceReconcilePlan(
            currentSongs = listOf(neteaseA, biliC, manualLocal),
            enabledSourceKeys = listOf("netease:playlist:1", "bili:fav:2"),
            snapshots = mapOf(
                "netease:playlist:1" to PlaylistSourceFetchResult.Updated(listOf(neteaseB), "sig1-new"),
                "bili:fav:2" to PlaylistSourceFetchResult.Failed(PlaylistSyncSourceStatus.INCOMPLETE, "missingPages=1")
            ),
            previousTracksBySource = mapOf(
                "netease:playlist:1" to synced(neteaseA),
                "bili:fav:2" to synced(biliC)
            )
        )

        assertEquals(listOf(neteaseB), plan.songsToAdd)
        assertEquals(listOf(neteaseA), plan.songsToRemove)
        assertEquals(synced(biliC), plan.nextTracksBySource["bili:fav:2"])
    }

    @Test
    fun `disabled source preserves its previously managed tracks`() {
        val plan = computePlaylistSourceReconcilePlan(
            currentSongs = listOf(neteaseA, biliC),
            enabledSourceKeys = listOf("netease:playlist:1"),
            snapshots = mapOf(
                "netease:playlist:1" to PlaylistSourceFetchResult.Updated(listOf(neteaseA), "sig1")
            ),
            previousTracksBySource = mapOf(
                "netease:playlist:1" to synced(neteaseA),
                "bili:fav:2" to synced(biliC)
            )
        )

        assertTrue(plan.songsToAdd.isEmpty())
        assertTrue(plan.songsToRemove.isEmpty())
        assertEquals(synced(biliC), plan.nextTracksBySource["bili:fav:2"])
    }

    @Test
    fun `preserves manual ownership when newly bound source contains an already manually added song`() {
        // 用户先手动添加了 neteaseA，之后绑定了包含 neteaseA 和 neteaseB 的网易云歌单
        val firstPlan = computePlaylistSourceReconcilePlan(
            currentSongs = listOf(neteaseA),
            enabledSourceKeys = listOf("netease:playlist:1"),
            snapshots = mapOf(
                "netease:playlist:1" to PlaylistSourceFetchResult.Updated(listOf(neteaseA, neteaseB), "sig1")
            ),
            previousTracksBySource = emptyMap()
        )
        assertEquals(listOf(neteaseB), firstPlan.songsToAdd)
        assertTrue(firstPlan.songsToRemove.isEmpty())
        // neteaseA 仍归用户，neteaseB 是同步加进来的
        assertEquals(detached(neteaseA) + synced(neteaseB), firstPlan.nextTracksBySource["netease:playlist:1"])

        // 随后源歌单移除了 neteaseA 和 neteaseB：仅应删除 neteaseB，手动添加的 neteaseA 必须保留
        val secondPlan = computePlaylistSourceReconcilePlan(
            currentSongs = listOf(neteaseA, neteaseB),
            enabledSourceKeys = listOf("netease:playlist:1"),
            snapshots = mapOf(
                "netease:playlist:1" to PlaylistSourceFetchResult.Updated(emptyList(), "sig2")
            ),
            previousTracksBySource = firstPlan.nextTracksBySource
        )
        assertTrue(secondPlan.songsToAdd.isEmpty())
        assertEquals(listOf(neteaseB), secondPlan.songsToRemove)
    }

    @Test
    fun `song owned by the user stays theirs after a second source also contains it`() {
        // neteaseA 原本就在歌单里，来源 1 先绑定，来源 2 后绑定，两边都有这首歌
        val previous = mapOf("netease:playlist:1" to detached(neteaseA))
        val bothBound = plan(
            current = listOf(neteaseA),
            snapshots = mapOf("netease:playlist:1" to updated(neteaseA), "netease:playlist:2" to updated(neteaseA)),
            previous = previous
        )
        assertEquals(detached(neteaseA), bothBound.nextTracksBySource["netease:playlist:2"])

        val droppedEverywhere = plan(
            current = listOf(neteaseA),
            snapshots = mapOf("netease:playlist:1" to updated(), "netease:playlist:2" to updated()),
            previous = bothBound.nextTracksBySource
        )
        assertTrue(droppedEverywhere.songsToRemove.isEmpty())
    }

    @Test
    fun `song synced by one source follows the other source that still contains it`() {
        val secondBound = plan(
            current = listOf(neteaseA),
            snapshots = mapOf("netease:playlist:1" to updated(neteaseA), "netease:playlist:2" to updated(neteaseA)),
            previous = mapOf("netease:playlist:1" to synced(neteaseA))
        )
        assertEquals(synced(neteaseA), secondBound.nextTracksBySource["netease:playlist:2"])

        val firstDropped = plan(
            current = listOf(neteaseA),
            snapshots = mapOf("netease:playlist:1" to updated(), "netease:playlist:2" to updated(neteaseA)),
            previous = secondBound.nextTracksBySource
        )
        assertTrue(firstDropped.songsToRemove.isEmpty())

        val bothDropped = plan(
            current = listOf(neteaseA),
            snapshots = mapOf("netease:playlist:1" to updated(), "netease:playlist:2" to updated()),
            previous = firstDropped.nextTracksBySource
        )
        assertEquals(listOf(neteaseA), bothDropped.songsToRemove)
    }

    @Test
    fun `song deleted from the playlist is not added back while the source keeps it`() {
        val afterDelete = plan(
            current = listOf(neteaseB),
            snapshots = mapOf("netease:playlist:1" to updated(neteaseA, neteaseB, neteaseC)),
            previous = mapOf("netease:playlist:1" to synced(neteaseA, neteaseB))
        )
        assertEquals(listOf(neteaseC), afterDelete.songsToAdd)
        assertEquals(detached(neteaseA) + synced(neteaseB, neteaseC), afterDelete.nextTracksBySource["netease:playlist:1"])

        // 源端移出后再收藏，算新加的歌
        val removedAtSource = plan(
            current = listOf(neteaseB, neteaseC),
            snapshots = mapOf("netease:playlist:1" to updated(neteaseB, neteaseC)),
            previous = afterDelete.nextTracksBySource
        )
        val addedAgain = plan(
            current = listOf(neteaseB, neteaseC),
            snapshots = mapOf("netease:playlist:1" to updated(neteaseA, neteaseB, neteaseC)),
            previous = removedAtSource.nextTracksBySource
        )
        assertEquals(listOf(neteaseA), addedAgain.songsToAdd)
    }

    @Test
    fun `newly bound source brings back a song that was deleted before`() {
        val result = plan(
            current = emptyList(),
            snapshots = mapOf("netease:playlist:1" to updated(neteaseA), "netease:playlist:2" to updated(neteaseA)),
            previous = mapOf("netease:playlist:1" to detached(neteaseA))
        )
        assertEquals(listOf(neteaseA), result.songsToAdd)
        assertEquals(synced(neteaseA), result.nextTracksBySource["netease:playlist:1"])
    }

    @Test
    fun `incomplete snapshot adds songs but never removes any`() {
        val result = plan(
            current = listOf(neteaseA),
            snapshots = mapOf("netease:playlist:1" to updated(neteaseB).copy(complete = false)),
            previous = mapOf("netease:playlist:1" to synced(neteaseA))
        )
        assertEquals(listOf(neteaseB), result.songsToAdd)
        assertTrue(result.songsToRemove.isEmpty())
        assertEquals(synced(neteaseA, neteaseB), result.nextTracksBySource["netease:playlist:1"])
    }

    @Test
    fun `unavailable song is kept when it was synced and skipped when it was not`() {
        val result = plan(
            current = listOf(neteaseA),
            snapshots = mapOf(
                "netease:playlist:1" to updated(neteaseB).copy(unavailableSongs = listOf(neteaseA, neteaseC))
            ),
            previous = mapOf("netease:playlist:1" to synced(neteaseA))
        )
        assertEquals(listOf(neteaseB), result.songsToAdd)
        assertTrue(result.songsToRemove.isEmpty())
        assertEquals(
            synced(neteaseA, neteaseB) + unavailable(neteaseC),
            result.nextTracksBySource["netease:playlist:1"]
        )

        val withDetails = plan(
            current = listOf(neteaseA, neteaseB),
            snapshots = mapOf("netease:playlist:1" to updated(neteaseA, neteaseB, neteaseC)),
            previous = result.nextTracksBySource
        )
        assertEquals(listOf(neteaseC), withDetails.songsToAdd)
    }

    @Test
    fun `song is kept while another source still lists it without details`() {
        val otherSource = "netease:playlist:2"
        val bothBound = plan(
            current = listOf(neteaseA),
            snapshots = mapOf(
                "netease:playlist:1" to updated(neteaseA),
                otherSource to updated().copy(unavailableSongs = listOf(neteaseA))
            ),
            previous = mapOf("netease:playlist:1" to synced(neteaseA))
        )
        val firstDropped = plan(
            current = listOf(neteaseA),
            snapshots = mapOf("netease:playlist:1" to updated()),
            previous = bothBound.nextTracksBySource
        )
        assertTrue(firstDropped.songsToRemove.isEmpty())

        // 还没加进过歌单时先记着，别的来源加进来以后它也算有这首歌
        val addedByFirst = plan(
            current = emptyList(),
            snapshots = mapOf("netease:playlist:1" to updated(neteaseA)),
            previous = mapOf(otherSource to unavailable(neteaseA))
        )
        assertEquals(listOf(neteaseA), addedByFirst.songsToAdd)
        assertEquals(synced(neteaseA), addedByFirst.nextTracksBySource[otherSource])
    }

    @Test
    fun `song the user added themselves stays theirs while the source has no details for it`() {
        val result = plan(
            current = listOf(neteaseA),
            snapshots = mapOf("netease:playlist:1" to updated().copy(unavailableSongs = listOf(neteaseA))),
            previous = mapOf("netease:playlist:1" to unavailable(neteaseA))
        )
        assertEquals(detached(neteaseA), result.nextTracksBySource["netease:playlist:1"])
        assertTrue(result.songsToRemove.isEmpty())
    }

    @Test
    fun `hidden Bilibili video known only by id is the same song as the synced one`() {
        val video = BiliVideoItem(3L, "BV1test00003", "Song 3", "UP", 9L, "https://example.com/3.jpg", 180)
        val hidden = BiliVideoItem(3L, "", "", "", 0L, "", 0)
        val result = plan(
            current = listOf(video.toCanonicalBiliSongItem()),
            snapshots = mapOf("bili:fav:3" to updated().copy(unavailableSongs = listOf(hidden.toCanonicalBiliSongItem()))),
            previous = mapOf("bili:fav:3" to synced(video.toCanonicalBiliSongItem()))
        )
        assertTrue(result.songsToRemove.isEmpty())
    }

    @Test
    fun `a video that came from the desktop app is not added a second time`() {
        val source = "bili:fav:3"
        val listed = BiliVideoItem(170001L, "BV17x411w7KC", "Song", "UP", 9L, "", 180).toCanonicalBiliSongItem()
        val fromDesktop = song(id = -5L, album = "", channel = "bilibili").copy(audioId = "BV17x411w7KC")

        val bound = plan(listOf(fromDesktop), mapOf(source to updated(listed)), emptyMap())
        assertTrue(bound.songsToAdd.isEmpty())
        assertEquals(detached(listed), bound.nextTracksBySource[source])

        // 这首是用户自己的：来源移出时不删，用户删掉后也不会再冒出来
        val dropped = plan(listOf(fromDesktop), mapOf(source to updated()), bound.nextTracksBySource)
        assertTrue(dropped.songsToRemove.isEmpty())
        val removedByUser = plan(emptyList(), mapOf(source to updated(listed)), bound.nextTracksBySource)
        assertTrue(removedByUser.songsToAdd.isEmpty())
    }

    @Test
    fun `one part or another video from the desktop app does not stand in for the listed video`() {
        val listed = BiliVideoItem(170001L, "BV17x411w7KC", "Song", "UP", 9L, "", 180).toCanonicalBiliSongItem()
        val part = song(id = -5L, album = "", channel = "bilibili").copy(audioId = "BV17x411w7KC", subAudioId = "279786")
        val other = song(id = -6L, album = "", channel = "bilibili").copy(audioId = "BV1xx411c7mD")

        val result = plan(listOf(part, other), mapOf("bili:fav:3" to updated(listed)), emptyMap())

        assertEquals(listOf(listed), result.songsToAdd)
    }

    @Test
    fun `a downloaded or rescanned video from the desktop app is not added a second time`() {
        val source = "bili:fav:3"
        val listed = BiliVideoItem(170001L, "BV17x411w7KC", "Song", "UP", 9L, "", 180).toCanonicalBiliSongItem()
        val fromDesktop = song(id = -5L, album = "", channel = "bilibili").copy(audioId = "BV17x411w7KC")
        val part = fromDesktop.copy(subAudioId = "279786")
        fun downloaded(song: SongItem) = song.copy(
            album = "bilibili",
            mediaUri = "/storage/emulated/0/Music/Song.m4a",
            localFilePath = "/storage/emulated/0/Music/Song.m4a",
            sourceStableKey = song.stableKey()
        )
        fun rescanned(song: SongItem) = downloaded(song).copy(channelId = "local", audioId = "12345", subAudioId = null)

        for (local in listOf(downloaded(fromDesktop), rescanned(fromDesktop))) {
            val bound = plan(listOf(local), mapOf(source to updated(listed)), emptyMap())
            assertTrue("${local.channelId}", bound.songsToAdd.isEmpty())
            assertEquals(detached(listed), bound.nextTracksBySource[source])
            assertTrue(plan(listOf(local), mapOf(source to updated()), bound.nextTracksBySource).songsToRemove.isEmpty())
        }
        // 本地存的只是其中一个分 P，收藏夹里的整段视频照样要加
        for (local in listOf(downloaded(part), rescanned(part))) {
            assertEquals(listOf(listed), plan(listOf(local), mapOf(source to updated(listed)), emptyMap()).songsToAdd)
        }
    }

    @Test
    fun `song whose write was interrupted is added again or adopted if it did land`() {
        val adding = mapOf(neteaseA.stableKey() to PlaylistSyncTrackState.ADDING)
        val notWritten = plan(
            current = emptyList(),
            snapshots = mapOf("netease:playlist:1" to updated(neteaseA)),
            previous = mapOf("netease:playlist:1" to adding)
        )
        assertEquals(listOf(neteaseA), notWritten.songsToAdd)

        val written = plan(
            current = listOf(neteaseA),
            snapshots = mapOf("netease:playlist:1" to updated()),
            previous = mapOf("netease:playlist:1" to adding)
        )
        assertEquals(listOf(neteaseA), written.songsToRemove)

        val stillUnavailable = plan(
            current = emptyList(),
            snapshots = mapOf("netease:playlist:1" to updated().copy(unavailableSongs = listOf(neteaseA))),
            previous = mapOf("netease:playlist:1" to adding)
        )
        assertEquals(adding, stillUnavailable.nextTracksBySource["netease:playlist:1"])
    }

    private fun plan(
        current: List<SongItem>,
        snapshots: Map<String, PlaylistSourceFetchResult>,
        previous: Map<String, PlaylistSourceTracks>
    ) = computePlaylistSourceReconcilePlan(
        currentSongs = current,
        enabledSourceKeys = snapshots.keys.toList(),
        snapshots = snapshots,
        previousTracksBySource = previous
    )

    private fun updated(vararg songs: SongItem) = PlaylistSourceFetchResult.Updated(songs.toList(), "sig")

    private fun synced(vararg songs: SongItem): PlaylistSourceTracks =
        songs.associate { it.stableKey() to PlaylistSyncTrackState.SYNCED }

    private fun detached(vararg songs: SongItem): PlaylistSourceTracks =
        songs.associate { it.stableKey() to PlaylistSyncTrackState.DETACHED }

    private fun unavailable(vararg songs: SongItem): PlaylistSourceTracks =
        songs.associate { it.stableKey() to PlaylistSyncTrackState.UNAVAILABLE }

    private fun song(id: Long, album: String, channel: String): SongItem = SongItem(
        id = id,
        name = "Song $id",
        artist = "Artist",
        album = album,
        albumId = id,
        durationMs = 180_000L,
        coverUrl = null,
        channelId = channel,
        audioId = id.toString()
    )
}
