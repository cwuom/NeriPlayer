package moe.ouom.neriplayer.platform.netease.auth

import moe.ouom.neriplayer.data.model.netease.auth.NeteaseAccount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseAccountCodecTest {

    @Test
    fun neteaseAccountId_derivesStableIdFromMusicU() {
        val cookies = mapOf("MUSIC_U" to "session-token", "__csrf" to "csrf")
        val first = neteaseAccountId(cookies)
        val second = neteaseAccountId(cookies)

        assertNotNull(first)
        assertEquals(first, second)
    }

    @Test
    fun neteaseAccountId_returnsNullWithoutMusicU() {
        assertNull(neteaseAccountId(mapOf("__csrf" to "csrf")))
        assertNull(neteaseAccountId(emptyMap()))
        assertNull(neteaseAccountId(mapOf("MUSIC_U" to "  ")))
    }

    @Test
    fun accountCollection_roundTripsThroughJson() {
        val collection = NeteaseAccountCollection(
            accounts = listOf(
                NeteaseAccount(
                    accountId = "id-a",
                    userId = 123L,
                    nickname = "甲",
                    avatarUrl = "https://example.com/a.png",
                    cookies = mapOf("MUSIC_U" to "token-a", "os" to "pc"),
                    savedAt = 1_000L,
                    isPrimary = true
                ),
                NeteaseAccount(
                    accountId = "id-b",
                    userId = null,
                    cookies = mapOf("MUSIC_U" to "token-b"),
                    savedAt = 2_000L
                )
            ),
            activeAccountId = "id-b"
        )

        val restored = NeteaseAccountCollection.fromJson(collection.toJson())

        assertEquals(2, restored.accounts.size)
        assertEquals("id-b", restored.activeAccountId)
        assertEquals("id-a", restored.primaryAccount?.accountId)
        assertEquals("id-b", restored.activeAccount?.accountId)
        assertEquals("甲", restored.accounts[0].nickname)
        assertEquals(123L, restored.accounts[0].userId)
        assertEquals("https://example.com/a.png", restored.accounts[0].avatarUrl)
        assertTrue(restored.accounts[0].isPrimary)
        assertFalse(restored.accounts[1].isPrimary)
        assertEquals(mapOf("MUSIC_U" to "token-a", "os" to "pc"), restored.accounts[0].cookies)
    }

    @Test
    fun accountCollection_fromJsonFallsBackToEmpty() {
        val empty = NeteaseAccountCollection.fromJson("not-json")
        assertTrue(empty.accounts.isEmpty())
        assertNull(empty.activeAccountId)
        assertNull(empty.primaryAccount)
    }

    @Test
    fun accountCollection_fromJsonSkipsAccountWithoutId() {
        val collection = NeteaseAccountCollection(
            accounts = listOf(NeteaseAccount(accountId = "id-a", cookies = mapOf("MUSIC_U" to "t"))),
            activeAccountId = "id-a"
        )
        val raw = collection.toJson()
        // 去掉 accountId 字段后应被跳过，而不是解析出空 id 账号
        val broken = raw.replace("\"accountId\":\"id-a\"", "\"accountId\":\"\"")
        val restored = NeteaseAccountCollection.fromJson(broken)
        assertTrue(restored.accounts.isEmpty())
    }

    @Test
    fun account_displayName_prefersNicknameThenUserId() {
        assertEquals("小明", NeteaseAccount("id", userId = 1L, nickname = "小明").displayName())
        assertEquals("网易云账号 42", NeteaseAccount("id", userId = 42L, nickname = null).displayName())
        assertEquals("网易云账号", NeteaseAccount("id", userId = null, nickname = null).displayName())
        assertEquals("网易云账号 1", NeteaseAccount("id", userId = 1L, nickname = "null").displayName())
    }

    @Test
    fun account_hasLoginCookies_onlyChecksMusicU() {
        assertTrue(NeteaseAccount("id", cookies = mapOf("MUSIC_U" to "x")).hasLoginCookies())
        assertFalse(NeteaseAccount("id", cookies = mapOf("__csrf" to "x")).hasLoginCookies())
        assertFalse(NeteaseAccount("id", cookies = emptyMap()).hasLoginCookies())
    }

    @Test
    fun restoredCollection_sanitizesCookies_deduplicatesAndKeepsSinglePrimary() {
        val accounts = listOf(
            NeteaseAccount(
                accountId = "stale-id",
                userId = 7L,
                cookies = mapOf("MUSIC_U" to "token-a", "bad key" to "x"),
                savedAt = 111L,
                isPrimary = true
            ),
            NeteaseAccount(
                accountId = "other-id",
                cookies = mapOf("MUSIC_U" to "token-b"),
                savedAt = 222L,
                isPrimary = true
            ),
            NeteaseAccount(
                accountId = "duplicate-id",
                cookies = mapOf("MUSIC_U" to "token-a"),
                savedAt = 333L
            ),
            NeteaseAccount(accountId = "no-login", cookies = mapOf("__csrf" to "csrf"))
        )

        val restored = restoreNeteaseAccounts(accounts, activeAccountId = "not-found")!!
        val collection = restored.collection

        assertEquals(2, restored.dropped)
        assertEquals(2, collection.accounts.size)
        assertEquals(listOf<Long?>(7L, null), collection.accounts.map { it.userId })
        assertEquals(1, collection.accounts.count { it.isPrimary })
        assertTrue(collection.accounts.first().isPrimary)
        assertEquals(
            neteaseAccountId(mapOf("MUSIC_U" to "token-a")),
            collection.accounts.first().accountId
        )
        assertEquals(
            neteaseAccountId(mapOf("MUSIC_U" to "token-b")),
            collection.accounts[1].accountId
        )
        assertEquals(collection.accounts.first().accountId, collection.activeAccountId)
        assertFalse("bad key" in collection.accounts.first().cookies)
        assertEquals("pc", collection.accounts.first().cookies["os"])
        assertEquals(333L, collection.accounts.first().savedAt)
    }

    @Test
    fun restoredCollection_keepsRequestedActiveAccountAndDropsUnknownPrimary() {
        val accounts = listOf(
            NeteaseAccount(accountId = "a", cookies = mapOf("MUSIC_U" to "token-a"), savedAt = 10L, isPrimary = true),
            NeteaseAccount(accountId = "b", cookies = mapOf("MUSIC_U" to "token-b"), savedAt = 20L)
        )
        val target = neteaseAccountId(mapOf("MUSIC_U" to "token-b"))!!

        val collection = restoredNeteaseAccountCollection(accounts, activeAccountId = target)!!

        assertEquals(target, collection.activeAccountId)
        assertEquals(neteaseAccountId(mapOf("MUSIC_U" to "token-a")), collection.primaryAccount?.accountId)
    }

    @Test
    fun restoredCollection_returnsNullWithoutValidAccounts() {
        assertNull(restoredNeteaseAccountCollection(emptyList(), activeAccountId = null))
        assertNull(
            restoredNeteaseAccountCollection(
                listOf(NeteaseAccount(accountId = "x", cookies = mapOf("__csrf" to "csrf"))),
                activeAccountId = "x"
            )
        )
    }
}
