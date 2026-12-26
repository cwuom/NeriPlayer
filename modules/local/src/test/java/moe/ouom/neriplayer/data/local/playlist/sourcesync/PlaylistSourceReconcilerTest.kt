package moe.ouom.neriplayer.data.local.playlist.sourcesync

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistSourceReconcilerTest {
    private val neteaseA = song(id = 1L, album = "${SongSourceTags.NETEASE}A", channel = "netease")
    private val neteaseB = song(id = 2L, album = "${SongSourceTags.NETEASE}B", channel = "netease")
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
            previousManagedKeysBySource = emptyMap()
        )

        assertEquals(listOf(neteaseA, biliC), plan.songsToAdd)
        assertTrue(plan.songsToRemove.isEmpty())
        assertEquals(setOf(neteaseA.stableKey()), plan.nextManagedKeysBySource["netease:playlist:1"])
        assertEquals(setOf(biliC.stableKey()), plan.nextManagedKeysBySource["bili:fav:2"])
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
            previousManagedKeysBySource = mapOf(
                "netease:playlist:1" to setOf(neteaseA.stableKey(), neteaseB.stableKey()),
                "netease:playlist:2" to setOf(neteaseA.stableKey()),
                "bili:fav:3" to setOf(biliC.stableKey())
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
            previousManagedKeysBySource = mapOf(
                "netease:playlist:1" to setOf(neteaseA.stableKey()),
                "bili:fav:2" to setOf(biliC.stableKey())
            )
        )

        assertEquals(listOf(neteaseB), plan.songsToAdd)
        assertEquals(listOf(neteaseA), plan.songsToRemove)
        assertEquals(setOf(biliC.stableKey()), plan.nextManagedKeysBySource["bili:fav:2"])
    }

    @Test
    fun `disabled source preserves its previously managed tracks`() {
        val plan = computePlaylistSourceReconcilePlan(
            currentSongs = listOf(neteaseA, biliC),
            enabledSourceKeys = listOf("netease:playlist:1"),
            snapshots = mapOf(
                "netease:playlist:1" to PlaylistSourceFetchResult.Updated(listOf(neteaseA), "sig1")
            ),
            previousManagedKeysBySource = mapOf(
                "netease:playlist:1" to setOf(neteaseA.stableKey()),
                "bili:fav:2" to setOf(biliC.stableKey())
            )
        )

        assertTrue(plan.songsToAdd.isEmpty())
        assertTrue(plan.songsToRemove.isEmpty())
        assertEquals(setOf(biliC.stableKey()), plan.nextManagedKeysBySource["bili:fav:2"])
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
            previousManagedKeysBySource = emptyMap()
        )
        assertEquals(listOf(neteaseB), firstPlan.songsToAdd)
        assertTrue(firstPlan.songsToRemove.isEmpty())
        // neteaseA 保留手动归属，不被纳入托管集合；neteaseB 是同步新增，进入托管集合
        assertEquals(setOf(neteaseB.stableKey()), firstPlan.nextManagedKeysBySource["netease:playlist:1"])

        // 随后源歌单移除了 neteaseA 和 neteaseB：仅应删除 neteaseB，手动添加的 neteaseA 必须保留
        val secondPlan = computePlaylistSourceReconcilePlan(
            currentSongs = listOf(neteaseA, neteaseB),
            enabledSourceKeys = listOf("netease:playlist:1"),
            snapshots = mapOf(
                "netease:playlist:1" to PlaylistSourceFetchResult.Updated(emptyList(), "sig2")
            ),
            previousManagedKeysBySource = firstPlan.nextManagedKeysBySource
        )
        assertTrue(secondPlan.songsToAdd.isEmpty())
        assertEquals(listOf(neteaseB), secondPlan.songsToRemove)
    }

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
