package moe.ouom.neriplayer.core.update

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdateStateStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `check time and skipped build survive and can be cleared`() = runTest {
        val file = File(temporary.root, "app_update_state.preferences_pb")
        val store = AppUpdateStateStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { file })

        assertEquals(0L, store.lastAutomaticCheckAt())
        assertNull(store.skippedBuildUuid())

        store.setLastAutomaticCheckAt(42L)
        store.setSkippedBuildUuid("uuid")
        assertEquals(42L, store.lastAutomaticCheckAt())
        assertEquals("uuid", store.skippedBuildUuid())

        store.setSkippedBuildUuid(null)
        assertNull(store.skippedBuildUuid())

        assertFalse(store.isGitHubProxyOffered())
        store.setGitHubProxyOffered()
        assertTrue(store.isGitHubProxyOffered())
    }
}
