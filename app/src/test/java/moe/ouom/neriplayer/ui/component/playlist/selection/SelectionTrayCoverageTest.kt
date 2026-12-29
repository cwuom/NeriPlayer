package moe.ouom.neriplayer.ui.component.playlist.selection

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 能多选歌曲的页面都要有托盘，托盘上有的操作顶栏不再放一遍。漏接时编译器不会提醒，由这里拦住 */
class SelectionTrayCoverageTest {
    private val pages = File("src/main/java/moe/ouom/neriplayer/ui/screen").also {
        assertTrue("source root not found from ${File(".").absolutePath}", it.isDirectory)
    }.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { it.name to it.readText() }

    @Test
    fun `every page that selects songs shows the tray`() {
        val selecting = pages.filterValues(leavesSelection::containsMatchIn)
        assertEquals("an exception that is not needed any more", emptySet<String>(), otherSelections.keys - selecting.keys)
        // 一个文件里可以有两种多选，例如哔哩哔哩收藏夹里的视频和一个视频的分 P
        val withTray = selecting.filterValues { text ->
            trays.sumOf { text.split(it).size - 1 } >= leavesSelection.findAll(text).count()
        }.keys

        assertEquals("pages where chosen songs cannot be queued", otherSelections.keys, selecting.keys - withTray)
        assertTrue("the pages were not found: $withTray", withTray.size >= 12)
    }

    @Test
    fun `the shared pages that others rely on bring the tray themselves`() {
        for (shared in listOf("PlaylistModernDetailFrame.kt", "BiliVideoPartsPicker.kt")) {
            assertTrue(shared, trays.take(2).any(pages.getValue(shared)::contains))
        }
    }

    @Test
    fun `lists under the tray leave room for it`() {
        val covered = pages.filterValues { text -> trays.filterNot { it == FRAME || it == PARTS }.any(text::contains) }
            // 下载管理的列表单独放在一个文件里
            .mapKeys { (name, _) -> if (name == "DownloadManagerScreen.kt") "DownloadManagerScreenSongList.kt" else name }.keys
        assertTrue("no page uses the tray", covered.size >= 8)

        assertEquals(emptyList<String>(), covered.filterNot { ".aboveSelectionTray(listState)" in pages.getValue(it) })
    }

    @Test
    fun `the bar on top does not repeat what the tray offers`() {
        val withTray = pages.filterValues { text -> trays.any(text::contains) }
        val repeated = Regex("contentDescription = stringResource\\((CoreCommonR|AppR)\\.string\\.(cd_export_playlist|cd_download_selected|common_delete_selected)")
        assertTrue(repeated.containsMatchIn("Icon(Icons.Outlined.Download, contentDescription = stringResource(CoreCommonR.string.cd_download_selected))"))
        assertEquals(emptySet<String>(), withTray.filterValues(repeated::containsMatchIn).keys)
    }

    @Test
    fun `lists that can be changed let the chosen songs go from the tray`() {
        val removing = pages.filterValues { "removal = " in it && "SelectionRemoval" in it }.keys
        assertEquals(
            setOf(
                "LocalPlaylistDetailModernContent.kt", "LocalSongCollectionScreen.kt", "RemoteSongCollectionScreen.kt",
                "RecentScreen.kt", "DownloadManagerScreen.kt"
            ),
            removing
        )
    }

    private companion object {
        const val FRAME = "PlaylistModernDetailFrame("
        const val PARTS = "BiliVideoPartsSelection("
        val leavesSelection = Regex("fun exit(Parts)?Selection(Mode)?\\(")
        val otherSelections = mapOf(
            "LocalPlaylistDetailScreen.kt" to "只管状态，页面画在 LocalPlaylistDetailModernContent.kt",
            "LocalPlaylistDetailModernContentScope.kt" to "只管状态，页面画在 LocalPlaylistDetailModernContent.kt",
            "NowPlayingQueueSheet.kt" to "本身就是播放队列",
            "HeartbeatDislikeRoute.kt" to "选的是不想再听到的歌",
            "LibraryScreenLocalContent.kt" to "选的是歌单，不是歌曲"
        )
        val trays = listOf("SelectionTrayHost(", "SelectionTrayScaffold(", FRAME, PARTS)
    }
}
