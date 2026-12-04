package moe.ouom.neriplayer.data.local.database

import android.content.Context
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions

class NeriUserDataDatabaseInstanceTest {
    @Test
    fun `getInstance returns the replacement without opening a database`() {
        val replacement = mock(NeriUserDataDatabase::class.java)
        val context = mock(Context::class.java)
        val previous = NeriUserDataDatabase.replaceForTest(replacement)
        try {
            assertSame(replacement, NeriUserDataDatabase.getInstance(context))
            verifyNoInteractions(context, replacement)
        } finally {
            assertSame(replacement, NeriUserDataDatabase.replaceForTest(previous))
        }
    }
}
