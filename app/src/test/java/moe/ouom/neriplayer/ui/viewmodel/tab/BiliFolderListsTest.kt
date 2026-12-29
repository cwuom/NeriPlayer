package moe.ouom.neriplayer.ui.viewmodel.tab

import java.io.IOException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.bilibili.collection.FavFolder
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliHttpStatusException
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliPagedItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BiliFolderListsTest {
    private val detailsAsked = mutableListOf<Long>()
    private val shown = listOf(
        playlist(1L, BiliPlaylistKind.CREATED_FAVORITE),
        playlist(2L, BiliPlaylistKind.COLLECTED_FAVORITE),
        playlist(3L, BiliPlaylistKind.COLLECTION)
    )

    @Test
    fun `subscribed folders still show when the list of own folders is refused`() = runTest {
        val loaded = load(shown = emptyList(), created = refused, collected = { all(folder(20L)) })

        assertEquals(listOf(20L to BiliPlaylistKind.COLLECTED_FAVORITE), loaded.playlists.map { it.mediaId to it.kind })
        assertEquals("refused", loaded.error)
    }

    @Test
    fun `the refused side keeps what is shown while the other side is updated`() = runTest {
        val ownRefused = load(shown, created = refused, collected = { all(folder(20L)) })
        assertEquals(listOf(1L, 20L), ownRefused.playlists.map { it.mediaId })

        val subscribedRefused = load(shown, created = { all(folder(10L)) }, collected = refused)
        assertEquals(listOf(10L, 2L, 3L), subscribedRefused.playlists.map { it.mediaId })
        assertEquals("refused", subscribedRefused.error)
    }

    @Test
    fun `a list that broke off halfway adds what was read and removes nothing`() = runTest {
        val loaded = load(shown, created = { firstOf(folder(10L), folder(1L)) }, collected = { firstOf(folder(20L)) })

        assertEquals(listOf(10L, 1L, 20L, 2L, 3L), loaded.playlists.map { it.mediaId })
        assertEquals("cut short", loaded.error)
    }

    @Test
    fun `after a refusal the folders are shown from the list without asking for their details`() = runTest {
        val shownWithCover = shown.map { it.copy(coverUrl = "https://img/${it.mediaId}.jpg") }
        val loaded = load(shownWithCover, created = { all(folder(1L), folder(10L)) }, collected = { firstOf(folder(2L)) })

        assertEquals(emptyList<Long>(), detailsAsked)
        assertEquals(listOf("https://img/1.jpg", "", "https://img/2.jpg", "https://img/3.jpg"), loaded.playlists.map { it.coverUrl })

        // 前后数目对不上、平台却没有拒绝时，照常补全
        load(shown, created = { BiliPagedItems(listOf(folder(10L)), missingPages = 1) }, collected = { all() })
        assertEquals(listOf(10L), detailsAsked)
    }

    @Test
    fun `a refusal while reading details ends them and every folder stays`() = runTest {
        val shownWithCover = shown.map { it.copy(coverUrl = "https://img/${it.mediaId}.jpg") }
        val loaded = load(
            shownWithCover,
            created = { all(folder(1L), folder(10L), folder(11L)) },
            collected = { all(folder(2L)) },
            detail = { if (it == 10L) throw BiliHttpStatusException(412) else folder(it).copy(coverUrl = "https://img/full-$it.jpg") }
        )

        assertEquals("nobody is asked after the refusal", listOf(1L, 10L), detailsAsked)
        assertEquals(listOf(1L, 10L, 11L, 2L), loaded.playlists.map { it.mediaId })
        assertEquals(listOf("https://img/full-1.jpg", "", "", "https://img/2.jpg"), loaded.playlists.map { it.coverUrl })
        assertNull("the lists themselves were read", loaded.error)
    }

    @Test
    fun `one folder without details does not end the others`() = runTest {
        val loaded = load(
            shown,
            created = { all(folder(1L), folder(10L)) },
            collected = { all() },
            detail = { if (it == 1L) throw IOException("code=-404") else folder(it) }
        )

        assertEquals(listOf(1L, 10L), detailsAsked)
        assertEquals(listOf(1L, 10L), loaded.playlists.map { it.mediaId })
    }

    @Test
    fun `an expired login does not empty the library`() = runTest {
        // 登录失效时自建接口报错，订阅接口给的是空列表
        val loaded = load(shown, created = refused, collected = { all() })

        assertEquals(listOf(1L, 2L, 3L), loaded.playlists.map { it.mediaId })
        assertEquals("refused", loaded.error)
    }

    @Test
    fun `folders the account no longer has disappear`() = runTest {
        val loaded = load(shown, created = { all(folder(10L)) }, collected = { all() })

        assertEquals(listOf(10L), loaded.playlists.map { it.mediaId })
        assertNull(loaded.error)
    }

    @Test
    fun `a link to a subscribed folder opens when the list of own folders is refused`() = runTest {
        val found = findLinkedBiliFolder(20L, loadCreated = refused, loadCollected = { all(folder(20L)) })
        assertEquals(20L to BiliPlaylistKind.COLLECTED_FAVORITE, found?.let { (folder, kind) -> folder.mediaId to kind })

        val own = findLinkedBiliFolder(100L, { all(folder(10L)) }, { error("not needed") })
        assertEquals(10L to BiliPlaylistKind.CREATED_FAVORITE, own?.let { (folder, kind) -> folder.mediaId to kind })
    }

    @Test
    fun `a link that cannot be found tells a refusal from a folder that does not exist`() = runTest {
        val ownRefused = runCatching { findLinkedBiliFolder(20L, refused, { all() }) }.exceptionOrNull()
        assertEquals("refused", ownRefused?.message)
        val subscribedCutShort = runCatching { findLinkedBiliFolder(20L, { all(folder(10L)) }, { firstOf(folder(30L)) }) }.exceptionOrNull()
        assertEquals("cut short", subscribedCutShort?.message)

        assertNull(findLinkedBiliFolder(20L, { all(folder(10L)) }, { all() }))
    }

    private val refused: suspend () -> BiliPagedItems<FavFolder> = { throw IOException("refused") }

    private fun all(vararg folders: FavFolder) = BiliPagedItems(folders.toList())

    private fun firstOf(vararg folders: FavFolder) =
        BiliPagedItems(folders.toList(), missingPages = 1, failure = IOException("cut short"))

    private suspend fun load(
        shown: List<BiliPlaylist>,
        created: suspend () -> BiliPagedItems<FavFolder>,
        collected: suspend () -> BiliPagedItems<FavFolder>,
        detail: (Long) -> FavFolder = ::folder
    ): LibraryBilibiliLoadResult.Loaded = loadLibraryBiliFolders(
        shown, created, collected, loadDetail = { detailsAsked += it; detail(it) }
    ) { folders, kind, loadDetail ->
        folders.map { listed ->
            val full = runCatching { loadDetail(listed.mediaId) }.getOrNull() ?: listed
            playlist(listed.mediaId, kind).copy(coverUrl = full.coverUrl)
        }
    }

    private fun playlist(id: Long, kind: BiliPlaylistKind) =
        BiliPlaylist(mediaId = id, fid = id * 10, mid = 7L, title = "Folder $id", count = 1, coverUrl = "", kind = kind)

    private fun folder(id: Long) = FavFolder(
        mediaId = id, fid = id * 10, mid = 7L, title = "Folder $id", coverUrl = "", intro = "", count = 1,
        likeCount = null, playCount = null, collectCount = null
    )
}
