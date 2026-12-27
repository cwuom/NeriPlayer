package moe.ouom.neriplayer.core.startup.legacy

import android.content.Context
import android.content.SharedPreferences
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.data.local.database.dao.SyncMetadataDao
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingPhase.REBUILDING_INDEX
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Answers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class LegacyDownloadIndexRebuildTest {
    private val editor = mock(SharedPreferences.Editor::class.java, Answers.RETURNS_SELF)
    private val preferences = mock(SharedPreferences::class.java)
    private val context = mock(Context::class.java)
    private val coordinator = ManagedLibraryProcessingCoordinator
    private val calls = mutableListOf<String>()
    private val attempts = linkedMapOf<String, MigrationMetadataEntity>()
    private val dao = mock(SyncMetadataDao::class.java) { call ->
        when (call.method.name) {
            "getMigrationMetadata" -> attempts[call.arguments[0] as String]
            "upsertMigrationMetadata" -> {
                val entity = call.arguments[0] as MigrationMetadataEntity
                attempts[entity.key] = entity
                Unit
            }
            "deleteMigrationMetadata" -> {
                @Suppress("UNCHECKED_CAST")
                (call.arguments[0] as List<String>).forEach(attempts::remove)
                Unit
            }
            else -> null
        }
    }
    private val published = ManagedLibraryRefreshOutcome.Published(rootKey = "root", songCount = 5_000)

    @Before
    fun setUp() = runTest {
        `when`(editor.commit()).thenReturn(true)
        `when`(preferences.edit()).thenReturn(editor)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSharedPreferences(anyString(), anyInt())).thenReturn(preferences)
        clearState()
    }

    @After
    fun tearDown() = runTest { clearState() }

    @Test
    fun `leaving the app during the rebuild stops coming back after two starts`() = runTest {
        val operationId = beginRebuild()
        listOf("launch-1", "launch-2").forEach { launch ->
            leaveDuringRebuild(launch)
            assertTrue(coordinator.state.value is ManagedLibraryProcessingState.WaitingForRetry)
            assertEquals(operationId, coordinator.state.value.operationId)
        }

        var stateDuringScan: ManagedLibraryProcessingState? = null
        rebuild("launch-3", rescan = { stateDuringScan = coordinator.state.value; published })

        // 状态放开后用户能换目录，会改文件的恢复不能再跑
        assertEquals(listOf("recover", "recover", "scan"), calls)
        assertEquals("the index is still scanned, only without the banner", ManagedLibraryProcessingState.Idle, stateDuringScan)
        assertTrue(attempts.isEmpty())
    }

    @Test
    fun `the last start ends the upgrade even if another scan touched its state`() = runTest {
        val operationId = beginRebuild()
        leaveDuringRebuild("launch-1")
        leaveDuringRebuild("launch-2")
        assertEquals(operationId, beginRebuild())
        val beforeTheScan = coordinator.state.value
        coordinator.waitingForRetry(context, operationId)
        assertNotSame(beforeTheScan, coordinator.state.value)

        rebuild("launch-3", beforeTheScan, rescan = { ManagedLibraryRefreshOutcome.Failed("provider") })

        assertEquals(ManagedLibraryProcessingState.Idle, coordinator.state.value)
        assertTrue(attempts.isEmpty())
    }

    @Test
    fun `a published index ends the upgrade and forgets earlier attempts`() = runTest {
        val operationId = beginRebuild()
        leaveDuringRebuild("launch-1")

        rebuild("launch-2") {
            coordinator.complete(context, operationId)
            published
        }

        assertEquals(listOf("recover", "recover"), calls)
        assertEquals(ManagedLibraryProcessingState.Idle, coordinator.state.value)
        assertTrue(attempts.isEmpty())
    }

    @Test
    fun `an index that was not published keeps the upgrade waiting`() = runTest {
        beginRebuild()
        val outcomes = listOf<suspend () -> ManagedLibraryRefreshOutcome>(
            { ManagedLibraryRefreshOutcome.Failed("provider") },
            { throw IOException("provider") },
            // 扫描发布了但没有收尾，说明那次扫描早于升级，不能算数
            { published }
        )

        outcomes.forEach { outcome ->
            rebuild("launch-1", reconcile = outcome)
            assertTrue(coordinator.state.value is ManagedLibraryProcessingState.WaitingForRetry)
            assertEquals(1, attempts.size)
        }
    }

    private suspend fun beginRebuild(): String =
        checkNotNull(
            coordinator.tryBeginExclusive(context, LEGACY_DATABASE_UPGRADE, REBUILDING_INDEX, resumeWaitingOperation = true)
        )

    private suspend fun leaveDuringRebuild(launch: String) {
        try {
            rebuild(launch) {
                assertEquals("the attempt must be stored before the long rebuild", 1, attempts.size)
                throw CancellationException("the user left")
            }
        } catch (_: CancellationException) {
            return
        }
        fail("the cancellation must reach the caller")
    }

    private suspend fun rebuild(
        launch: String,
        state: ManagedLibraryProcessingState = coordinator.state.value,
        rescan: suspend () -> ManagedLibraryRefreshOutcome = { published },
        reconcile: suspend () -> ManagedLibraryRefreshOutcome = { published }
    ) =
        LegacyDownloadIndexRebuild(
            context = context,
            budget = LegacyDownloadRebuildBudget(dao, LegacyUpgradeLaunchCounter(launch)),
            reconcile = { calls += "recover"; reconcile() },
            rescan = { calls += "scan"; rescan() }
        ).run(state)

    private suspend fun clearState() {
        coordinator.state.value.operationId?.let { coordinator.complete(context, it) }
    }
}
