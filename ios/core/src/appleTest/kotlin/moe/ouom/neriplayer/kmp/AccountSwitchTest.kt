package moe.ouom.neriplayer.kmp

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.kmp.app.AccountsState
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ShelfId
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
}
