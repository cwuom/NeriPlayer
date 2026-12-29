package moe.ouom.neriplayer.kmp

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.kmp.app.AccountsState
import moe.ouom.neriplayer.kmp.app.MusicCore
import moe.ouom.neriplayer.kmp.app.OpenForm
import moe.ouom.neriplayer.kmp.comments.NeteaseGuard
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Shelf
import moe.ouom.neriplayer.kmp.model.ShelfId
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.NeriException

/** 几次登录不管怎么交错，界面上写的账号和真正在用的登录都得是同一个人，而且是用户最后选的那个 */
internal class AccountSwitchTest : ModTestCase() {
    private val late = CompletableDeferred<String>()
    private val podcast = CollectionRef(Platform.NETEASE, CollectionKind.PODCAST, "7", "夜航电台")

    private val HttpRequest.login: String get() = headers["Cookie"].orEmpty().substringAfter("MUSIC_U=", "").substringBefore(';')

    /** 登录凭据就写成账号的编号，好认。2 号的回答要等到 [late] */
    override fun reply(request: HttpRequest): String = when {
        "/nuser/account/get" in request.url -> if (request.login == "2") runBlocking { late.await() } else profile(request.login)
        "/recommend/songs" in request.url -> runBlocking { late.await() }
        "/x/web-interface/nav" in request.url -> """{"code":0,"data":{"isLogin":true,"mid":42,"uname":"甲"}}"""
        "/x/v2/reply" in request.url -> """{"code":0}"""
        "/rest/" in request.url -> """{"subsonic-response":{"status":"ok","version":"1.16.1","randomSongs":{"song":[{"id":"s1","title":"歌"}]}}}"""
        else -> """{"code":200}"""
    }

    private fun profile(user: String) = """{"code":200,"profile":{"userId":$user,"nickname":"听众 $user"}}"""

    private suspend fun signIn(user: String) = core.signIn(Platform.NETEASE, mapOf("MUSIC_U" to user, "__csrf" to "x"))

    private suspend fun assertEveryoneAgreesOn(user: String) {
        var shown: AccountsState? = null
        val watching = core.observeAccounts { shown = it }
        until("$user is shown") { shown?.netease?.userId == user }
        watching.cancel()
        core.setPodcastSubscribed(podcast, true, user)
        assertEquals(user, http.requests.last { "/djradio/sub" in it.url }.login)
        assertTrue(secrets.values.any { "\"MUSIC_U\":\"$user\"" in it })
    }

    /** 先登录 1，再让 2 登录到一半，这时用户又做了 [change]，之后 2 才等到 [answer] */
    private suspend fun overlapped(answer: String, change: suspend () -> Unit): Throwable? = coroutineScope {
        signIn("1")
        val second = async { runCatching { signIn("2") } }
        until("the slow sign-in is asked about") { http.requests.any { it.login == "2" && "/nuser/account/get" in it.url } }
        assertEveryoneAgreesOn("1")
        change()
        late.complete(answer)
        second.await().exceptionOrNull()
    }

    @Test
    fun aSignInThatFailsLateLeavesTheNewAccountAlone() = withMods {
        assertIs<NeriException>(overlapped("""{"code":500}""") { signIn("3") })
        assertEveryoneAgreesOn("3")
    }

    @Test
    fun aSignInThatSucceedsLateDoesNotReplaceTheNewAccount() = withMods {
        assertIs<CancellationException>(overlapped(profile("2")) { signIn("3") })
        assertEveryoneAgreesOn("3")
    }

    @Test
    fun aCancelledSignInDoesNotComeBack() = withMods {
        assertIs<CancellationException>(overlapped(profile("2")) { core.abandonSignIn(Platform.NETEASE) })
        assertEveryoneAgreesOn("1")
    }

    @Test
    fun signingOutAlsoEndsTheSignInUnderWay() = withMods {
        assertIs<CancellationException>(overlapped(profile("2")) { core.signOut(Platform.NETEASE) })
        assertTrue(secrets.values.none { "MUSIC_U" in it })
        assertFailsWith<NeriException> { core.setPodcastSubscribed(podcast, true, "1") }
    }

    @Test
    fun aLoginIsNeverPairedWithSomeoneElsesAccount() = withMods {
        signIn("1")
        val backup = core.logins.export()
        signIn("3")
        // 旧版本存的凭据没有写是谁的，也一样不能配错
        secrets.entries.forEach { it.setValue(it.value.replace(",\"neri.owner\":\"3\"", "")) }
        assertTrue(secrets.values.none { "neri.owner" in it })
        refusesSecrets = true
        assertFailsWith<NeriException> { core.logins.restore(backup) }
        refusesSecrets = false
        assertEveryoneAgreesOn("3")
        assertFailsWith<NeriException> { core.setPodcastSubscribed(podcast, true, "1") }
        core.logins.restore(backup)
        assertEveryoneAgreesOn("1")
    }

    @Test
    fun aLoginThatCannotBeSavedChangesNothing() = withMods {
        signIn("1")
        refusesSecrets = true
        assertIs<NeriException>(runCatching { signIn("3") }.exceptionOrNull())
        refusesSecrets = false
        assertEveryoneAgreesOn("1")
    }

    @Test
    fun recommendationsThatComeLateAreNotKeptForTheNextAccount() = withMods {
        coroutineScope {
            signIn("1")
            val songs = async { core.shelf(ShelfId.DAILY_SONGS) }
            until("the songs are asked for") { http.requests.any { "/recommend/songs" in it.url } }
            signIn("3")
            late.complete("""{"code":200,"data":{"dailySongs":[{"id":5,"name":"1 号的歌","ar":[{"id":1,"name":"甲"}],"al":{"id":1,"name":"乙"},"dt":1000}]}}""")
            assertEquals(1, songs.await().songs.size)
            assertNull(core.cachedShelf(ShelfId.DAILY_SONGS, 0))
        }
    }

    /** 点了发送到真正发出去之间可能换了账号，话不能由后一个人说 */
    @Test
    fun commentsAreOnlySentByTheAccountThatWroteThem() = withMods {
        core.comments.useGuard(object : NeteaseGuard {
            override fun token(userAgent: String?, done: (String?) -> Unit) = done("checked")
        })
        signIn("1")
        core.signIn(Platform.BILIBILI, mapOf("SESSDATA" to "s", "bili_jct" to "x"))
        val places = listOf(Triple(song("5").copy(albumId = "1"), "1", "comment"), Triple(song("BV17x411w7KC", platform = Platform.BILIBILI), "42", "/x/v2/reply"))
        // 刚登录的和从存下来的登录里恢复的都要认得是谁
        repeat(2) {
            for ((song, mine, path) in places) {
                fun sent() = http.requests.count { path in it.url }
                val before = sent()
                for (other in listOf("3", "")) {
                    assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { core.comments.send(song, "好听", null, null, other) }.kind)
                    assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { core.comments.setLiked(song, "7", true, other) }.kind)
                }
                assertEquals(before, sent())
                core.comments.send(song, "好听", null, null, mine)
                core.comments.setLiked(song, "7", true, mine)
                assertEquals(before + 2, sent())
            }
            core.logins.restore(core.logins.export())
        }
    }

    /** 恢复备份以后，导出之后才添加的服务器排到了前面，首页的歌要从它那里来 */
    @Test
    fun songsOfAnotherServerAreNotKeptWhenABackupReordersThem() = withMods {
        core.addServer("甲", "https://a.example.com", "user", "pass", OpenForm())
        val backup = core.logins.export()
        core.addServer("乙", "https://b.example.com", "user", "pass", OpenForm())
        val before = core.shelf(ShelfId.SERVER_RANDOM)
        assertEquals(1, before.songs.size)
        assertEquals(before, core.cachedShelf(ShelfId.SERVER_RANDOM, 0))
        core.logins.restore(backup)
        assertNull(core.cachedShelf(ShelfId.SERVER_RANDOM, 0))
        val after = core.shelf(ShelfId.SERVER_RANDOM)
        assertNotEquals(before.songs, after.songs)
        // 服务器还是那几台，首页上摆着的那一批就还算数
        core.logins.restore(backup)
        assertEquals(after, core.cachedShelf(ShelfId.SERVER_RANDOM, 0))
    }

    /** 恢复到一半时来取，不能又从换掉的那台取一批存下来 */
    @Test
    fun songsAskedForWhileABackupIsRestoredComeFromTheNewServer() = withMods {
        core.addServer("甲", "https://a.example.com", "user", "pass", OpenForm())
        val backup = core.logins.export()
        core.addServer("乙", "https://b.example.com", "user", "pass", OpenForm())
        val before = core.shelf(ShelfId.SERVER_RANDOM)
        var early: Deferred<Shelf>? = null
        onSecretRead = { name ->
            // 读到这一项时，账号还是换之前的
            if (name == MusicCore.KEY_YOUTUBE && early == null) {
                val asked = CoroutineScope(Dispatchers.Default).async { core.shelf(ShelfId.SERVER_RANDOM) }
                early = asked
                runBlocking { withTimeoutOrNull(500) { asked.join() } }
            }
        }
        core.logins.restore(backup)
        val asked = early!!.await()
        assertNotEquals(before.songs, asked.songs)
        assertEquals(asked, core.cachedShelf(ShelfId.SERVER_RANDOM, 0))
    }
}
