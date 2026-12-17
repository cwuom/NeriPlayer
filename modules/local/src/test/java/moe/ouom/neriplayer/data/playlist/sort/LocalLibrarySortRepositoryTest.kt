package moe.ouom.neriplayer.data.playlist.sort

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortField
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSortOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalLibrarySortRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    private val byTitle = LocalPlaylistSortOrder(LocalPlaylistSortField.TITLE, descending = true)

    @Test
    fun `each page remembers its own order and the default leaves nothing behind`() = runTest {
        withRepository { repository, store ->
            repository.setOrder("folder:/m/Rock", byTitle)

            assertEquals(LocalLibrarySort(byTitle), repository.sortFlow("folder:/m/Rock").first())
            assertEquals(LocalLibrarySort(), repository.sortFlow("folder:/m/Jazz").first())
            // 读过一次之后首帧就能拿到
            assertEquals(LocalLibrarySort(byTitle), repository.cachedSort("folder:/m/Rock"))

            repository.setOrder("folder:/m/Rock", null)
            assertTrue(store.data.first().asMap().isEmpty())
        }
    }

    @Test
    fun `the custom order survives switching to another sort`() = runTest {
        withRepository { repository, _ ->
            repository.saveCustomOrder("album:x", listOf("b", "a"))
            repository.setOrder("album:x", byTitle)

            assertEquals(LocalLibrarySort(byTitle, listOf("b", "a")), repository.sortFlow("album:x").first())
        }
    }

    @Test
    fun `undo brings back the previous order only while nothing newer was saved`() = runTest {
        withRepository { repository, _ ->
            repository.setOrder("p", byTitle)
            val previous = repository.saveCustomOrder("p", listOf("b", "a"))
            assertEquals(LocalLibrarySort(byTitle), previous)
            assertTrue(repository.restore("p", listOf("b", "a"), previous))
            assertEquals(LocalLibrarySort(byTitle), repository.sortFlow("p").first())

            val beforeNext = repository.saveCustomOrder("p", listOf("b", "a"))
            repository.saveCustomOrder("p", listOf("a", "b"))
            assertFalse(repository.restore("p", listOf("b", "a"), beforeNext))
            assertEquals(LocalLibrarySort(LocalPlaylistSortOrder.Default, listOf("a", "b")), repository.sortFlow("p").first())
        }
    }

    @Test
    fun `undo keeps a sort chosen after the save`() = runTest {
        withRepository { repository, _ ->
            repository.saveCustomOrder("p", listOf("a", "b"))
            val previous = repository.saveCustomOrder("p", listOf("b", "a"))
            repository.setOrder("p", byTitle)

            assertTrue(repository.restore("p", listOf("b", "a"), previous))
            assertEquals(LocalLibrarySort(byTitle, listOf("a", "b")), repository.sortFlow("p").first())
        }
    }

    @Test
    fun `unreadable values use the page default and keep the custom order when possible`() = runTest {
        withRepository { repository, store ->
            store.edit { prefs ->
                prefs[stringPreferencesKey("broken")] = "not json"
                prefs[stringPreferencesKey("newer")] = """{"order":"RATING:asc","songs":["a"],"later":1}"""
            }

            assertEquals(LocalLibrarySort(), repository.sortFlow("broken").first())
            assertEquals(LocalLibrarySort(order = null, customKeys = listOf("a")), repository.sortFlow("newer").first())
        }
    }

    private suspend fun TestScope.withRepository(
        block: suspend (LocalLibrarySortRepository, DataStore<Preferences>) -> Unit
    ) {
        val file = temporary.newFile("library_sort.preferences_pb")
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(StandardTestDispatcher(testScheduler) + job),
            produceFile = { file }
        )
        try {
            block(LocalLibrarySortRepository(store), store)
        } finally {
            job.cancelAndJoin()
        }
    }
}
