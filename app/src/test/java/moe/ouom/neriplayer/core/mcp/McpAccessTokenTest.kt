package moe.ouom.neriplayer.core.mcp

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import java.io.IOException
import java.security.KeyStoreException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

// 需要真实的 SharedPreferences 落盘行为来区分持久存储和内存回退
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class McpAccessTokenTest {
    private val name = "mcp-token-${UUID.randomUUID()}"
    private val stored: SharedPreferences
        get() = RuntimeEnvironment.getApplication().getSharedPreferences(name, Context.MODE_PRIVATE)
    private var deletes = 0
    private val delete = { deletes++; stored.edit().clear().commit() }

    @Test fun keepsTheStoredTokenUntilItIsReset() {
        val first = resolveMcpToken(name, false, { stored }, delete)
        assertEquals(first, resolveMcpToken(name, false, { stored }, delete))
        val rotated = resolveMcpToken(name, true, { stored }, delete)
        assertNotEquals(first, rotated)
        assertEquals(rotated, resolveMcpToken(name, false, { stored }, delete))
        assertEquals(0, deletes)
    }

    @Test fun rebuildsTheStoreWhenTheSavedTokenCannotBeDecrypted() {
        val undecryptable = mock(SharedPreferences::class.java)
        `when`(undecryptable.getString(anyString(), isNull())).thenThrow(SecurityException("Could not decrypt value"))
        var opens = 0
        val open = { if (opens++ == 0) undecryptable else stored }
        val token = resolveMcpToken(name, false, open, delete)
        assertEquals(1, deletes)
        assertEquals(token, stored.getString("token", null))
        assertEquals(token, resolveMcpToken(name, false, { stored }, delete))
    }

    @Test fun resetDropsTheStoredTokenWhenOnlyMemoryStorageIsAvailable() {
        val old = resolveMcpToken(name, false, { stored }, delete)
        val locked = { throw IllegalStateException("open", KeyStoreException("locked")) }
        // 不重置时保留原文件，系统密钥恢复后原令牌继续可用
        val temporary = resolveMcpToken(name, false, locked, delete)
        assertEquals(0, deletes)
        assertEquals(old, stored.getString("token", null))
        val rotated = resolveMcpToken(name, true, locked, delete)
        assertNotEquals(temporary, rotated)
        assertEquals(1, deletes)
        assertEquals(null, stored.getString("token", null))
        assertEquals(rotated, resolveMcpToken(name, false, locked, delete))
    }

    @Test fun resetFailsWhenTheStoredTokenCannotBeDropped() {
        val locked = { throw IllegalStateException("open", KeyStoreException("locked")) }
        val current = resolveMcpToken(name, false, locked, delete)
        assertThrows(IOException::class.java) { resolveMcpToken(name, true, locked) { false } }
        assertEquals(current, resolveMcpToken(name, false, locked, delete))
    }
}
