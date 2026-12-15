package moe.ouom.neriplayer.ui.viewmodel.tab

import org.junit.Assert.assertEquals
import org.junit.Test

class ExploreSearchTypeOrderTest {
    @Test
    fun `every platform lists its search types in the shared slot order`() {
        val slotsBySource = mapOf(
            "netease" to NeteaseExploreSearchType.entries.map { it.slot },
            "bilibili" to BilibiliExploreSearchType.entries.map { it.slot },
            "youtube" to YouTubeExploreSearchType.entries.map { it.slot }
        )

        slotsBySource.forEach { (source, slots) ->
            assertEquals("$source 的标签顺序必须跟统一槽位一致", slots.sorted(), slots)
            assertEquals("$source 的每个槽位只能出现一次", slots.distinct(), slots)
        }
    }

    @Test
    fun `songs videos and authors lead on every platform that has them`() {
        assertEquals(
            listOf(NeteaseExploreSearchType.SONG, NeteaseExploreSearchType.ARTIST, NeteaseExploreSearchType.PLAYLIST),
            NeteaseExploreSearchType.entries
        )
        assertEquals(
            listOf(BilibiliExploreSearchType.SONG, BilibiliExploreSearchType.VIDEO, BilibiliExploreSearchType.CREATOR),
            BilibiliExploreSearchType.entries
        )
        assertEquals(
            listOf(
                YouTubeExploreSearchType.SONG,
                YouTubeExploreSearchType.VIDEO,
                YouTubeExploreSearchType.CREATOR,
                YouTubeExploreSearchType.ALBUM,
                YouTubeExploreSearchType.FEATURED_PLAYLIST,
                YouTubeExploreSearchType.COMMUNITY_PLAYLIST
            ),
            YouTubeExploreSearchType.entries
        )
    }

    @Test
    fun `hiding youtube music videos keeps the author right after songs`() {
        val visible = YouTubeExploreSearchType.entries.filterNot { it == YouTubeExploreSearchType.VIDEO }

        assertEquals(YouTubeExploreSearchType.SONG, visible[0])
        assertEquals(YouTubeExploreSearchType.CREATOR, visible[1])
    }
}
