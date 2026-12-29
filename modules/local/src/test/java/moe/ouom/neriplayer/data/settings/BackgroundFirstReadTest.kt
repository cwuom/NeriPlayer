package moe.ouom.neriplayer.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackgroundFirstReadTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainThread = Executors.newSingleThreadExecutor { Thread(it, "main-like").apply { isDaemon = true } }

    @After
    fun tearDown() {
        mainThread.shutdownNow()
        storeScope.cancel()
    }

    @Test
    fun `a thread can wait for the settings while its own coroutine is still reading them`() {
        val store = BackgroundFirstRead(fileStore())
        val scope = CoroutineScope(mainThread.asCoroutineDispatcher())

        val read = mainThread.submit<Preferences> {
            scope.launch(start = CoroutineStart.UNDISPATCHED) { store.data.first() }
            runBlocking { store.data.first() }
        }

        assertEquals(emptyPreferences(), read.get(20, TimeUnit.SECONDS))
    }

    @Test
    fun `later changes still arrive`() = runTest {
        val store = BackgroundFirstRead(fileStore())
        assertEquals(null, store.data.first()[KEY])

        store.edit { it[KEY] = 7 }

        assertEquals(7, store.data.first()[KEY])
    }

    @Test
    fun `a failed first read is tried again`() = runTest {
        val source = FailingOnceStore()
        val store = BackgroundFirstRead(source)

        assertTrue(runCatching { store.data.first() }.exceptionOrNull() is IOException)
        assertEquals(emptyPreferences(), store.data.first())
        assertEquals(emptyPreferences(), store.data.first())
        assertEquals("once more in the background, then only by the callers", 4, source.reads)
    }

    private fun fileStore() = PreferenceDataStoreFactory.create(scope = storeScope) {
        folder.root.resolve("settings.preferences_pb")
    }

    private class FailingOnceStore : DataStore<Preferences> {
        var reads = 0

        override val data: Flow<Preferences> = flow {
            if (++reads == 1) throw IOException("disk is busy")
            emit(emptyPreferences())
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(emptyPreferences())
    }

    private companion object {
        val KEY = intPreferencesKey("key")
    }
}
