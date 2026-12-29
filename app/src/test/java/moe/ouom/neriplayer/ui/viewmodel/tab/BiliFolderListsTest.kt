package moe.ouom.neriplayer.ui.viewmodel.tab

import java.io.IOException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BiliFolderListsTest {
    private val shown = listOf(
        playlist(1L, BiliPlaylistKind.CREATED_FAVORITE),
        playlist(2L, BiliPlaylistKind.COLLECTED_FAVORITE),
        playlist(3L, BiliPlaylistKind.COLLECTION)
    )

    @Test
    fun `subscribed folders still show when the list of own folders is refused`() = runTest {
        val loaded = load(shown = emptyList(), created = refused, collected = { listOf(folder(20L)) })

        assertEquals(listOf(20L to BiliPlaylistKind.COLLECTED_FAVORITE), loaded.playlists.map { it.mediaId to it.kind })
        assertEquals("refused", loaded.error)
    }

    @Test
    fun `the refused side keeps what is shown while the other side is updated`() = runTest {
        val ownRefused = load(shown, created = refused, collected = { listOf(folder(20L)) })
        assertEquals(listOf(1L, 20L), ownRefused.playlists.map { it.mediaId })

        val subscribedRefused = load(shown, created = { listOf(folder(10L)) }, collected = refused)
        assertEquals(listOf(10L, 2L, 3L), subscribedRefused.playlists.map { it.mediaId })
        assertEquals("refused", subscribedRefused.error)
    }

    @Test
    fun `an expired login does not empty the library`() = runTest {
        // 登录失效时自建接口报错，订阅接口给的是空列表
        val loaded = load(shown, created = refused, collected = { emptyList() })

        assertEquals(listOf(1L, 2L, 3L), loaded.playlists.map { it.mediaId })
        assertEquals("refused", loaded.error)
    }

    @Test
    fun `folders the account no longer has disappear`() = runTest {
        val loaded = load(shown, created = { listOf(folder(10L)) }, collected = { emptyList() })

        assertEquals(listOf(10L), loaded.playlists.map { it.mediaId })
        assertNull(loaded.error)
    }

    @Test
    fun `a link to a subscribed folder opens when the list of own folders is refused`() = runTest {
        val found = findLinkedBiliFolder(20L, loadCreated = refused, loadCollected = { listOf(folder(20L)) })
        assertEquals(20L to BiliPlaylistKind.COLLECTED_FAVORITE, found?.let { (folder, kind) -> folder.mediaId to kind })

        val own = findLinkedBiliFolder(100L, { listOf(folder(10L)) }, { error("not needed") })
        assertEquals(10L to BiliPlaylistKind.CREATED_FAVORITE, own?.let { (folder, kind) -> folder.mediaId to kind })
    }

    @Test
    fun `a link that cannot be found tells a refusal from a folder that does not exist`() = runTest {
        val refusal = runCatching { findLinkedBiliFolder(20L, refused, { emptyList() }) }.exceptionOrNull()
        assertEquals("refused", refusal?.message)

        assertNull(findLinkedBiliFolder(20L, { listOf(folder(10L)) }, { emptyList() }))
    }

    private val refused: suspend () -> List<FavFolder> = { throw IOException("refused") }

    private suspend fun load(
        shown: List<BiliPlaylist>,
        created: suspend () -> List<FavFolder>,
        collected: suspend () -> List<FavFolder>
    ): LibraryBilibiliLoadResult.Loaded =
        loadLibraryBiliFolders(shown, created, collected) { folders, kind -> folders.map { playlist(it.mediaId, kind) } }

    private fun playlist(id: Long, kind: BiliPlaylistKind) =
        BiliPlaylist(mediaId = id, fid = id * 10, mid = 7L, title = "Folder $id", count = 1, coverUrl = "", kind = kind)

    private fun folder(id: Long) = FavFolder(
        mediaId = id, fid = id * 10, mid = 7L, title = "Folder $id", coverUrl = "", intro = "", count = 1,
        likeCount = null, playCount = null, collectCount = null
    )
}
