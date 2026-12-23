package moe.ouom.neriplayer.ui.screen.tab

import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.tab.explore.BiliTitleSegment
import moe.ouom.neriplayer.ui.screen.tab.explore.biliCollectionSubtitle
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreClipboardMessageRes
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreSongSubtitle
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreVisibleCoverUrl
import moe.ouom.neriplayer.ui.screen.tab.explore.parseBiliTitleSegments
import moe.ouom.neriplayer.ui.screen.tab.explore.youtubeCollectionSubtitle
import moe.ouom.neriplayer.ui.util.ClipboardCopyResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExploreSearchResultRowsTest {

    @Test
    fun biliTitleSegmentsHighlightKeywordsAndDecodeEntities() {
        assertEquals(
            listOf(
                BiliTitleSegment("发声APP之高松灯", highlighted = false),
                BiliTitleSegment("hey", highlighted = true),
                BiliTitleSegment("? & <ok>", highlighted = false)
            ),
            parseBiliTitleSegments(
                titleHtml = """发声APP之高松灯<em class="keyword">hey</em>? &amp; &lt;ok&gt;""",
                fallback = "fallback"
            )
        )
        assertEquals(
            listOf(BiliTitleSegment("fallback", highlighted = false)),
            parseBiliTitleSegments("   ", "fallback")
        )
        assertEquals(
            listOf(BiliTitleSegment("纯享版", highlighted = false)),
            parseBiliTitleSegments("纯享版", "fallback")
        )
    }

    @Test
    fun collectionSubtitlesPreserveOptionalDetails() {
        assertEquals("分类 · 5 项", biliCollectionSubtitle("分类", "5 项"))
        assertEquals("5 项", biliCollectionSubtitle("  ", "5 项"))
        assertEquals("频道 · 3 首", youtubeCollectionSubtitle("频道", 3, "3 首"))
        assertEquals("频道", youtubeCollectionSubtitle("频道", 0, "0 首"))
        assertEquals("", youtubeCollectionSubtitle("", 0, "0 首"))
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
