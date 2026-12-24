package moe.ouom.neriplayer.core.mod.source

import android.database.SQLException
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class AppFavoritesTest {
    @Test
    fun aFullDatabaseCountsAsNotSaved() {
        val full = SQLException("database or disk is full")
        val seen = assertThrows(IOException::class.java) { runBlocking { asIoFailure { throw full } } }
        assertSame(full, seen.cause)
    }

    @Test
    fun aMistakeInTheCodeIsNotHidden() {
        assertThrows(IllegalStateException::class.java) { runBlocking { asIoFailure { error("a bug") } } }
    }
}
