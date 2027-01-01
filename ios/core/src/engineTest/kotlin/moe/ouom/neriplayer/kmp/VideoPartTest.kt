package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.DownloadRecord
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.ShownLabels
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/** 旧收藏里的视频没写是哪一 P，放的是第一 P。单 P 的两种编号是同一首，多 P 里碰巧一样长的另一段不是 */
class VideoPartTest {
    private var clock = 1_000L
    private suspend fun store() =
        LibraryStore(LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { clock++ }).also { it.ensureFavorites() }

    private val old = Song(Platform.BILIBILI, "BV1xx411c7mD", "视频", "某人", durationMs = 180_000)
    private val named = old.copy(artists = listOf(ArtistRef("1", "某人")))

    /** 后来加的第二段，从视频页点开时专辑写着视频的名字；同步来的没有专辑，歌名是那一段的 */
    private val others = listOf(
        named.copy(title = "第二段", album = "视频", partId = 12, durationMs = 181_000),
        named.copy(title = "视频", album = "视频", partId = 12, durationMs = 181_000),
        old.copy(title = "第二段", partId = 12, durationMs = 181_000)
    )

    /** 单 P 的：从视频页点开的改过名也认得，同步来的歌名就是视频的名字 */
    private val same = listOf(named.copy(title = "改过的名字", partId = 8, durationMs = 179_500), old.copy(partId = 8, durationMs = 179_500))

    @Test
    fun anotherPartLeavesTheOldFavoriteAlone() = runTest {
        for (other in others) {
            val store = store()
            store.setFavorite(old, true)
            store.setFavorite(other, true)
            assertEquals(setOf(old.key, other.key), store.favoriteKeys(), "是两首，都收得进来")
            store.setFavorite(other, false)
            assertEquals(setOf(old.key), store.favoriteKeys())
        }
    }

    @Test
    fun anotherPartIsNotTheDownloadedFile() = runTest {
        for (other in others) {
            val store = store()
            store.saveDownload(DownloadRecord(old, "video.m4a", 99, "audio/mp4", null))
            assertNull(store.download(other))
            assertEquals(emptyMap(), store.downloadsOf(listOf(other)))
        }
    }

    /** 模组改了显示的名字，认的还是原来的 */
    @Test
    fun aNameChangedByAModIsStillTheSameVideo() = runTest {
        val part = old.copy(partId = 8, durationMs = 179_500)
        val shown = ShownLabels.remember(part, part.copy(title = "Mod title"))
        val store = store()
        store.setFavorite(old, true)
        store.setFavorite(shown, false)
        assertEquals(emptySet(), store.favoriteKeys())
        store.saveDownload(DownloadRecord(old, "video.m4a", 99, "audio/mp4", null))
        assertNotNull(store.download(shown))
        assertEquals(setOf(shown.key), store.downloadsOf(listOf(shown)).keys)
    }

    /** 亮着的红心一定要灭得掉 */
    @Test
    fun theOnlyPartIsTheVideoItself() = runTest {
        for (part in same) for ((saved, tapped) in listOf(old to part, part to old)) {
            val store = store()
            store.setFavorite(saved, true)
            store.setFavorite(tapped, true)
            assertEquals(setOf(saved.key), store.favoriteKeys())
            store.setFavorite(tapped, false)
            assertEquals(emptySet(), store.favoriteKeys())
            store.saveDownload(DownloadRecord(saved, "video.m4a", 99, "audio/mp4", null))
            assertNotNull(store.download(tapped))
        }
    }
}
