package moe.ouom.neriplayer.ui.screen.tab

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.ui.screen.tab.explore.biliCollectionSubtitle
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreClipboardMessageRes
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreSongSubtitle
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreVisibleCoverUrl
import moe.ouom.neriplayer.ui.screen.tab.explore.modAlbumSubtitle
import moe.ouom.neriplayer.ui.screen.tab.explore.modPlaylistSubtitle
import moe.ouom.neriplayer.ui.screen.tab.explore.youtubeCollectionSubtitle
import moe.ouom.neriplayer.ui.util.ClipboardCopyResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExploreSearchResultRowsTest {

    @Test
    fun collectionSubtitlesPreserveOptionalDetails() {
        assertEquals("分类 · 5 项", biliCollectionSubtitle("分类", "5 项"))
        assertEquals("5 项", biliCollectionSubtitle("  ", "5 项"))
        assertEquals("频道 · 3 首", youtubeCollectionSubtitle("频道", 3, "3 首"))
        assertEquals("频道", youtubeCollectionSubtitle("频道", 0, "0 首"))
        assertEquals("", youtubeCollectionSubtitle("", 0, "0 首"))
        assertEquals("12 首 · 睡前听", modPlaylistSubtitle("12 首", "睡前听"))
        assertEquals("12 首", modPlaylistSubtitle("12 首", " "))
        assertEquals("睡前听", modPlaylistSubtitle(null, "睡前听"))
        assertEquals("歌手 · 2024 · 9 首", modAlbumSubtitle(ModAlbum("a.b", "1", "专辑", artist = "歌手", date = "2024"), "9 首"))
        assertEquals("", modAlbumSubtitle(ModAlbum("a.b", "1", "专辑"), null))
    }

    @Test
    fun coverAndSongSubtitleOmitOnlyMissingValues() {
        assertEquals("cover", exploreVisibleCoverUrl("cover"))
        assertEquals(" cover ", exploreVisibleCoverUrl(" cover "))
        assertNull(exploreVisibleCoverUrl(null))
        assertNull(exploreVisibleCoverUrl("  "))
        assertEquals("歌手 · 专辑", exploreSongSubtitle("歌手", "专辑"))
        assertEquals("歌手", exploreSongSubtitle("歌手", " "))
        assertEquals("专辑", exploreSongSubtitle("", "专辑"))
        assertEquals("", exploreSongSubtitle("", ""))
        assertEquals("the tag of the platform is not part of the name", "歌手 · 专辑", exploreSongSubtitle("歌手", "Netease专辑"))
        assertEquals("歌手", exploreSongSubtitle("歌手", "Netease"))
    }

    @Test
    fun clipboardFeedbackKeepsSuccessAndFailureDistinct() {
        assertEquals(
            CoreCommonR.string.toast_copied,
            exploreClipboardMessageRes(ClipboardCopyResult.Copied(wasTruncated = false))
        )
        assertEquals(
            CoreCommonR.string.toast_copy_truncated,
            exploreClipboardMessageRes(ClipboardCopyResult.Copied(wasTruncated = true))
        )
        assertEquals(
            CoreCommonR.string.toast_copy_failed,
            exploreClipboardMessageRes(ClipboardCopyResult.TransactionTooLarge)
        )
    }
}
