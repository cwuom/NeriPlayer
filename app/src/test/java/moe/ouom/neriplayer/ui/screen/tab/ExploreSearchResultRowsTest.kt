package moe.ouom.neriplayer.ui.screen.tab

import androidx.compose.ui.graphics.Color
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.tab.explore.BiliTitleSegment
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.ui.screen.tab.explore.biliCollectionSubtitle
import moe.ouom.neriplayer.ui.screen.tab.explore.buildBiliSearchTitle
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreClipboardMessageRes
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreSongSubtitle
import moe.ouom.neriplayer.ui.screen.tab.explore.exploreVisibleCoverUrl
import moe.ouom.neriplayer.ui.screen.tab.explore.parseBiliTitleSegments
import moe.ouom.neriplayer.ui.screen.tab.explore.modAlbumSubtitle
import moe.ouom.neriplayer.ui.screen.tab.explore.modPlaylistSubtitle
import moe.ouom.neriplayer.ui.screen.tab.explore.youtubeCollectionSubtitle
import moe.ouom.neriplayer.ui.util.ClipboardCopyResult
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliSearchVideoMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun biliTitleSegmentsHandleEmptyMarkupAndBlankHighlightedRuns() {
        assertEquals(
            listOf(BiliTitleSegment("fallback", highlighted = false)),
            parseBiliTitleSegments("<em></em>", "fallback")
        )
        assertEquals(
            listOf(BiliTitleSegment("fallback", highlighted = false)),
            parseBiliTitleSegments("<em>  </em>", "fallback")
        )
        assertEquals(
            listOf(
                BiliTitleSegment(" ", highlighted = true),
                BiliTitleSegment("有效", highlighted = true)
            ),
            parseBiliTitleSegments("<em> </em><em>有效</em>", "fallback")
        )
        assertEquals(
            listOf(BiliTitleSegment("高亮", highlighted = true)),
            parseBiliTitleSegments("<em>高亮</em>", "fallback")
        )
        assertEquals(
            listOf(
                BiliTitleSegment("高亮", highlighted = true),
                BiliTitleSegment("尾巴", highlighted = false)
            ),
            parseBiliTitleSegments("<em>高亮</em>尾巴", "fallback")
        )
    }

    @Test
    fun biliSearchTitleKeepsHighlightSpansAndFallsBackToSongName() {
        val song = SongItem(
            id = 1L,
            name = "原始标题",
            artist = "",
            album = "",
            albumId = 0L,
            durationMs = 0L,
            coverUrl = null
        )
        val highlighted = buildBiliSearchTitle(
            song = song,
            biliMeta = BiliSearchVideoMeta(titleHtml = "前<em>高亮</em>后"),
            highlightColor = Color.Red
        )
        assertEquals("前高亮后", highlighted.text)
        assertEquals(1, highlighted.spanStyles.size)
        assertEquals(1, highlighted.spanStyles.single().start)
        assertEquals(3, highlighted.spanStyles.single().end)
        assertEquals(Color.Red, highlighted.spanStyles.single().item.color)

        val fallback = buildBiliSearchTitle(
            song = song,
            biliMeta = null,
            highlightColor = Color.Blue
        )
        assertEquals("原始标题", fallback.text)
        assertTrue(fallback.spanStyles.isEmpty())
    }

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
