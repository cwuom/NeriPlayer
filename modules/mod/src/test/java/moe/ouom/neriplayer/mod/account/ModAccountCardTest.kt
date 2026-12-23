package moe.ouom.neriplayer.mod.account

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.plain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 账号卡片上的头像、说明和标记 */
class ModAccountCardTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val card get() = harness.manager.find(ID)!!.accountCard

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun signIn(account: String, menu: String = "") {
        harness.install(
            neri(
                """
                neri.source({
                  name: 'Demo', search: async () => [],
                  login: { submit: async () => ({ name: 'a', session: 1, $account }), refresh: async () => ({ session: 2, badge: 'Gold' }) },
                })
                neri.menu({ id: 'change', title: 'change', onClick: async () => { $menu } })
                """.trimIndent(), "permission source", "permission account", "permission ui.menu", "permission network img.test"
            )
        )
        harness.manager.accounts.login(ID, emptyMap(), emptyList())
    }

    private suspend fun change() {
        harness.manager.runMenuItem(ID, harness.manager.find(ID)!!.contributions.menu.single().id, harness.services.song)
    }

    @Test
    fun aSignInFillsTheCard() = runBlocking {
        signIn("avatarUrl: 'https://img.test/a.jpg', detail: ' 编号\\n 1 ', badge: 'Plus', expiresAt: new Date(2000000000000)")
        assertEquals("https://img.test/a.jpg", plain(card.avatarUrl))
        assertEquals("编号 1", card.detail)
        assertEquals("Plus", card.shownBadge(1_999_999_999_999))
        assertNull("the badge ends with it", card.shownBadge(2_000_000_000_000))
    }

    @Test
    fun onlyWhatIsGivenChanges() = runBlocking {
        signIn(
            "detail: 'one', badge: 'Plus'",
            "await neri.account.update({ detail: null, avatarUrl: 'https://img.test/b.jpg', expiresAt: '2033-05-18T03:33:20Z' }); " +
                "const state = await neri.account.state(); console.log(state.badge + ' ' + state.avatarUrl + ' ' + state.expiresAt)"
        )
        val at = harness.manager.find(ID)!!.accountAt
        change()
        assertEquals("Plus", card.badge)
        assertNull(card.detail)
        assertEquals(2_000_000_000_000, card.expiresAt)
        assertEquals("the sign-in itself stays the same", at, harness.manager.find(ID)!!.accountAt)
        assertTrue(harness.log(ID), "Plus https://img.test/b.jpg 2000000000000" in harness.log(ID))
    }

    @Test
    fun aRenewalMayBringNewDetails() = runBlocking {
        signIn("detail: 'one'", "await neri.account.renew()")
        change()
        assertEquals("Gold", card.badge)
        assertEquals("one", card.detail)
    }

    @Test
    fun picturesFromElsewhereAreRefused() = runBlocking {
        signIn("avatarUrl: 'https://elsewhere.test/a.jpg', badge: '${"很".repeat(40)}', expiresAt: 'soon'")
        assertNull(card.avatarUrl)
        assertTrue("avatarUrl" in harness.log(ID))
        assertEquals(16, card.badge?.length)
        assertNull(card.expiresAt)
    }

    @Test
    fun signingOutClearsTheCard() = runBlocking {
        signIn("badge: 'Plus'", "await neri.account.update({ badge: 'x' })")
        harness.manager.accounts.logout(ID)
        assertEquals(ModAccountCard(), card)
        val error = runCatching { change() }.exceptionOrNull()
        assertTrue("$error", error is IOException)
        assertEquals(ModAccountCard(), card)
    }
}
