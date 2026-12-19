package moe.ouom.neriplayer.data.sync.host

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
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

/** 容量不够才升级到 V5：许可按目标生效，读取不高于它的远端不会让许可失效 */
class SyncProtocolV5UpgradeRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val target = "a".repeat(64)
    private val other = "b".repeat(64)
    private val expansion = SyncProtocolUpgradeChallenge(target, target, fromVersion = 4, toVersion = 5)
    private val migration = SyncProtocolUpgradeChallenge(target, "1".repeat(64), fromVersion = 3, toVersion = 4)

    @Test fun `updating the app alone never asks a V4 target to upgrade`() = runTest {
        withStore(File(temporary.root, "startup.preferences_pb")) { store ->
            val repository = SyncProtocolUpgradeRepository(store)
            repository.markCurrent(target)
            repository.initializeStartupTargets(setOf(target))
            assertEquals(emptySet<String>(), repository.startupPendingFlow.first())
            assertEquals(4, repository.versionFlow(target).first())
            assertTrue(repository.canSyncTarget(target))
        }
    }

    @Test fun `a V4 read keeps the pending and approved expansion until V5 is published`() = runTest {
        withStore(File(temporary.root, "expansion.preferences_pb")) { store ->
            val repository = SyncProtocolUpgradeRepository(store)
            assertRequired(repository, expansion)
            repository.markCurrent(target, 4)
            assertEquals(listOf(expansion), repository.pendingFlow.first())
            assertFalse(repository.canSyncTarget(target))

            repository.confirmAllDevicesUpdated(true, expansion)
            assertEquals(emptySet<String>(), repository.startupPendingFlow.first())
            repository.markCurrent(target, 4)
            repository.requireLegacyMigration(expansion)
            assertTrue(repository.canSyncTarget(target))

            repository.markCurrent(target, 5, published = true)
            assertEquals(5, repository.versionFlow(target).first())
            assertEquals(emptyList<SyncProtocolUpgradeChallenge>(), repository.pendingFlow.first())
            assertRequired(repository, expansion)
        }
    }

    @Test fun `an approved expansion covers the baseline migration on the way but no other target`() = runTest {
        withStore(File(temporary.root, "order.preferences_pb")) { store ->
            val repository = SyncProtocolUpgradeRepository(store)
            assertRequired(repository, expansion.copy(fromVersion = 0))
            repository.confirmAllDevicesUpdated(true, expansion.copy(fromVersion = 0))
            repository.requireLegacyMigration(migration)
            repository.requireLegacyMigration(expansion.copy(fromVersion = 3))
            assertRequired(repository, migration.copy(targetId = other))
        }
    }

    @Test fun `a baseline approval never grants the expansion`() = runTest {
        withStore(File(temporary.root, "baseline.preferences_pb")) { store ->
            val repository = SyncProtocolUpgradeRepository(store)
            assertRequired(repository, migration)
            repository.confirmAllDevicesUpdated(true, migration)
            repository.requireLegacyMigration(migration)
            assertRequired(repository, expansion.copy(fromVersion = 3))
        }
    }

    @Test fun `publishing within V4 settles an expansion that is no longer needed`() = runTest {
        withStore(File(temporary.root, "settled.preferences_pb")) { store ->
            val repository = SyncProtocolUpgradeRepository(store)
            assertRequired(repository, expansion)
            repository.markCurrent(target, 4, published = true)
            assertEquals(emptyList<SyncProtocolUpgradeChallenge>(), repository.pendingFlow.first())
            assertTrue(repository.canSyncTarget(target))
        }
    }

    @Test fun `a user can approve V5 for a target that still fits V4`() = runTest {
        withStore(File(temporary.root, "voluntary.preferences_pb")) { store ->
            val repository = SyncProtocolUpgradeRepository(store)
            repository.markCurrent(target, 4)
            assertFalse(repository.expansionApproved(target))
            repository.confirmAllDevicesUpdated(true, SyncProtocolUpgradeRepository.expansionChallenge(target, 4))
            assertTrue(repository.expansionApproved(target))
            assertFalse(repository.expansionApproved(other))
            assertTrue(repository.canSyncTarget(target))
            repository.markCurrent(target, 4)
            assertTrue(repository.expansionApproved(target))
            repository.markCurrent(target, 5, published = true)
            assertFalse(repository.expansionApproved(target))
            assertEquals(5, repository.versionFlow(target).first())
        }
    }

    @Test fun `a voluntary approval cannot bypass a detected upgrade or a newer remote`() = runTest {
        withStore(File(temporary.root, "voluntary-conflict.preferences_pb")) { store ->
            val repository = SyncProtocolUpgradeRepository(store)
            assertRequired(repository, migration)
            assertTrue(runCatching { repository.confirmAllDevicesUpdated(true, expansion) }.exceptionOrNull() is SyncProtocolUpgradeRequiredException)
            repository.markCurrent(other, 5)
            assertTrue(runCatching { repository.confirmAllDevicesUpdated(true, expansion.copy(targetId = other, fingerprint = other)) }
                .exceptionOrNull() is SyncProtocolUpgradeRequiredException)
            assertFalse(repository.expansionApproved(target))
            assertFalse(repository.expansionApproved(other))
        }
    }

    private suspend fun assertRequired(repository: SyncProtocolUpgradeRepository, value: SyncProtocolUpgradeChallenge) {
        val failure = runCatching { repository.requireLegacyMigration(value) }.exceptionOrNull()
        assertTrue(failure is SyncProtocolUpgradeRequiredException)
        assertEquals(value, (failure as SyncProtocolUpgradeRequiredException).challenge)
    }

    private suspend fun TestScope.withStore(file: File, action: suspend (DataStore<Preferences>) -> Unit) {
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(StandardTestDispatcher(testScheduler) + job), produceFile = { file }
        )
        try { action(store) } finally { job.cancelAndJoin() }
    }
}
