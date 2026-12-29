package moe.ouom.neriplayer.kmp

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.app.ImportItem
import moe.ouom.neriplayer.kmp.app.ImportOrder
import moe.ouom.neriplayer.kmp.app.ImportPick
import moe.ouom.neriplayer.kmp.app.PlaylistImports
import moe.ouom.neriplayer.kmp.app.video
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.DownloadRecord
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport

class PlaylistImportsTest {
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher()))
    private val store = LibraryStore(context)
    private val http = FakeHttp { request ->
        if ("cloudsearch" in request.url) """{"code":200,"result":{"songs":[
            {"id":186016,"name":"晴天","ar":[{"id":6452,"name":"周杰伦"}],"al":{"id":1,"name":"叶惠美"},"dt":269000},
            {"id":17177324,"name":"Yellow","ar":[{"id":89365,"name":"Coldplay"}],"al":{"id":2,"name":"Parachutes"},"dt":269000}]}}"""
        else if ("bilibili" in request.url) """{"code":0,"data":{"bvid":"BV1xx411c7mD","title":"一首歌","owner":{"mid":1,"name":"UP"},"pages":[{"cid":11,"page":1,"duration":60}],
            "wbi_img":{"img_url":"https://i0.hdslb.com/${"a".repeat(32)}.png","sub_url":"https://i0.hdslb.com/${"b".repeat(32)}.png"}}}"""
        else """{"code":0,"data":{}}"""
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val imports = PlaylistImports(scope, NeteaseApi(NeteaseTransport(http)), BiliApi(http), store, SongEditStore(context))

    @Test
    fun pastedTextIsReadTheWayAndroidReadsIt() = runTest {
        val preview = imports.preview("我的最爱\n周杰伦 - 晴天\nColdplay - Yellow\nColdplay - Yellow", ImportOrder.ARTIST_FIRST, firstLineIsSong = false)
        assertEquals("我的最爱", preview.name)
        assertEquals(listOf("晴天" to "周杰伦", "Yellow" to "Coldplay"), preview.lines.map { it.title to it.artist })
        assertEquals(1, preview.duplicates)
        assertFalse(preview.isTitleFirst)
        assertEquals(1, imports.preview("https://music.163.com/playlist?id=123456", ImportOrder.AUTO, false).linkCount)
    }

    @Test
    fun matchedSongsAreSavedAsAPlaylist() = runTest {
        val session = imports.open("晴天 - 周杰伦\nYellow - Coldplay", ImportOrder.TITLE_FIRST, firstLineIsSong = false)
        assertEquals(2, session.total)
        val items = HashMap<Int, ImportItem>()
        val done = CompletableDeferred<Unit>()
        imports.match(session, onItem = { items[it.index] = it }, onEnd = { done.complete(Unit) })
        done.await()
        assertEquals(listOf("186016", "17177324"), listOf(0, 1).map { items.getValue(it).choices.first().song.id })
        assertTrue(items.values.all { it.isSelectedByDefault && it.choices.first().isCertain })
        val picks = listOf(0, 1).map { ImportPick(items.getValue(it), items.getValue(it).choices.first()) }
        // 补歌名时说不要了，就什么都不写
        assertFailsWith<CancellationException> { imports.save("外部歌单", picks) { false } }
        assertTrue(store.playlists().none { it.name == "外部歌单" })
        val result = imports.save("外部歌单", picks) { true }
        assertEquals(2, result.added)
        assertEquals(listOf("晴天", "Yellow"), store.playlistSongs(result.playlistId).map { it.title })
        assertEquals(result.playlistId to 0, imports.save("外部歌单", picks) { true }.let { it.playlistId to it.added })
        assertEquals(ErrorKind.NAME_TAKEN, assertFailsWith<NeriException> { imports.save("我喜欢的音乐", picks) { true } }.kind)
        scope.cancel()
    }

    /** 旧版本从链接导入的单 P 视频带着那一 P 的编号，再导入一遍不能多出一份 */
    @Test
    fun aVideoImportedByAnOlderVersionIsNotAddedAgain() = runTest {
        val old = song("BV1xx411c7mD", platform = Platform.BILIBILI).copy(partId = 11)
        val id = store.importInto("外部歌单", listOf(old)).first
        val session = imports.open("https://www.bilibili.com/video/BV1xx411c7mD", ImportOrder.AUTO, firstLineIsSong = false)
        val found = CompletableDeferred<ImportItem>()
        imports.match(session, onItem = { found.complete(it) }, onEnd = {})
        val item = found.await()
        assertEquals(id to 0, imports.save("外部歌单", listOf(ImportPick(item, item.choices.first()))) { true }.let { it.playlistId to it.added })
        assertEquals(listOf(old.key), store.playlistSongs(id).map { it.key })
        scope.cancel()
    }

    /** 新编号的先下载好、收藏了，备份再带来旧编号的播放记录，视频页还要认得原来那份。旧编号也在歌单里时用旧的 */
    @Test
    fun aKeptVideoIsStillFoundAfterAnOldBackup() = runTest {
        val new = song("BV1xx411c7mD", platform = Platform.BILIBILI)
        val old = new.copy(partId = 11)
        suspend fun shown() = BiliApi(http).video(CollectionRef(Platform.BILIBILI, CollectionKind.VIDEO, new.id, ""), store).songs.single().key
        assertEquals(new.key, shown())
        store.recordPlay(old)
        assertEquals(old.key, shown())
        store.saveDownload(DownloadRecord(new, "a.m4a", 1, null, null))
        assertEquals(new.key, shown())
        store.saveDownload(DownloadRecord(old, "b.m4a", 1, null, null))
        assertEquals(old.key, shown())
        store.setFavorite(new, true)
        store.removeDownload(new.key)
        assertEquals(new.key, shown())
        store.importInto("外部歌单", listOf(old))
        assertEquals(old.key, shown())
        scope.cancel()
    }
}
