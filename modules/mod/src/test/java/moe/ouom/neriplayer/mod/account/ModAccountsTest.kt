package moe.ouom.neriplayer.mod.account

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.manifest.ModWebLogin
import moe.ouom.neriplayer.mod.runtime.ModCallException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModAccountsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val manager get() = harness.manager
    private val accounts get() = manager.accounts

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
        harness.clock.set(System.currentTimeMillis())
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    /** 会话里的 use 是还能用几次，用完了服务器就说登录失效 */
    private suspend fun install(login: String, search: String = "return []") = harness.install(
        neri(
            """
            let renewals = 0
            neri.source({
              name: 'Demo',
              login: { $login },
              search: async (query) => { const session = await neri.account.session(); $search },
            })
            """.trimIndent(),
            "permission account", "permission source"
        )
    )

    private suspend fun search() =
        manager.call(ID, "source.search", buildJsonObject { put("query", "q"); put("page", 1) }, ModPermission.Source).toString()

    private suspend fun signIn() = accounts.login(ID, mapOf("user" to "a"), emptyList())

    private fun failure(block: suspend () -> Unit): String? =
        runCatching { runBlocking { block() } }.exceptionOrNull().also { assertTrue("$it", it is IOException) }?.message

    private val submit = "submit: async ({ user }) => ({ name: user, session: { token: 'old' } })"
    private val refuseOld = "if (session.token === 'old') throw neri.account.expired(); return [session.token + renewals]"

    @Test
    fun anExpiredSignInIsRenewedOnceAndTheRequestRunsAgain() = runBlocking {
        install("$submit, refresh: async ({ token }) => { renewals++; return { session: { token: token + '-new' } } }", refuseOld)
        signIn()
        val before = manager.find(ID)?.accountAt
        val content = manager.find(ID)?.contentOwner
        val answers = List(4) { async { search() } }.awaitAll()
        assertEquals("requests that arrive together share one renewal", setOf("""["old-new1"]"""), answers.toSet())
        assertEquals("""{"token":"old-new"}""", harness.vault.sessions[ID])
        val mod = manager.find(ID)!!
        assertEquals("a", mod.accountName)
        assertTrue(mod.accountAt > before!!)
        assertFalse(mod.accountExpired)
        assertEquals("the same account keeps its lists", content, mod.contentOwner)
        signIn()
        assertNotEquals("the same name may be somebody else on another server", content, manager.find(ID)!!.contentOwner)
    }

    @Test
    fun aSignInThatCannotBeRenewedAsksTheUser() = runBlocking {
        install("$submit, refresh: async () => null", refuseOld)
        signIn()
        assertTrue("expired" in failure { search() }.orEmpty())
        assertTrue(manager.find(ID)!!.accountExpired)
        assertEquals("the name stays so the user knows which account", "a", manager.find(ID)?.accountName)
        signIn()
        assertFalse("signing in again clears it", manager.find(ID)!!.accountExpired)
    }

    @Test
    fun aSignInWithoutRenewalIsMarkedRightAway() = runBlocking {
        install(submit, refuseOld)
        signIn()
        failure { search() }
        assertTrue(manager.find(ID)!!.accountExpired)
    }

    @Test
    fun aSignInIsRenewedBeforeItsNextUseOnceTheTimeIsUp() = runBlocking {
        install(
            "$submit, refreshHours: 2, refresh: async () => { renewals++; return { session: { token: 'fresh' } } }",
            "return [session.token + renewals]"
        )
        harness.clock.set(System.currentTimeMillis())
        signIn()
        assertEquals("""["old0"]""", search())
        harness.clock.set(System.currentTimeMillis() - 3 * 60 * 60 * 1000L)
        signIn()
        // 登录的时刻只会往后走，换一个三小时前登录的账号要重新装
        accounts.logout(ID)
        manager.uninstall(ID)
        install(
            "$submit, refreshHours: 2, refresh: async () => { renewals++; return { session: { token: 'fresh' } } }",
            "return [session.token + renewals]"
        )
        signIn()
        assertEquals("""["fresh1"]""", search())
    }

    @Test
    fun aTemporaryFailureToRenewKeepsTheSignIn() = runBlocking {
        install("$submit, refreshHours: 2, refresh: async () => { throw new Error('offline') }", "return [session.token]")
        harness.clock.set(System.currentTimeMillis() - 3 * 60 * 60 * 1000L)
        signIn()
        assertEquals("""["old"]""", search())
        assertFalse(manager.find(ID)!!.accountExpired)
        assertTrue("offline" in harness.log(ID))
    }

    @Test
    fun aRenewalThatFinishesAfterTheAccountChangedIsDropped() = runBlocking {
        install(submit)
        signIn()
        val mod = manager.find(ID)!!
        val late = buildJsonObject { put("at", mod.accountAt); put("session", "late") }
        accounts.login(ID, mapOf("user" to "b"), emptyList())
        assertEquals("the account has changed", failure { accounts.save(mod, late) })
        assertEquals("the account has changed", failure { accounts.expire(mod, late) })
        assertEquals("""{"token":"old"}""", harness.vault.sessions[ID])
        accounts.logout(ID)
        assertEquals("nobody is signed in", failure { accounts.save(mod, late) })
        assertNull(harness.vault.sessions[ID])
        assertEquals("null", accounts.state(manager.find(ID)!!).toString())
    }

    @Test
    fun aRenewedSessionHasToFit() = runBlocking {
        install(submit)
        signIn()
        val mod = manager.find(ID)!!
        val huge = buildJsonObject { put("at", mod.accountAt); put("session", "x".repeat(70_000)) }
        assertEquals("the session is too large", failure { accounts.save(mod, huge) })
        assertEquals("missing argument: session", failure { accounts.save(mod, buildJsonObject { put("at", mod.accountAt) }) })
    }

    @Test
    fun aSessionThatIsTooLargeIsRefusedAtSignInToo() = runBlocking {
        install("submit: async () => ({ name: 'a', session: 'x'.repeat(70000) })")
        assertEquals("the session is too large", failure { signIn() })
        assertNull(harness.vault.sessions[ID])
        assertNull(manager.find(ID)?.accountName)
    }

    @Test
    fun anAccountNeedsAName() = runBlocking {
        install("submit: async () => ({ name: '  ', session: 'x' })")
        assertTrue("login.submit must return { name }" in failure { signIn() }.orEmpty())
    }

    @Test
    fun aFailedSignInKeepsTheServersOfTheOldOne() = runBlocking {
        install("submit: async ({ user }) => { if (user === 'b') throw new Error('wrong password'); return { name: user } }")
        accounts.login(ID, mapOf("user" to "a"), listOf("old.example.com"))
        assertEquals("wrong password", failure { accounts.login(ID, mapOf("user" to "b"), listOf("new.example.com")) })
        assertEquals(listOf("old.example.com"), manager.find(ID)?.serverHosts)
        accounts.login(ID, mapOf("user" to "c"), listOf("new.example.com"))
        assertEquals(listOf("new.example.com"), manager.find(ID)?.serverHosts)
    }

    /** 登录到一半应用被关掉时，留在磁盘上的要是旧账号的服务器 */
    @Test
    fun theServerOfAnUnfinishedSignInIsNotKept() = runBlocking {
        harness.install(
            neri(
                """
                neri.source({ name: 'Demo', login: { submit: async ({ user }) => { await neri.platform.songs('netease', '6'); return { name: user } } } })
                """.trimIndent(),
                "permission account", "permission source", "permission platform.read", "permission network a.example.com"
            )
        )
        val hosts = { manager.find(ID)!!.let { mod -> mod.serverHosts to mod.allowedHosts().map(NetworkRule::pattern).drop(1) } }
        accounts.login(ID, mapOf("user" to "a"), listOf("old.example.com"))
        val goOn = CompletableDeferred<Unit>()
        harness.services.platforms.beforeReading = { goOn.await() }
        val signingIn = async(Dispatchers.Default) { accounts.login(ID, mapOf("user" to "b"), listOf("new.example.com")) }
        harness.waitFor("the sign-in") { "new.example.com" in hosts().second }
        assertEquals(listOf("old.example.com") to listOf("old.example.com", "new.example.com"), hosts())
        goOn.complete(Unit)
        signingIn.await()
        assertEquals(listOf("new.example.com") to listOf("new.example.com"), hosts())
    }

    @Test
    fun anAccountThatWasSwitchedInDuringARetryIsNotCalledExpired() = runBlocking {
        install(
            "submit: async ({ user }) => ({ name: user, session: { token: user } }), refresh: async () => ({ session: { token: 'renewed' } })",
            """
            if (session.token === 'renewed') {
              console.log('trying again')
              while ((await neri.account.state()).name !== 'b') await new Promise((next) => setTimeout(next, 5))
            }
            throw neri.account.expired()
            """.trimIndent()
        )
        signIn()
        val searching = async(Dispatchers.Default) { runCatching { search() } }
        harness.waitFor("the retry") { "trying again" in harness.log(ID) }
        accounts.login(ID, mapOf("user" to "b"), emptyList())
        assertTrue(searching.await().isFailure)
        assertEquals("b" to false, manager.find(ID)!!.let { it.accountName to it.accountExpired })
    }

    /** 上一个账号发出去的请求很晚才说登录失效，换上来的账号不能替它重做，也不能被当成失效 */
    @Test
    fun aRequestOfTheLastAccountIsNotDoneAgainForTheNextOne() = runBlocking {
        install(
            "submit: async ({ user }) => ({ name: user, session: { token: user } }), refresh: async () => { console.log('renewed'); return { session: { token: 'renewed' } } }",
            """
            console.log('asked as ' + session.token)
            while ((await neri.account.state()).name !== 'b') await new Promise((next) => setTimeout(next, 5))
            throw neri.account.expired()
            """.trimIndent()
        )
        signIn()
        val searching = async(Dispatchers.Default) { runCatching { search() } }
        harness.waitFor("the first try") { "asked as" in harness.log(ID) }
        accounts.login(ID, mapOf("user" to "b"), emptyList())
        assertTrue(searching.await().isFailure)
        val log = harness.log(ID)
        assertEquals("asked once, nothing was renewed", 1 to false, log.split("asked as").size - 1 to ("renewed" in log))
        assertEquals("b" to false, manager.find(ID)!!.let { it.accountName to it.accountExpired })
    }

    @Test
    fun nothingIsLeftBehindWhenTheModGoesDuringASignIn() = runBlocking {
        install(submit)
        signIn()
        val mod = manager.find(ID)!!
        manager.uninstall(ID)
        assertNull(harness.vault.sessions[ID])
        val late = buildJsonObject { put("at", mod.accountAt); put("session", "late") }
        assertEquals("nobody is signed in", failure { accounts.save(mod, late) })
        // 登录的回答在卸载之后才到
        assertEquals("mod is not installed", failure { accounts.keep(ID, "a", late) })
        assertNull(harness.vault.sessions[ID])
    }

    @Test
    fun aSessionWithoutAnAccountIsNotHandedOut() = runBlocking {
        install(submit, "return [session]")
        harness.vault.sessions[ID] = "\"left over\""
        assertEquals("[null]", search())
    }

    @Test
    fun theUserReadsWhatTheModSaysAboutTheExpiredSignIn() = runBlocking {
        val sayWhy = "throw neri.account.expired('会员到期了，请重新登录')"
        install("$submit, refresh: async () => null", sayWhy)
        signIn()
        assertEquals("会员到期了，请重新登录", failure { search() })
        manager.uninstall(ID)
        install("$submit, refresh: async () => { $sayWhy }", "await neri.account.renew(); return []")
        signIn()
        assertEquals("会员到期了，请重新登录", failure { search() })
        assertTrue("a renewal that says so counts as given up", manager.find(ID)!!.accountExpired)
    }

    @Test
    fun anExpiredSignInWithoutAReasonIsKnownToTheApp() = runBlocking {
        install("$submit, refresh: async () => null", refuseOld)
        signIn()
        val expired = runCatching { search() }.exceptionOrNull() as ModCallException
        assertEquals(ModCallException.EXPIRED to ModCallException.EXPIRED_MESSAGE, expired.code to expired.message)
    }

    @Test
    fun withoutTheAccountPermissionTheRestStillWorks() = runBlocking {
        harness.install(
            neri(
                """
                neri.source({
                  name: 'Demo', login: { $submit, refreshHours: 2, refresh: async () => null }, search: async () => ['open to all'],
                })
                """.trimIndent(),
                "permission account", "permission source"
            ),
            setOf(ModPermission.Source)
        )
        assertEquals("""["open to all"]""", search())
    }

    @Test
    fun aWriteIsNotDoneAgainAfterARenewal() = runBlocking {
        harness.install(
            neri(
                """
                let writes = 0
                neri.source({
                  name: 'Demo', login: { $submit, refresh: async () => ({ session: { token: 'new' } }) },
                  create: async () => {
                    writes++
                    if ((await neri.account.session()).token === 'old') throw neri.account.expired()
                    return String(writes)
                  },
                })
                """.trimIndent(),
                "permission account", "permission source"
            )
        )
        signIn()
        suspend fun create() = manager.call(ID, "source.create", buildJsonObject { put("title", "t") }, ModPermission.Source).toString()
        val renewed = runCatching { create() }.exceptionOrNull() as ModCallException
        assertEquals(ModCallException.RENEWED to "the sign-in was renewed, please try again", renewed.code to renewed.message)
        assertEquals("the renewal is kept", """{"token":"new"}""", harness.vault.sessions[ID])
        assertEquals("the user tries again and it runs once more", "\"2\"", create())
    }

    @Test
    fun aCodeIsFollowedUntilSomebodyScansIt() = runBlocking {
        install(
            """
            qr: {
              create: async () => ({ text: 'https://example.com/scan', hint: 'Use the app', ticket: { step: 0 } }),
              check: async (ticket) => { renewals++; return [undefined, 'scanned', { name: 'c', session: 'by-code' }, 'expired'][renewals - 1] },
            }
            """
        )
        assertEquals(false, manager.find(ID)?.contributions?.source?.login?.form)
        val code = accounts.startQr(ID)
        assertEquals("https://example.com/scan" to "Use the app", code.text to code.hint)
        assertEquals("""{"step":0}""", code.ticket.toString())
        assertEquals(ModQrState.Waiting, accounts.checkQr(ID, code))
        assertEquals(ModQrState.Scanned, accounts.checkQr(ID, code))
        assertNull(manager.find(ID)?.accountName)
        assertEquals(ModQrState.Done, accounts.checkQr(ID, code))
        assertEquals("c", manager.find(ID)?.accountName)
        assertEquals("\"by-code\"", harness.vault.sessions[ID])
        assertEquals(ModQrState.Expired, accounts.checkQr(ID, code))
    }

    @Test
    fun aCodeWithoutTextIsRefused() = runBlocking {
        install("qr: { create: async () => ({ text: 'x'.repeat(2000) }), check: async () => null }")
        assertEquals("login returned no code", failure { accounts.startQr(ID) })
    }

    @Test
    fun aWebPageHandsItsCookiesToTheMod() = runBlocking {
        install(
            """
            web: {
              url: 'https://example.com/login', done: 'token',
              finish: async ({ cookies, url, userAgent }) => ({ name: url + userAgent, session: cookies.token }),
            }
            """
        )
        assertEquals(ModWebLogin("https://example.com/login", listOf("token")), manager.find(ID)?.contributions?.source?.login?.web)
        assertEquals("page/agent", accounts.finishWeb(ID, mapOf("token" to "t", "other" to "o"), "page/", "agent"))
        assertEquals("\"t\"", harness.vault.sessions[ID])
    }
}
