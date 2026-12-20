package moe.ouom.neriplayer.data.sync.host

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.sync.runtime.SyncProtocolUpgradeChallenge
import moe.ouom.neriplayer.data.sync.runtime.SyncProtocolUpgradeRequiredException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 已经在 V4 上同步的设备更新应用后，必须先确认所有设备都已更新，才能继续同步 */
class SyncProtocolV5UpgradeRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val target = "a".repeat(64)
    private val other = "b".repeat(64)
    private val fingerprint = "1".repeat(64)
    private val challenge = SyncProtocolUpgradeChallenge(target, fingerprint, fromVersion = 4, toVersion = 5)

    @Test fun `updating the app asks every target synced with V4 and pauses it until confirmed`() = runTest {
        withStore("startup") { store ->
            syncedWithV4(store)
            val repository = SyncProtocolUpgradeRepository(store)
            repository.initializeStartupTargets(setOf(target))
            assertEquals(setOf(target), repository.startupPendingFlow.first())
            assertEquals(4, repository.versionFlow(target).first())
            assertFalse(repository.approvedFlow.first())
            assertFalse(repository.canSyncTarget(target))

            assertRequired(repository, challenge)
            assertFalse(repository.canSyncTarget(target))
            repository.completeStartupUpgrade(target)
            repository.confirmAllDevicesUpdated(true, challenge)
            assertTrue(repository.canSyncTarget(target))
            repository.requireLegacyMigration(challenge)
            repository.markCurrent(target)
            assertEquals(5, repository.versionFlow(target).first())
            assertTrue(repository.startupPendingFlow.first().isEmpty())
            repository.initializeStartupTargets(setOf(target))
            assertTrue(repository.canSyncTarget(target))
        }
    }

    @Test fun `a V4 read keeps the approval and a V5 remote written by another device settles the prompt`() = runTest {
        withStore("settled") { store ->
            val repository = SyncProtocolUpgradeRepository(store)
            assertRequired(repository, challenge)
            repository.markCurrent(target, 4)
            assertEquals(listOf(challenge), repository.pendingFlow.first())
            repository.confirmAllDevicesUpdated(true, challenge)
            repository.markCurrent(target, 4)
            repository.requireLegacyMigration(challenge)
            // 确认之后仍有旧版设备写入，说明并非所有设备都已更新，需要重新确认
            assertRequired(repository, challenge.copy(fingerprint = "2".repeat(64)))
            repository.markCurrent(target)
            assertTrue(repository.pendingFlow.first().isEmpty())
            assertTrue(repository.canSyncTarget(target))
        }
    }

    @Test fun `confirmations left over from the V4 upgrade are dropped and asked again`() = runTest {
        withStore("leftover") { store ->
            syncedWithV4(store)
            store.edit {
                it[stringPreferencesKey("pending_legacy_$target")] = "3:4:$fingerprint"
                it[stringPreferencesKey("approved_legacy_$other")] = "0:4:$fingerprint"
            }
            val repository = SyncProtocolUpgradeRepository(store)
            repository.initializeStartupTargets(setOf(target, other))
            assertTrue(repository.pendingFlow.first().isEmpty())
            assertEquals(setOf(target, other), repository.startupPendingFlow.first())
            assertFalse(repository.canSyncTarget(target) || repository.canSyncTarget(other))
        }
    }

    private suspend fun syncedWithV4(store: DataStore<Preferences>) {
        store.edit {
            it[intPreferencesKey("startup_registration_version")] = 4
            it[intPreferencesKey("observed_protocol_$target")] = 4
        }
    }

    private suspend fun assertRequired(repository: SyncProtocolUpgradeRepository, value: SyncProtocolUpgradeChallenge) {
        val failure = runCatching { repository.requireLegacyMigration(value) }.exceptionOrNull()
        assertTrue(failure is SyncProtocolUpgradeRequiredException)
        assertEquals(value, (failure as SyncProtocolUpgradeRequiredException).challenge)
    }

    private suspend fun TestScope.withStore(name: String, action: suspend (DataStore<Preferences>) -> Unit) {
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(StandardTestDispatcher(testScheduler) + job), produceFile = { File(temporary.root, "$name.preferences_pb") }
        )
        try { action(store) } finally { job.cancelAndJoin() }
    }
}
