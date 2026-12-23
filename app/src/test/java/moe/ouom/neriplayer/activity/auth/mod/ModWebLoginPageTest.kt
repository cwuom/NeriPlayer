package moe.ouom.neriplayer.activity.auth.mod

import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.manifest.ModWebLogin
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModWebLoginPageTest {
    private fun page(vararg hosts: String, done: List<String> = emptyList(), url: String = "https://example.com/login?next=1") =
        ModWebLoginPage("Demo", url, done, hosts.toList())

    private fun mod(vararg hosts: String, granted: Boolean = true) = InstalledMod(
        ModManifest("a", ModKind.Neri, "a", permissions = listOf("network"), networkHosts = hosts.toList()), "", enabled = true,
        grants = if (granted) setOf("network") else emptySet(), contributions = ModContributions(source = ModSourceSpec("Demo"))
    )

    @Test
    fun onlyCookiesOfDeclaredHostsAreHandedOver() {
        val addresses = page("example.com", "*.example.net", "api.example.org:8443").cookieAddresses(
            listOf("https://sso.other.com/auth?x=1", "https://m.example.net/home#top", "https://example.com/done")
        )
        assertEquals(
            listOf(
                "https://example.com/", "https://m.example.net/", "https://www.example.net/", "https://api.example.org:8443/",
                "https://example.com/login", "https://m.example.net/home", "https://example.com/done"
            ),
            addresses
        )
    }

    @Test
    fun aCookieOfOnePathIsAskedForWithThatPath() {
        val page = page("example.com", url = "https://example.com/auth/login?next=1", done = listOf("sid"))
        val jar = mapOf("https://example.com/" to "lang=zh; id=site", "https://example.com/auth/login" to "sid=x; id=path; lang=zh")
        val cookies = readCookies(page.cookieAddresses(emptyList()).mapNotNull(jar::get))
        assertTrue(page.isDone(cookies))
        assertEquals("what is valid for the whole site wins", mapOf("lang" to "zh", "id" to "site", "sid" to "x"), cookies)
    }

    @Test
    fun aModThatMayReachEverythingStillGetsOnlyTheSignInPage() {
        assertEquals(
            listOf("https://example.com/", "https://example.com/login", "https://example.com/a"),
            page("*").cookieAddresses(listOf("https://sso.other.com/", "https://sso.other.com/login", "https://example.com/a"))
        )
    }

    @Test
    fun pagesOpenOnlyOverHttps() {
        val page = page("example.com", "nas.local")
        assertTrue(page.mayOpen("https://sso.other.com/auth"))
        assertTrue(page.mayOpen("about:blank"))
        for (blocked in listOf("http://nas.local/", "http://other.com/", "intent://scan#Intent;end", "file:///sdcard/a", "javascript:alert(1)", "")) {
            assertFalse(blocked, page.mayOpen(blocked))
        }
        assertEquals("https://example.com/done?a=1", page.secured("http://example.com/done?a=1"))
        assertEquals("https://nas.local:8080/", page.secured("http://nas.local:8080/"))
        for (other in listOf("https://example.com/", "intent://scan#Intent;end", "")) assertNull(other, page.secured(other))
    }

    @Test
    fun itIsDoneWhenEveryAwaitedCookieIsThere() {
        val page = page("example.com", done = listOf("id", "token"))
        assertFalse(page.isDone(mapOf("id" to "1")))
        assertFalse("an empty cookie is a signed-out one", page.isDone(mapOf("id" to "1", "token" to "")))
        assertTrue(page.isDone(mapOf("id" to "1", "token" to "2")))
        assertFalse("without a list the user decides", page("example.com").isDone(mapOf("id" to "1")))
    }

    @Test
    fun theFirstCookieOfANameWins() {
        assertEquals(mapOf("a" to "1", "b" to "x=y", "c" to ""), readCookies(listOf("a=1; b=x=y", " a=2;c=; ;broken")))
    }

    @Test
    fun aPageOutsideTheDeclaredHostsIsRefused() {
        val login = ModWebLogin("https://example.com/login", listOf("token"))
        val page = ModWebLoginPage.of(mod("example.com"), login)
        assertEquals("Demo", page?.title)
        assertEquals(listOf("token"), page?.done)
        assertNull(ModWebLoginPage.of(mod("example.org"), login))
        assertNull("network is off", ModWebLoginPage.of(mod("example.com", granted = false), login))
        assertNull(ModWebLoginPage.of(mod("example.com"), ModWebLogin("http://example.com/login")))
        assertNull(ModWebLoginPage.of(mod("*"), ModWebLogin("nonsense")))
    }
}
