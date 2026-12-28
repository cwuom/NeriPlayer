package moe.ouom.neriplayer.data.sync.work

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ListenableWorker.Result as WorkResult
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncWorkerOutcome
import moe.ouom.neriplayer.data.sync.github.GitHubSyncManager
import moe.ouom.neriplayer.data.sync.github.GitHubSyncWorker
import moe.ouom.neriplayer.data.sync.host.SyncProtocolUpgradeRepository
import moe.ouom.neriplayer.data.sync.schedule.SyncWorkerHost
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.store.webdav.WebDavStorage
import moe.ouom.neriplayer.data.sync.webdav.WebDavSyncManager
import moe.ouom.neriplayer.data.sync.webdav.WebDavSyncWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class SyncWorkerExecutionBoundaryTest {
    @Test
    fun `startup changes get one playback follow up then stop reading until pause on both providers`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        for (provider in Provider.entries) {
            val workerClass = when (provider) {
                Provider.GITHUB -> GitHubSyncWorker::class.java
                Provider.WEBDAV -> WebDavSyncWorker::class.java
            }
            val manager = mock(WorkManager::class.java)
            val scheduler = SyncWorkScheduler(workerClass, "sync", "periodic", { manager }, { true }, {})
            val host = RecordingHost().apply { playback = true }
            var revision = 0
            var reads = 0
            var commits = 0
            var input = startupInput()
            host.synchronizeAction = {
                withContext(dispatcher) {
                    val captured = revision
                    reads++
                    val progress = launch {
                        while (host.playback) {
                            delay(15_000L)
                            revision++
                        }
                    }
                    delay(20_000L)
                    progress.cancelAndJoin()
                    if (captured == revision) {
                        commits++
                    } else {
                        scheduler.scheduleFollowUp(host.startup, 5_000L, host.playback)
                    }
                    Result.success(SyncResult(captured == revision, "sync"))
                }
            }
            host.onDefer = { scheduler.scheduleDelayed(false, false, 60_000L, true) }
            repeat(5) { index ->
                withWorker(provider, input, host) { assertEquals(WorkResult.success(), it.doWork()) }
                val requests = mockingDetails(manager).invocations.toList()
                assertEquals(index + 1, requests.size)
                val invocation = requests.last()
                assertEquals(if (index == 0) "sync_startup" else "sync", invocation.getArgument<String>(0))
                val request = invocation.getArgument<OneTimeWorkRequest>(2)
                input = request.workSpec.input
                delay(request.workSpec.initialDelay)
            }
            assertEquals(2, reads)
            assertEquals(3, host.calls.count { it == "defer" })
            assertEquals(0, commits)
            host.playback = false
            withWorker(provider, input, host) { assertEquals(WorkResult.success(), it.doWork()) }
            assertEquals(3, reads)
            assertEquals(1, commits)
        }
    }

    @Test
    fun `a failed playback follow up waits for the pause instead of reading again on retry`() = runTest {
        for (provider in Provider.entries) {
            val manager = mock(WorkManager::class.java)
            val scheduler = SyncWorkScheduler(GitHubSyncWorker::class.java, "sync", "periodic", { manager }, { true }, {})
            scheduler.scheduleFollowUp(true, 5_000L, true)
            val input = mockingDetails(manager).invocations.single().getArgument<OneTimeWorkRequest>(2).workSpec.input
            val host = RecordingHost().apply {
                playback = true
                result = Result.failure(IOException("timeout"))
            }
            withWorker(provider, input, host) { assertEquals(WorkResult.retry(), it.doWork()) }
            withWorker(provider, input, host, attempt = 1) { assertEquals(WorkResult.success(), it.doWork()) }
            assertEquals(1, host.calls.count { it == "sync" })
            assertEquals(1, host.calls.count { it == "defer" })
        }
    }

    @Test
    fun `default GitHub worker runs the GitHub backend with the startup origin`() = runBlocking(Dispatchers.IO) {
        withReadyBackends { context, gitHub, webDav ->
            val worker = GitHubSyncWorker(context, workerParameters(startupInput()))

            assertEquals(WorkResult.success(), worker.doWork())
            verify(gitHub).performSync(true)
            verifyNoInteractions(webDav)
        }
    }

    @Test
    fun `default WebDAV worker runs the WebDAV backend with the startup origin`() = runBlocking(Dispatchers.IO) {
        withReadyBackends { context, gitHub, webDav ->
            val worker = WebDavSyncWorker(context, workerParameters(startupInput()))

            assertEquals(WorkResult.success(), worker.doWork())
            verify(webDav).performSync(true)
            verifyNoInteractions(gitHub)
        }
    }

    @Test
    fun `real workers pass startup input to the host and execute during playback while ordinary work defers`() = runBlocking(Dispatchers.IO) {
        for (provider in Provider.entries) {
            val startup = RecordingHost().apply { playback = true }
            withWorker(provider, startupInput(), startup) { worker ->
                assertEquals(WorkResult.success(), worker.doWork())
                assertEquals(listOf("automatic", "configured", "approval", "network", "sync"), startup.calls)
            }
            val ordinary = RecordingHost().apply { playback = true }
            withWorker(provider, Data.EMPTY, ordinary) { worker ->
                assertEquals(WorkResult.success(), worker.doWork())
                assertEquals(listOf("automatic", "configured", "approval", "playback", "defer"), ordinary.calls)
            }
        }
    }

    @Test
    fun `real workers read both manual inputs and bypass automatic settings and playback deferral`() = runBlocking(Dispatchers.IO) {
        for (provider in Provider.entries) {
            for (key in listOf("force_sync", "trigger_by_user_action")) {
                val host = RecordingHost().apply { automatic = false; playback = true }
                withWorker(provider, Data.Builder().putBoolean(key, true).build(), host) { worker ->
                    assertEquals(WorkResult.success(), worker.doWork())
                    assertEquals(listOf("configured", "approval", "network", "sync"), host.calls)
                    assertNull(host.failure)
                }
            }
        }
    }

    @Test
    fun `real startup workers retain the automatic configuration and protocol approval gates`() = runBlocking(Dispatchers.IO) {
        for (provider in Provider.entries) {
            val gates = listOf(
                RecordingHost().apply { automatic = false } to listOf("automatic"),
                RecordingHost().apply { configured = false } to listOf("automatic", "configured"),
                RecordingHost().apply { approved = false } to listOf("automatic", "configured", "approval")
            )
            for ((host, expectedCalls) in gates) {
                withWorker(provider, startupInput(), host) { worker ->
                    assertEquals(WorkResult.success(), worker.doWork())
                    assertEquals(expectedCalls, host.calls)
                    assertNull(host.failure)
                }
            }
        }
    }

    @Test
    fun `real startup ordinary and manual workers return retry offline without synchronizing`() = runBlocking(Dispatchers.IO) {
        val inputs = listOf(startupInput(), Data.EMPTY,
            Data.Builder().putBoolean("trigger_by_user_action", true).build(),
            Data.Builder().putBoolean("force_sync", true).build())
        for (provider in Provider.entries) {
            for (input in inputs) {
                val host = RecordingHost().apply { network = false }
                withWorker(provider, input, host) { worker ->
                    assertEquals(WorkResult.retry(), worker.doWork())
                    assertEquals("network", host.calls.last())
                    assertFalse("sync" in host.calls)
                    assertFalse("defer" in host.calls)
                    assertNull(host.failure)
                }
            }
        }
    }

    @Test
    fun `real workers adapt failure outcomes and retain manual classification for returned and thrown errors`() = runBlocking(Dispatchers.IO) {
        for (provider in Provider.entries) {
            for (manual in listOf(false, true)) {
                val input = if (manual) Data.Builder().putBoolean("trigger_by_user_action", true).build()
                    else startupInput()
                val returnedError = IOException("remote rejected sync")
                val returned = RecordingHost().apply {
                    result = Result.failure(returnedError)
                    failureOutcome = SyncWorkerOutcome.FAILURE
                }
                withWorker(provider, input, returned) { worker ->
                    assertEquals(WorkResult.failure(), worker.doWork())
                    assertEquals(Triple(returnedError, manual, false), returned.failure)
                }
                val thrownError = IOException("remote unavailable")
                val thrown = RecordingHost().apply { synchronizeAction = { throw thrownError } }
                withWorker(provider, input, thrown) { worker ->
                    assertEquals(WorkResult.retry(), worker.doWork())
                    assertEquals(Triple(thrownError, manual, true), thrown.failure)
                }
            }
        }
    }

    @Test
    fun `cancelling real workers during a suspended sync propagates without classifying failure`() = runBlocking(Dispatchers.IO) {
        for (provider in Provider.entries) {
            val started = CompletableDeferred<Unit>()
            val remoteResult = CompletableDeferred<Result<SyncResult>>()
            val host = RecordingHost().apply {
                synchronizeAction = { started.complete(Unit); remoteResult.await() }
            }
            withWorker(provider, startupInput(), host) { worker ->
                val execution = async(start = CoroutineStart.UNDISPATCHED) { worker.doWork() }
                started.await()
                assertFalse(execution.isCompleted)
                execution.cancelAndJoin()
                assertTrue(execution.isCancelled)
                assertTrue(runCatching { execution.await() }.exceptionOrNull() is CancellationException)
                assertEquals(listOf("automatic", "configured", "approval", "network", "sync"), host.calls)
                assertNull(host.failure)
            }
        }
    }

    private fun startupInput(): Data = Data.Builder().putBoolean("trigger_by_app_startup", true).build()

    private fun workerParameters(input: Data, attempt: Int = 0): WorkerParameters =
        mock(WorkerParameters::class.java).also {
            `when`(it.inputData).thenReturn(input)
            `when`(it.runAttemptCount).thenReturn(attempt)
        }

    private suspend fun withReadyBackends(
        action: suspend (Context, GitHubSyncManager, WebDavSyncManager) -> Unit
    ) {
        val context = contextWithValidatedNetwork()
        val gitHub = mock(GitHubSyncManager::class.java)
        val webDav = mock(WebDavSyncManager::class.java)
        val result = Result.success(SyncResult(true, "synced"))
        `when`(gitHub.performSync(true)).thenReturn(result)
        `when`(gitHub.performSync()).thenReturn(result)
        `when`(webDav.performSync(true)).thenReturn(result)
        `when`(webDav.performSync()).thenReturn(result)

        val previousGitHub = GitHubSyncManager.replaceForTest(gitHub)
        val previousWebDav = WebDavSyncManager.replaceForTest(webDav)
        try {
            // 两个测试都从 IO 进入，以便实际 Worker 读取同线程的构造替身
            mockConstruction(SecureTokenStorage::class.java) { storage, _ ->
                `when`(storage.isConfigured()).thenReturn(true)
                `when`(storage.isAutoSyncEnabled()).thenReturn(true)
                `when`(storage.getRepoOwner()).thenReturn("owner")
                `when`(storage.getRepoName()).thenReturn("repo")
            }.use {
                mockConstruction(WebDavStorage::class.java) { storage, _ ->
                    `when`(storage.isConfigured()).thenReturn(true)
                    `when`(storage.isAutoSyncEnabled()).thenReturn(true)
                    `when`(storage.getServerUrl()).thenReturn("https://dav.example.test/")
                    `when`(storage.getBasePath()).thenReturn("sync")
                    `when`(storage.getUsername()).thenReturn("user")
                }.use {
                    mockConstruction(SyncProtocolUpgradeRepository::class.java) { upgrades, _ ->
                        runBlocking { `when`(upgrades.canSyncTarget(anyString())).thenReturn(true) }
                    }.use {
                        action(context, gitHub, webDav)
                    }
                }
            }
        } finally {
            WebDavSyncManager.replaceForTest(previousWebDav)
            GitHubSyncManager.replaceForTest(previousGitHub)
        }
    }

    private fun contextWithValidatedNetwork(): Context {
        val context = mock(Context::class.java)
        val connectivity = mock(ConnectivityManager::class.java)
        val network = mock(Network::class.java)
        val capabilities = mock(NetworkCapabilities::class.java)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(ConnectivityManager::class.java)).thenReturn(connectivity)
        `when`(connectivity.activeNetwork).thenReturn(network)
        `when`(connectivity.getNetworkCapabilities(network)).thenReturn(capabilities)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)).thenReturn(true)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)).thenReturn(true)
        return context
    }

    private suspend fun withWorker(
        provider: Provider,
        input: Data,
        host: RecordingHost,
        attempt: Int = 0,
        action: suspend (CoroutineWorker) -> Unit
    ) {
        val context = mock(Context::class.java)
        val parameters = workerParameters(input, attempt)
        val startup = input.getBoolean("trigger_by_app_startup", false)
        val passedOrigins = mutableListOf<Boolean>()
        val hostFactory: (Context, Boolean) -> SyncWorkerHost = { actualContext, actualStartup ->
            assertEquals(context, actualContext)
            passedOrigins += actualStartup
            host.startup = actualStartup
            host
        }
        val worker = when (provider) {
            Provider.GITHUB -> GitHubSyncWorker(context, parameters, hostFactory)
            Provider.WEBDAV -> WebDavSyncWorker(context, parameters, hostFactory)
        }
        action(worker)
        assertEquals(listOf(startup), passedOrigins)
    }

    private enum class Provider { GITHUB, WEBDAV }

    private class RecordingHost : SyncWorkerHost {
        val calls = mutableListOf<String>()
        var startup = false
        var automatic = true
        var configured = true
        var approved = true
        var playback = false
        var network = true
        var result = Result.success(SyncResult(true, "synced"))
        var synchronizeAction: suspend () -> Result<SyncResult> = { result }
        var onDefer: () -> Unit = {}
        var failureOutcome = SyncWorkerOutcome.RETRY
        var failure: Triple<Throwable?, Boolean, Boolean>? = null
        override fun autoSyncEnabled(): Boolean { calls += "automatic"; return automatic }
        override fun configured(): Boolean { calls += "configured"; return configured }
        override suspend fun protocolUpgradeApproved(): Boolean { calls += "approval"; return approved }
        override fun playbackActive(): Boolean { calls += "playback"; return playback }
        override fun validatedNetwork(): Boolean { calls += "network"; return network }
        override fun deferForPlayback() { calls += "defer"; onDefer() }
        override suspend fun synchronize(): Result<SyncResult> { calls += "sync"; return synchronizeAction() }
        override suspend fun handleFailure(error: Throwable?, manual: Boolean, unexpected: Boolean): SyncWorkerOutcome {
            failure = Triple(error, manual, unexpected)
            return failureOutcome
        }
    }
}
