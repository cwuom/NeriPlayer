package moe.ouom.neriplayer.ui.screen.tab

import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicHomeItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.ui.screen.tab.home.resolveHomeContinuePlaylist
import moe.ouom.neriplayer.ui.screen.tab.home.homeContinueEntriesForTab
import moe.ouom.neriplayer.ui.screen.tab.home.HomeContinueTab
import moe.ouom.neriplayer.ui.screen.tab.home.buildHomeSongInfo
import moe.ouom.neriplayer.ui.screen.tab.home.continueCoverPlaylist
import moe.ouom.neriplayer.ui.screen.tab.home.homeGridSpec
import moe.ouom.neriplayer.ui.screen.tab.home.homeLocalFilesCoverCandidates
import moe.ouom.neriplayer.ui.screen.tab.home.homeShelfCardWidth
import moe.ouom.neriplayer.ui.screen.tab.home.isHomeTabletLayout
import moe.ouom.neriplayer.ui.screen.tab.home.selectContinueCoverUrl
import moe.ouom.neriplayer.ui.screen.tab.home.shouldResolveHomeContinueLocalCoverFallback
import moe.ouom.neriplayer.ui.screen.tab.home.shouldShowHomeContinueSection
import moe.ouom.neriplayer.ui.screen.tab.home.shouldValidateHomeContinueCoverReference
import moe.ouom.neriplayer.ui.screen.tab.home.toPlayableSongItem
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeScreenMappingTest {

    @Test
    fun `legacy local files continue card resolves its canonical playlist cover`() {
        val canonical = LocalPlaylist(LocalFilesPlaylist.SYSTEM_ID, "本地文件")
        val legacy = UsageEntry(-12, "Local Files", null, 1, "local", 100, 2)

        assertEquals(canonical, resolveHomeContinuePlaylist(legacy, mapOf(canonical.id to canonical)))
        assertEquals(null, resolveHomeContinuePlaylist(legacy.copy(id = 12), mapOf(canonical.id to canonical)))
        assertEquals(null, resolveHomeContinuePlaylist(legacy.copy(source = "netease"), mapOf(canonical.id to canonical)))
    }

    @Test
    fun `persisted local continue cover is revalidated against playlist sources`() {
        val playlist = LocalPlaylist(id = 7L, name = "local")

        assertTrue(
            shouldResolveHomeContinueLocalCoverFallback(
                persistedCoverUrl = "file:///covers/saved.jpg",
                localPlaylist = playlist
            )
        )
        assertTrue(
            shouldResolveHomeContinueLocalCoverFallback(
                persistedCoverUrl = null,
                localPlaylist = playlist
            )
        )
        assertFalse(
            shouldResolveHomeContinueLocalCoverFallback(
                persistedCoverUrl = "https://example.com/cover.jpg",
                localPlaylist = playlist
            )
        )
        assertTrue(shouldValidateHomeContinueCoverReference("content://old-root/cover.jpg"))
        assertFalse(shouldValidateHomeContinueCoverReference("https://example.com/cover.jpg"))
    }

    @Test
    fun `home local files cover candidates stay bounded to recent covered downloads`() {
        val downloads = (0 until 80).map { index ->
            SongItem(
                id = index.toLong(),
                name = "song-$index",
                artist = "artist",
                album = "album",
                albumId = 0L,
                durationMs = 0L,
                coverUrl = if (index < 32) {
                    "https://example.com/cover-$index.jpg"
                } else {
                    null
                }
            )
        }

        val candidates = homeLocalFilesCoverCandidates(downloads)

        assertEquals(24, candidates.size)
        assertEquals("https://example.com/cover-0.jpg", candidates.first().coverUrl)
        assertEquals("https://example.com/cover-23.jpg", candidates.last().coverUrl)
    }

    @Test
    fun `continue cover shows downloads only for the local files playlist`() {
        val stored = SongItem(1L, "stored", "artist", "album", 0L, 0L, coverUrl = null)
        val downloaded = stored.copy(id = 2L, name = "downloaded", coverUrl = "/music/cover.jpg")
        val localFiles = LocalPlaylist(LocalFilesPlaylist.SYSTEM_ID, "本地文件", mutableListOf(stored))
        val other = LocalPlaylist(7L, "local", mutableListOf(stored))

        assertEquals(listOf(downloaded), continueCoverPlaylist(localFiles, listOf(downloaded)).songs)
        assertEquals(localFiles.id, continueCoverPlaylist(localFiles, listOf(downloaded)).id)
        assertTrue(other === continueCoverPlaylist(other, listOf(downloaded)))
    }

    @Test
    fun `home cover candidates accept each cover source and ignore blank references`() {
        val base = SongItem(
            id = 1L,
            name = "song",
            artist = "artist",
            album = "album",
            albumId = 0L,
            durationMs = 0L,
            coverUrl = null
        )
        val candidates = homeLocalFilesCoverCandidates(
            listOf(
                base.copy(id = 1L, customCoverUrl = "content://custom"),
                base.copy(id = 2L, coverUrl = "/music/cover.jpg"),
                base.copy(id = 3L, coverUrl = "https://example.com/cover.jpg"),
                base.copy(id = 4L),
                base.copy(id = 5L, customCoverUrl = "   ")
            )
        )

        assertEquals(listOf(1L, 2L, 3L), candidates.map(SongItem::id))
    }

    @Test
    fun `continue cover prefers resolved cover then usable persisted cover`() {
        assertEquals("content://fresh", selectContinueCoverUrl("content://fresh", "file://old"))
        assertEquals("file://old", selectContinueCoverUrl(" ", "file://old"))
        assertEquals("file://old", selectContinueCoverUrl(null, "file://old"))
        assertEquals(null, selectContinueCoverUrl(null, " "))
        assertEquals(null, selectContinueCoverUrl(null, null))
    }

    @Test
    fun continueSectionStaysMountedWhileUsageRepositoryLoads() {
        assertTrue(
            shouldShowHomeContinueSection(
                showContinueCard = true,
                usageLoaded = false,
                hasUsage = false
            )
        )
    }

    @Test
    fun continueSectionHidesOnlyAfterAnEmptyUsageResultIsLoaded() {
        assertFalse(
            shouldShowHomeContinueSection(
                showContinueCard = true,
                usageLoaded = true,
                hasUsage = false
            )
        )
    }

    @Test
    fun continueSectionRespectsDisabledCardSettingWhileUsageLoads() {
        assertFalse(
            shouldShowHomeContinueSection(
                showContinueCard = false,
                usageLoaded = false,
                hasUsage = true
            )
        )
    }

    @Test
    fun continueTabsSplitMusicAndPodcastEntriesWithSeparateLimits() {
        val entries = listOf(
            continueTabEntry("music-1", "netease"),
            continueTabEntry("podcast-1", "neteasePodcast"),
            continueTabEntry("music-2", "netease"),
            continueTabEntry("podcast-2", "neteasePodcast")
        )

        assertEquals(
            listOf("music-1"),
            homeContinueEntriesForTab(entries, HomeContinueTab.MUSIC, limit = 1).map { it.name }
        )
        assertEquals(
            listOf("podcast-1", "podcast-2"),
            homeContinueEntriesForTab(entries, HomeContinueTab.PODCAST).map { it.name }
        )
    }

    private fun continueTabEntry(name: String, source: String) = UsageEntry(
        id = name.hashCode().toLong(),
        name = name,
        picUrl = null,
        trackCount = 1,
        source = source,
        lastOpened = 1L,
        openCount = 1
    )

    @Test
    fun toPlayableSongItem_keepsHomeItemDuration() {
        val song = YouTubeMusicHomeItem(
            title = "爱你",
            subtitle = "歌曲 • 陈芳语 • 爱你 • 3:27",
            coverUrl = "https://example.com/cover.jpg",
            videoId = "video-aini",
            durationText = "3:27",
            durationMs = 207_000L
        ).toPlayableSongItem(sectionTitle = "猜你喜欢")

        assertNotNull(song)
        assertEquals(207_000L, song?.durationMs)
        assertEquals("陈芳语", song?.artist)
        assertEquals("爱你", song?.album)
    }

    @Test
    fun radarShelfCardsKeepAFixedDpWidthOnPhones() {
        // 固定 dp 才会随显示大小和界面缩放等比变大；旧的按行宽切槽位在 360dp 手机上只有 106.67dp
        assertEquals(148.dp, homeShelfCardWidth(308.dp))
        assertEquals(148.dp, homeShelfCardWidth(360.dp))
        assertEquals(148.dp, homeShelfCardWidth(411.dp))
    }

    @Test
    fun shelfCardsSwitchToTabletSizeAtTheHomeGridBreakpoint() {
        // 600-719dp 的折叠屏内屏和分屏仍是手机网格，横向卡片也必须保持手机尺寸
        assertFalse(isHomeTabletLayout(690.dp))
        assertEquals(16.dp, homeGridSpec(isHomeTabletLayout(690.dp), clean = false).pageHorizontalPadding)
        assertEquals(148.dp, homeShelfCardWidth(690.dp))
        assertEquals(148.dp, homeShelfCardWidth(719.dp))
        assertTrue(isHomeTabletLayout(720.dp))
        assertEquals(28.dp, homeGridSpec(isHomeTabletLayout(720.dp), clean = false).pageHorizontalPadding)
        assertEquals(172.dp, homeShelfCardWidth(720.dp))
        assertEquals(172.dp, homeShelfCardWidth(1280.dp))
    }

    @Test
    fun shelfCardWidthNeverShrinksAsTheWindowGrows() {
        // 旧实现在容器 299dp→300dp 时从 135.5dp 跳到 86.7dp
        var previous = homeShelfCardWidth(240.dp)
        for (widthDp in 241..1400) {
            val current = homeShelfCardWidth(widthDp.dp)
            assertTrue("${widthDp}dp: $current < $previous", current >= previous)
            previous = current
        }
    }

    @Test
    fun buildHomeSongInfoMatchesPlaylistCopyFormat() {
        val song = SongItem(
            id = 1L,
            name = "海屿你",
            artist = "马也_Crabbbit",
            album = "海屿你",
            albumId = 1L,
            durationMs = 1_000L,
            coverUrl = null
        )

        assertEquals("海屿你-马也_Crabbbit", buildHomeSongInfo(song))
    }
}
