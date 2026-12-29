package moe.ouom.neriplayer.kmp

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.sync.store.FilePreferences
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.PlaylistAction
import moe.ouom.neriplayer.kmp.library.PlaylistHistory
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.server.ServerLibrary
import moe.ouom.neriplayer.kmp.server.ServerLikes
import moe.ouom.neriplayer.kmp.server.ServerLikesStatus
import moe.ouom.neriplayer.kmp.subsonic.SubsonicApi

/** 同步在后台跑，等的是真的时间 */
class ServerLikesTest {
    private var time = 1_790_000_000_000L
    private val server = PretendServer()
    private val device = Device("手机") { time++ }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val api = SubsonicApi(server.http)
    private val servers = ServerLibrary(scope, api, server.client)
    private val path = temporaryDatabasePath() + "-likes.json"
    private var hearts = 0
    private var status = ServerLikesStatus.IDLE
    private val likes = ServerLikes.create(scope, device.context, device.library, servers, api, { FilePreferences(File(path)) }) { hearts++ }

    @AfterTest
    fun stop() = scope.cancel()

    private fun likesTest(block: suspend () -> Unit) = runBlocking {
        withTimeout(60_000) {
            device.library.ensureFavorites()
            likes.start()
            likes.observe { status = it }
            block()
        }
    }

    private suspend fun signIn() {
        api.setAccounts(listOf(server.account))
        servers.accounts.set(listOf(server.account))
    }

    private fun song(id: String) = Song(Platform.SUBSONIC, "$HOME/$id", "歌$id", "某人", durationMs = 200_000)
    private suspend fun local() = device.library.playlistSongs(Database.FAVORITES_ID).map { it.id.removePrefix("$HOME/") }.toSet()

    private suspend fun until(what: String, holds: suspend () -> Boolean) {
        repeat(400) { if (holds()) return else delay(25) }
        throw AssertionError("$what: local=${local()}, server=${server.starred}, status=$status")
    }

    @Test
    fun bothSidesEndUpWithTheSameSongs() = likesTest {
        val netease = Song(Platform.NETEASE, "1", "别处的歌", "某人")
        device.library.setFavorite(song("s1"), true)
        device.library.setFavorite(netease, true)
        server.starred += listOf("s2")
        signIn()
        likes.setEnabled(true)
        until("第一次合并") { local() == setOf("s1", "s2", "1") && server.starred == setOf("s1", "s2") }
        until("同步完成") { status == ServerLikesStatus.SYNCED }
        assertTrue(hearts > 0, "红心要跟着变")
        val added = device.library.playlistSongs(Database.FAVORITES_ID).single { it.id == "$HOME/s2" }
        assertEquals("$HOME/al1", added.albumId, "从服务器来的歌也点得开专辑")

        device.library.setFavorite(song("s2"), false)
        until("本机取消的，服务器跟着取消") { server.starred == setOf("s1") }
        device.library.setFavorite(song("s3"), true)
        until("本机新加的，服务器跟着加") { server.starred == setOf("s1", "s3") }
        assertEquals(setOf("s1", "s3", "1"), local())
    }

    /** 先当成关着会把上次的记录清掉，等于忘了哪些歌是两边都有过的 */
    @Test
    fun nothingHappensBeforeTheSettingIsKnown() = likesTest {
        server.starred += "s2"
        signIn()
        device.library.setFavorite(song("s1"), true)
        delay(1_500)
        assertEquals(setOf("s1"), local())
        assertEquals(0, server.count("star"))
        likes.setEnabled(false)
        delay(300)
        assertFalse(likes.isOn)
        assertEquals(0, server.count("star"))
    }

    /** 关着的时候改过收藏，再打开要看现在的，不能照关掉之前的那份去对 */
    @Test
    fun switchingItBackOnSeesWhatChangedMeanwhile() = likesTest {
        server.starred += listOf("s2")
        signIn()
        likes.setEnabled(true)
        until("第一次合并") { local() == setOf("s2") && status == ServerLikesStatus.SYNCED }
        likes.setEnabled(false)
        until("关掉") { status == ServerLikesStatus.IDLE }
        device.library.setFavorite(song("s1"), true)
        device.library.setFavorite(song("s2"), false)
        server.starred.clear()
        delay(300)
        likes.setEnabled(true)
        until("补上关着时新收藏的") { server.starred == setOf("s1") }
        until("同步完成") { status == ServerLikesStatus.SYNCED }
        assertEquals(setOf("s1") to setOf("s1"), local() to server.starred.toSet())
    }

    /** 导入带来的服务器还可能被撤销，那时收藏已经合到一起就收不回来了 */
    @Test
    fun aServerThatMayStillBeUndoneIsNotSynced() = likesTest {
        server.starred += "s2"
        device.library.setFavorite(song("s1"), true)
        likes.setEnabled(true)
        likes.hold(true)
        signIn()
        delay(1_500)
        assertEquals(setOf("s1") to 0, local() to server.count("star"))
        likes.hold(false)
        until("留下来的照样对") { local() == setOf("s1", "s2") && server.starred == setOf("s1", "s2") }
    }

    /** 早就对上了再导入，这时点的红心可能会写到导入带来的账号里 */
    @Test
    fun heartsWaitWhileTheServersMayStillBeUndone() = likesTest {
        server.starred += "s2"
        signIn()
        likes.setEnabled(true)
        until("先对上") { status == ServerLikesStatus.SYNCED && local() == setOf("s2") }
        likes.hold(true)
        device.library.setFavorite(song("s1"), true)
        device.library.setFavorite(song("s2"), false)
        delay(1_500)
        assertEquals(setOf("s2"), server.starred.toSet())
        assertEquals(setOf("s1"), local())
        likes.hold(false)
        until("留着的都补上") { server.starred == setOf("s1") && local() == setOf("s1") }
    }

    /** 名单是从原来的账号读的，读回来时已经在换账号了，两边就都不能再动 */
    @Test
    fun aSyncUnderWayStopsWhenTheServersAreReplaced() = likesTest {
        device.library.setFavorite(song("s1"), true)
        server.answers["getStarred2"] = {
            likes.hold(true)
            runBlocking { delay(300) }
            """"starred2":{"song":[${server.song("s2")}],"album":[],"artist":[]}"""
        }
        signIn()
        likes.setEnabled(true)
        until("读过一次名单") { server.count("getStarred2") > 0 }
        delay(1_500)
        assertEquals(setOf("s1") to 0, local() to server.count("star"))
        assertEquals(ServerLikesStatus.IDLE to 1, status to server.count("getStarred2"))
        server.answers.clear()
        server.starred += "s3"
        likes.hold(false)
        until("之后从头对一遍") { server.starred == setOf("s1", "s3") && local() == setOf("s1", "s3") }
    }

    /** 刚写进曲库就被停下，界面上的红心也要跟着变 */
    @Test
    fun aHeartAlreadySavedIsShownWhenTheSyncIsStopped() = runBlocking {
        device.library.ensureFavorites()
        val favorites = LocalPlaylistRepository(device.library, { listOf(song("s1")) }) { hearts++ }
        val job = launch(start = CoroutineStart.LAZY) { favorites.addSongsToPlaylist(Database.FAVORITES_ID, emptyList()) }
        device.context.database.onFavoritesChange = { _, _, _ -> job.cancel() }
        job.join()
        assertEquals(setOf("s1") to 1, local() to hearts)
    }

    @Test
    fun songsBroughtInBySyncAreMarkedInTheHistory() = likesTest {
        server.starred += "s2"
        signIn()
        likes.setEnabled(true)
        until("从服务器加进来") { "s2" in local() }
        val change = PlaylistHistory(device.context).list(Database.FAVORITES_ID).first()
        assertEquals(PlaylistAction.ADD_SONGS to true, change.action to change.fromSync)
    }
}
