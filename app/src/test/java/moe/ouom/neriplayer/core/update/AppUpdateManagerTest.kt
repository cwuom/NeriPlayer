package moe.ouom.neriplayer.core.update

import android.content.Intent
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures.installed
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures.local
import moe.ouom.neriplayer.core.update.download.AppUpdatePackageSource
import moe.ouom.neriplayer.core.update.download.AppUpdateProgress
import moe.ouom.neriplayer.core.update.install.AppUpdateInstallStatus
import moe.ouom.neriplayer.core.update.install.AppUpdatePackageInstaller
import moe.ouom.neriplayer.core.update.release.AppUpdateFeedSnapshot
import moe.ouom.neriplayer.core.update.release.GitHubWorkflowRun
import moe.ouom.neriplayer.core.update.route.AppUpdateNetwork
import moe.ouom.neriplayer.data.model.settings.update.AppUpdateChannel
import moe.ouom.neriplayer.network.proxy.GitHubProxyPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateManagerTest {
    private val preferences = MutableStateFlow(AppUpdatePreferences(true, AppUpdateChannel.Release, true))
    private val memory = FakeMemory()
    private val fetched = mutableListOf<AppUpdateChannel>()
    private var feed: suspend () -> AppUpdateFeedSnapshot = { AppUpdateTestFixtures.feed() }
    private var cleanups = 0
    private var ciRun: GitHubWorkflowRun? = null
    // 重试安装要求文件仍在，测试里放一个真实临时文件
    private val apk = File.createTempFile("update", ".apk").apply { deleteOnExit() }
    private val packages = FakePackages()
    private val installer = FakeInstaller()
    private val network = FakeNetwork()
    private val now = 10 * AppUpdatePolicy.AUTOMATIC_CHECK_INTERVAL_MS

    @Test
    fun `manual check publishes the newer release`() = runTest {
        val manager = manager()

        manager.check()
        testScheduler.advanceUntilIdle()

        val state = manager.state.value as AppUpdateState.Available
        assertEquals(AppUpdateTestFixtures.REMOTE_UUID, state.candidate.buildUuid)
        assertEquals(listOf(AppUpdateChannel.Release), fetched)
    }

    @Test
    fun `turning off automatic checks keeps manual checks working`() = runTest {
        preferences.value = preferences.value.copy(enabled = false)
        val manager = manager()

        assertNull(manager.checkForStartupPrompt().candidate)
        assertTrue(fetched.isEmpty())

        manager.check()
        testScheduler.advanceUntilIdle()
        assertTrue(manager.state.value is AppUpdateState.Available)
        assertEquals(listOf(AppUpdateChannel.Release), fetched)
    }

    @Test
    fun `check results cover up to date, incompatible and failures`() = runTest {
        val manager = manager()
        val cases = listOf<Pair<() -> AppUpdateFeedSnapshot, (AppUpdateState) -> Boolean>>(
            { AppUpdateTestFixtures.feed(timestamp = 1L) } to { it is AppUpdateState.UpToDate && it.currentIsNewer },
            { AppUpdateTestFixtures.feed(artifacts = listOf(AppUpdateTestFixtures.artifact("x86"))) } to
                { it is AppUpdateState.NoCompatibleBuild },
            { throw AppUpdateException(AppUpdateError.RateLimited) } to
                { it is AppUpdateState.Failed && it.error == AppUpdateError.RateLimited },
            { throw IOException("offline") } to { it is AppUpdateState.Failed && it.error == AppUpdateError.Network },
            { throw IllegalStateException("bug") } to { it is AppUpdateState.Failed && it.error == AppUpdateError.Unknown }
        )
        cases.forEach { (source, expectation) ->
            feed = { source() }
            manager.check()
            testScheduler.advanceUntilIdle()
            assertTrue(manager.state.value.toString(), expectation(manager.state.value))
        }
    }

    @Test
    fun `startup prompt checks the release channel once per interval and honours skipped builds`() = runTest {
        val manager = manager()

        val first = manager.checkForStartupPrompt().candidate
        assertEquals(AppUpdateTestFixtures.REMOTE_UUID, first?.buildUuid)
        assertEquals(now, memory.lastCheck)

        assertNull(manager.checkForStartupPrompt().candidate)
        assertEquals(1, fetched.size)

        memory.lastCheck = 0L
        manager.skip(checkNotNull(first))
        assertNull(manager.checkForStartupPrompt().candidate)
        assertTrue(manager.state.value is AppUpdateState.Available)
    }

    @Test
    fun `preview channels never prompt at startup`() = runTest {
        preferences.value = preferences.value.copy(channel = AppUpdateChannel.Nightly)

        assertNull(manager().checkForStartupPrompt().candidate)
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun `download hands the verified APK to the installer`() = runTest {
        val manager = availableManager()

        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()

        val installing = manager.state.value as AppUpdateState.Installing
        assertEquals(apk, installing.apk)
        assertEquals(AppUpdateTestFixtures.REMOTE_UUID, installing.candidate.buildUuid)
        assertEquals(listOf(apk), installer.installed)
        assertEquals(listOf(true), packages.preferDelta)
    }

    @Test
    fun `progress is published while downloading and cancel returns to the offer`() = runTest {
        val manager = availableManager()
        packages.gate = CompletableDeferred()

        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        val downloading = manager.state.value as AppUpdateState.Downloading
        assertEquals(50L, downloading.progress.completedBytes)

        manager.cancelDownload()
        testScheduler.advanceUntilIdle()
        assertTrue(manager.state.value is AppUpdateState.Available)
        assertTrue(installer.installed.isEmpty())
    }

    /** 从预览通道换回正式通道以后，没下完的预览版不能再拿出来 */
    @Test
    fun `a download that ends after its result was discarded is not offered again`() = runTest {
        val manager = availableManager()
        packages.gate = CompletableDeferred()
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        manager.discardResult()
        assertTrue("the download goes on", manager.state.value is AppUpdateState.Downloading)

        manager.cancelDownload()
        testScheduler.advanceUntilIdle()
        assertEquals(AppUpdateState.Idle, manager.state.value)
    }

    @Test
    fun `a download whose result is discarded before it begins does not start`() = runTest {
        val manager = availableManager()
        manager.downloadAndInstall()
        manager.discardResult()
        testScheduler.advanceUntilIdle()
        assertEquals(AppUpdateState.Idle, manager.state.value)
        assertTrue(installer.installed.isEmpty())
    }

    @Test
    fun `an install that stops after its result was discarded is not offered again`() = runTest {
        val manager = availableManager()
        packages.gate = CompletableDeferred()
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        manager.discardResult()
        packages.gate!!.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertTrue(manager.state.value is AppUpdateState.Installing)

        manager.onInstallStatus(AppUpdateInstallStatus.Aborted, null, null)
        assertNull((manager.state.value as AppUpdateState.Failed).candidate)
    }

    @Test
    fun `progress arriving after cancel does not revive the download`() = runTest {
        val manager = availableManager()
        packages.gate = CompletableDeferred()
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()

        manager.cancelDownload()
        testScheduler.advanceUntilIdle()
        checkNotNull(packages.lastProgress)(AppUpdateProgress(AppUpdateProgress.Stage.Download, 90, 100, false))

        assertTrue(manager.state.value is AppUpdateState.Available)
    }

    @Test
    fun `failed download keeps the candidate and retry downloads again`() = runTest {
        val manager = availableManager()
        packages.failure = AppUpdateException(AppUpdateError.Verification)

        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        val failed = manager.state.value as AppUpdateState.Failed
        assertEquals(AppUpdateError.Verification, failed.error)
        assertEquals(AppUpdateTestFixtures.REMOTE_UUID, failed.candidate?.buildUuid)

        packages.failure = null
        manager.retryInstall()
        testScheduler.advanceUntilIdle()
        assertEquals(2, packages.calls)
        assertTrue(manager.state.value is AppUpdateState.Installing)
    }

    @Test
    fun `repeated taps start one check and one download`() = runTest {
        val manager = manager()
        manager.check()
        manager.check()
        testScheduler.advanceUntilIdle()
        assertEquals(1, fetched.size)

        packages.gate = CompletableDeferred()
        manager.downloadAndInstall()
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        assertEquals(1, packages.calls)
    }

    @Test
    fun `failed install submission keeps the verified APK for retry`() = runTest {
        val manager = availableManager()
        installer.failure = AppUpdateException(AppUpdateError.Install, "session rejected")

        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        assertEquals(apk, (manager.state.value as AppUpdateState.Failed).apk)

        installer.failure = null
        manager.retryInstall()
        testScheduler.advanceUntilIdle()
        assertEquals(1, packages.calls)
        assertEquals(listOf(apk), installer.installed)
    }

    @Test
    fun `a check that finishes after a channel switch is discarded`() = runTest {
        val manager = manager()
        feed = {
            preferences.value = preferences.value.copy(channel = AppUpdateChannel.Ci)
            AppUpdateTestFixtures.feed()
        }

        manager.check()
        testScheduler.advanceUntilIdle()

        assertEquals(AppUpdateState.Idle, manager.state.value)
    }

    @Test
    fun `discarding the result cancels an in-flight check`() = runTest {
        val manager = manager()
        val gate = CompletableDeferred<Unit>()
        feed = {
            gate.await()
            AppUpdateTestFixtures.feed()
        }
        manager.check()
        testScheduler.advanceUntilIdle()
        assertEquals(AppUpdateState.Checking, manager.state.value)

        manager.discardResult()
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(AppUpdateState.Idle, manager.state.value)
    }

    @Test
    fun `a cancelled check finishing late never overwrites a newer result`() = runTest {
        val manager = manager()
        val gate = CompletableDeferred<Unit>()
        feed = {
            gate.await()
            AppUpdateTestFixtures.feed()
        }
        manager.check()
        testScheduler.advanceUntilIdle()
        manager.discardResult()

        feed = { AppUpdateTestFixtures.feed() }
        manager.check()
        testScheduler.advanceUntilIdle()
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(manager.state.value is AppUpdateState.Available)
    }

    @Test
    fun `startup cleanup leaves an active download alone`() = runTest {
        val manager = availableManager()
        packages.gate = CompletableDeferred()
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()

        manager.checkForStartupPrompt()

        assertEquals(0, cleanups)
        assertTrue(manager.state.value is AppUpdateState.Downloading)
    }

    @Test
    fun `an unpublished package drops the offer so the user checks again`() = assertChecksAgainAfter(AppUpdateError.NoRelease)

    @Test
    fun `release information that makes no sense is fetched again on retry`() = assertChecksAgainAfter(AppUpdateError.InvalidMetadata)

    private fun assertChecksAgainAfter(error: AppUpdateError) = runTest {
        val manager = availableManager()
        packages.failure = AppUpdateException(error, "gone")

        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()

        val failed = manager.state.value as AppUpdateState.Failed
        assertEquals(error, failed.error)
        assertNull(failed.candidate)

        manager.retryFailed()
        testScheduler.advanceUntilIdle()
        assertTrue(manager.state.value is AppUpdateState.Available)
        assertEquals(2, fetched.size)
    }

    @Test
    fun `an offer ends when a new check finds nothing to install`() {
        val candidate = AppUpdateTestFixtures.candidate()
        val ending = listOf(
            AppUpdateState.UpToDate("v", currentIsNewer = false, checkedAt = 0),
            AppUpdateState.NoCompatibleBuild("v"),
            AppUpdateState.AvailableExternally(AppUpdateExternalBuild("v", "c", null, "u", 1))
        )
        val ongoing = listOf(
            AppUpdateState.Idle, AppUpdateState.Checking, AppUpdateState.Available(candidate), AppUpdateState.Failed(AppUpdateError.Network)
        )
        assertTrue(ending.all { it.endsOffer })
        assertTrue(ongoing.none { it.endsOffer })
    }

    @Test
    fun `CI channel reads master runs until the rolling release exists`() = runTest {
        preferences.value = preferences.value.copy(channel = AppUpdateChannel.Ci)
        feed = { throw AppUpdateException(AppUpdateError.NoRelease) }
        ciRun = GitHubWorkflowRun(7, "f".repeat(40), 9, "2030-01-01T00:00:00Z", "2030-01-01T00:00:00Z", "https://github.com/runs/7")
        val manager = manager()

        manager.check()
        testScheduler.advanceUntilIdle()
        assertEquals("https://github.com/runs/7", (manager.state.value as AppUpdateState.AvailableExternally).build.pageUrl)

        ciRun = null
        manager.check()
        testScheduler.advanceUntilIdle()
        assertEquals(AppUpdateError.NoRelease, (manager.state.value as AppUpdateState.Failed).error)
    }

    @Test
    fun `other channels never fall back to CI runs`() = runTest {
        feed = { throw AppUpdateException(AppUpdateError.NoRelease) }
        ciRun = GitHubWorkflowRun(7, "f".repeat(40), 9, "2030-01-01T00:00:00Z", "2030-01-01T00:00:00Z", "https://github.com/runs/7")
        val manager = manager()

        manager.check()
        testScheduler.advanceUntilIdle()

        assertEquals(AppUpdateError.NoRelease, (manager.state.value as AppUpdateState.Failed).error)
    }

    @Test
    fun `installer callbacks drive confirmation, abort and failure`() = runTest {
        val manager = availableManager()
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        val confirmation = Intent()

        manager.onInstallStatus(AppUpdateInstallStatus.PendingUserAction, null, confirmation)
        assertSame(confirmation, manager.pendingConfirmation.value)
        manager.consumeConfirmation(confirmation)
        assertNull(manager.pendingConfirmation.value)

        manager.onInstallStatus(AppUpdateInstallStatus.Aborted, null, null)
        val aborted = manager.state.value as AppUpdateState.Failed
        assertEquals(apk, aborted.apk)

        manager.retryInstall()
        testScheduler.advanceUntilIdle()
        assertEquals(1, packages.calls)
        assertEquals(listOf(apk, apk), installer.installed)
        manager.onInstallStatus(AppUpdateInstallStatus.Failed, "INSTALL_FAILED_UPDATE_INCOMPATIBLE", null)
        assertEquals("INSTALL_FAILED_UPDATE_INCOMPATIBLE", (manager.state.value as AppUpdateState.Failed).detail)

        manager.onInstallStatus(AppUpdateInstallStatus.Success, null, null)
        assertEquals(AppUpdateState.Idle, manager.state.value)
    }

    @Test
    fun `retry after permission rejection does not repeat the aborted session`() = runTest {
        val manager = availableManager()
        val openApk = Intent()
        installer.apkIntent = openApk
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        val confirmation = Intent()
        manager.onInstallStatus(AppUpdateInstallStatus.PendingUserAction, null, confirmation)
        manager.consumeConfirmation(confirmation)
        manager.onInstallStatus(
            AppUpdateInstallStatus.Aborted,
            "INSTALL_FAILED_ABORTED: User rejected permissions",
            null
        )
        assertTrue(manager.state.value is AppUpdateState.Failed)
        assertNull(manager.pendingConfirmation.value)

        manager.retryInstall()
        manager.retryInstall()
        testScheduler.advanceUntilIdle()

        assertEquals(1, packages.calls)
        assertEquals(listOf(apk), installer.installed)
        assertSame(openApk, manager.pendingConfirmation.value)
        assertEquals(AppUpdateConfirmation.Apk, manager.consumeConfirmation(openApk))
        assertNull(manager.consumeConfirmation(openApk))
        manager.onApkInstallerResult(success = false)
        val failed = manager.state.value as AppUpdateState.Failed
        assertEquals(AppUpdateError.InstallAborted, failed.error)
        assertEquals(apk, failed.apk)

        manager.retryInstall()
        testScheduler.advanceUntilIdle()
        assertEquals(AppUpdateConfirmation.Apk, manager.consumeConfirmation(openApk))
        manager.onApkInstallerResult(success = true)
        assertEquals(AppUpdateState.Idle, manager.state.value)
    }

    @Test
    fun `an aborted session cannot launch a queued confirmation after resume`() = runTest {
        val manager = availableManager()
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        val stale = Intent()
        manager.onInstallStatus(AppUpdateInstallStatus.PendingUserAction, null, stale)
        manager.onInstallStatus(AppUpdateInstallStatus.Aborted, null, null)
        assertNull(manager.pendingConfirmation.value)
        assertNull(manager.consumeConfirmation(stale))

        manager.retryInstall()
        testScheduler.advanceUntilIdle()
        // 没有系统 APK 处理程序时仍可使用原安装会话
        assertEquals(listOf(apk, apk), installer.installed)
        manager.onApkInstallerResult(success = false)
        assertTrue(manager.state.value is AppUpdateState.Installing)
    }

    @Test
    fun `a changed APK cannot be handed off or reused after verification fails`() = runTest {
        val manager = availableManager()
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        manager.onInstallStatus(AppUpdateInstallStatus.Aborted, null, null)
        installer.failure = AppUpdateException(AppUpdateError.Verification)

        manager.retryInstall()
        testScheduler.advanceUntilIdle()
        val failed = manager.state.value as AppUpdateState.Failed
        assertEquals(AppUpdateError.Verification, failed.error)
        assertNull(failed.apk)
        assertNull(manager.pendingConfirmation.value)
        installer.failure = null
        manager.retryInstall()
        testScheduler.advanceUntilIdle()
        assertEquals(2, packages.calls)
    }

    @Test
    fun `confirmation that cannot be shown becomes a retryable install failure`() = runTest {
        val manager = availableManager()
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        val confirmation = Intent()
        manager.onInstallStatus(AppUpdateInstallStatus.PendingUserAction, null, confirmation)
        manager.consumeConfirmation(confirmation)

        manager.onConfirmationUnavailable()

        val failed = manager.state.value as AppUpdateState.Failed
        assertEquals(AppUpdateError.Install, failed.error)
        assertEquals(apk, failed.apk)
        manager.retryInstall()
        testScheduler.advanceUntilIdle()
        assertEquals(1, packages.calls)
        assertEquals(listOf(apk, apk), installer.installed)
    }

    @Test
    fun `late confirmation failure does not overwrite a finished install`() = runTest {
        val manager = availableManager()
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        manager.onInstallStatus(AppUpdateInstallStatus.Success, null, null)

        manager.onConfirmationUnavailable()

        assertEquals(AppUpdateState.Idle, manager.state.value)
    }

    @Test
    fun `an automatic check without a connection is repeated at the next launch`() = runTest {
        feed = { throw IOException("no route") }
        network.connected = false
        network.confirmed = false
        memory.lastCheck = 5L
        val manager = manager()

        assertEquals(StartupUpdateCheck(error = AppUpdateError.Offline), manager.checkForStartupPrompt())
        assertEquals(AppUpdateError.Offline, (manager.state.value as AppUpdateState.Failed).error)
        assertEquals(5L, memory.lastCheck)

        // 连着 Wi-Fi 但上不了外网，同样等于没检查；GitHub 明确答复过的不算
        network.connected = true
        assertEquals(StartupUpdateCheck(error = AppUpdateError.Network), manager.checkForStartupPrompt())
        assertEquals(5L, memory.lastCheck)
        feed = { throw AppUpdateException(AppUpdateError.RateLimited) }
        manager.checkForStartupPrompt()
        assertEquals(now, memory.lastCheck)
    }

    @Test
    fun `startup offers the proxy until it has been shown once`() = runTest {
        feed = { throw IOException("reset") }
        val manager = manager()

        // 还没显示应用就退到后台：下次启动不用等满检查间隔，继续提议
        repeat(2) {
            assertTrue(manager.checkForStartupPrompt().offersProxy)
            assertEquals(0L, memory.lastCheck)
        }

        manager.onProxyOfferShown()
        assertEquals(now, memory.lastCheck)
        memory.lastCheck = 0L
        assertFalse(manager.checkForStartupPrompt().offersProxy)
    }

    @Test
    fun `the question after a manual check leaves the automatic interval alone`() = runTest {
        feed = { throw IOException("reset") }
        val manager = manager()
        manager.check()
        testScheduler.advanceUntilIdle()
        assertTrue(manager.claimProxyOffer())

        manager.onProxyOfferShown()
        assertEquals(0L, memory.lastCheck)

        // 启动检查的提示还没显示，就被后来的手动检查代替
        memory.proxyOffered = false
        assertTrue(manager.checkForStartupPrompt().offersProxy)
        manager.check()
        testScheduler.advanceUntilIdle()
        manager.onProxyOfferShown()
        assertEquals(0L, memory.lastCheck)
    }

    @Test
    fun `an earlier failure is not offered as if it came from startup`() = runTest {
        feed = { throw IOException("reset") }
        val manager = manager()
        manager.check()
        testScheduler.advanceUntilIdle()
        assertTrue(manager.state.value.isBlockedFromGitHub)

        preferences.value = preferences.value.copy(enabled = false)
        assertEquals(StartupUpdateCheck(), manager.checkForStartupPrompt())
    }

    @Test
    fun `an interrupted startup check does not use up the interval`() = runTest {
        val blocked = CompletableDeferred<Unit>()
        feed = { blocked.await(); AppUpdateTestFixtures.feed() }
        val manager = manager()
        val startup = launch { manager.checkForStartupPrompt() }
        testScheduler.advanceUntilIdle()
        assertEquals(AppUpdateState.Checking, manager.state.value)

        startup.cancelAndJoin()

        assertEquals(0L, memory.lastCheck)
        assertEquals(AppUpdateState.Idle, manager.state.value)
    }

    @Test
    fun `a startup check overtaken by a manual one keeps out of its result`() = runTest {
        val slow = CompletableDeferred<Unit>()
        feed = { slow.await(); throw IOException("reset") }
        val manager = manager()
        var startup: StartupUpdateCheck? = null
        launch { startup = manager.checkForStartupPrompt() }
        testScheduler.advanceUntilIdle()

        // 用户换到预览通道并手动检查，新的检查先失败
        preferences.value = preferences.value.copy(channel = AppUpdateChannel.Nightly)
        manager.discardResult()
        feed = { throw IOException("reset") }
        manager.check()
        testScheduler.advanceUntilIdle()
        val failed = manager.state.value
        slow.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(failed.isBlockedFromGitHub)
        assertSame(failed, manager.state.value)
        assertEquals(StartupUpdateCheck(), startup)
        assertEquals(0L, memory.lastCheck)
    }

    @Test
    fun `one failure brings up the proxy question in one place only`() = runTest {
        val manager = manager()
        assertFalse(manager.claimProxyOffer())

        feed = { throw IOException("reset") }
        repeat(2) {
            manager.check()
            testScheduler.advanceUntilIdle()
            assertTrue(manager.claimProxyOffer())
            assertFalse(manager.claimProxyOffer())
        }

        feed = { throw AppUpdateException(AppUpdateError.InvalidMetadata) }
        manager.check()
        testScheduler.advanceUntilIdle()
        assertFalse(manager.claimProxyOffer())
    }

    @Test
    fun `startup does not offer the proxy when it is on or would not help`() = runTest {
        val manager = manager()
        feed = { throw AppUpdateException(AppUpdateError.InvalidMetadata) }
        assertFalse(manager.checkForStartupPrompt().offersProxy)

        memory.lastCheck = 0L
        feed = { throw AppUpdateException(AppUpdateError.RateLimited) }
        preferences.value = preferences.value.copy(proxy = GitHubProxyPreference(enabled = true))
        assertFalse(manager.checkForStartupPrompt().offersProxy)

        memory.lastCheck = 0L
        preferences.value = preferences.value.copy(proxy = GitHubProxyPreference())
        assertTrue(manager.checkForStartupPrompt().offersProxy)
    }

    @Test
    fun `turning the proxy on at startup checks again and still honours skipped builds`() = runTest {
        feed = { throw IOException("reset") }
        val manager = manager()
        manager.checkForStartupPrompt()
        assertEquals(AppUpdateError.Network, manager.recheckForStartupPrompt().error)

        // 重查途中退出应用：下次启动还要再查
        feed = { CompletableDeferred<AppUpdateFeedSnapshot>().await() }
        val interrupted = launch { manager.recheckForStartupPrompt() }
        testScheduler.advanceUntilIdle()
        interrupted.cancelAndJoin()
        assertEquals(0L, memory.lastCheck)

        feed = { AppUpdateTestFixtures.feed() }
        assertEquals(AppUpdateTestFixtures.REMOTE_UUID, manager.recheckForStartupPrompt().candidate?.buildUuid)
        assertEquals(now, memory.lastCheck)
        memory.skipped = AppUpdateTestFixtures.REMOTE_UUID
        assertEquals(StartupUpdateCheck(), manager.recheckForStartupPrompt())
    }

    @Test
    fun `turning the proxy off stops what may still be using it`() = runTest {
        val on = preferences.value.copy(proxy = GitHubProxyPreference(enabled = true))
        preferences.value = on
        val manager = availableManager()
        packages.gate = CompletableDeferred()
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        assertTrue(manager.state.value is AppUpdateState.Downloading)

        preferences.value = on.copy(proxy = GitHubProxyPreference(enabled = true, address = "mirror.example"))
        testScheduler.advanceUntilIdle()
        assertTrue(manager.state.value is AppUpdateState.Available)

        // 下载途中换了通道：停下后不能把旧通道的安装包留在新通道名下
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        preferences.value = on.copy(channel = AppUpdateChannel.Nightly, proxy = GitHubProxyPreference())
        testScheduler.advanceUntilIdle()
        assertEquals(AppUpdateState.Idle, manager.state.value)

        preferences.value = on
        feed = { CompletableDeferred<AppUpdateFeedSnapshot>().await() }
        manager.check()
        testScheduler.advanceUntilIdle()
        preferences.value = on.copy(proxy = GitHubProxyPreference())
        testScheduler.advanceUntilIdle()
        assertEquals(AppUpdateState.Idle, manager.state.value)
    }

    @Test
    fun `a download that fails after a channel switch is not offered again`() = runTest {
        val manager = availableManager()
        val gate = CompletableDeferred<Unit>()
        packages.gate = gate
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()

        preferences.value = preferences.value.copy(channel = AppUpdateChannel.Nightly)
        gate.completeExceptionally(AppUpdateException(AppUpdateError.Network))
        testScheduler.advanceUntilIdle()

        val failed = manager.state.value as AppUpdateState.Failed
        assertEquals(AppUpdateError.Network, failed.error)
        assertNull(failed.candidate)
    }

    @Test
    fun `turning the proxy off also stops the check made at startup`() = runTest {
        preferences.value = preferences.value.copy(proxy = GitHubProxyPreference(enabled = true))
        var stopped = false
        feed = { try { awaitCancellation() } finally { stopped = true } }
        val manager = manager()
        val startup = async { manager.checkForStartupPrompt() }
        testScheduler.advanceUntilIdle()

        preferences.value = preferences.value.copy(proxy = GitHubProxyPreference())
        testScheduler.advanceUntilIdle()

        assertTrue(stopped)
        assertEquals(StartupUpdateCheck(), startup.await())
        assertEquals(0L, memory.lastCheck)
    }

    @Test
    fun `a check discarded before its request starts sends nothing`() = runTest {
        var requests = 0
        feed = { requests++; AppUpdateTestFixtures.feed() }
        val manager = manager()
        launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.state.first { it is AppUpdateState.Checking }
            manager.discardResult()
        }

        assertEquals(StartupUpdateCheck(), manager.checkForStartupPrompt())
        assertEquals(0, requests)
    }

    @Test
    fun `a full disk does not lose what the startup check found`() = runTest {
        memory.fullDisk = true
        assertEquals(AppUpdateTestFixtures.REMOTE_UUID, manager().checkForStartupPrompt().candidate?.buildUuid)
    }

    @Test
    fun `turning the proxy on leaves a running check alone`() = runTest {
        val slow = CompletableDeferred<Unit>()
        feed = { slow.await(); AppUpdateTestFixtures.feed() }
        val manager = manager()
        manager.check()
        testScheduler.advanceUntilIdle()

        preferences.value = preferences.value.copy(proxy = GitHubProxyPreference(enabled = true))
        testScheduler.advanceUntilIdle()
        slow.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertTrue(manager.state.value is AppUpdateState.Available)
    }

    @Test
    fun `turning the proxy on repeats the step that failed`() = runTest {
        val manager = manager()
        manager.retryFailed()
        testScheduler.advanceUntilIdle()
        assertTrue(fetched.isEmpty())

        feed = { throw IOException("reset") }
        manager.check()
        testScheduler.advanceUntilIdle()
        assertTrue(manager.state.value.isBlockedFromGitHub)
        feed = { AppUpdateTestFixtures.feed() }
        manager.retryFailed()
        testScheduler.advanceUntilIdle()
        assertTrue(manager.state.value is AppUpdateState.Available)
        assertEquals(2, fetched.size)

        packages.failure = IOException("reset")
        manager.downloadAndInstall()
        testScheduler.advanceUntilIdle()
        assertTrue(manager.state.value.isBlockedFromGitHub)
        packages.failure = null
        manager.retryFailed()
        testScheduler.advanceUntilIdle()
        assertTrue(manager.state.value is AppUpdateState.Installing)
        assertEquals(2, fetched.size)
    }

    private suspend fun TestScope.availableManager(): AppUpdateManager = manager().also {
        it.check()
        testScheduler.advanceUntilIdle()
    }

    // backgroundScope 的任务不会被 advanceUntilIdle 推进，这里用同一调度器上的独立作用域
    private fun TestScope.manager() = AppUpdateManager(
        scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        preferences = preferences,
        memory = memory,
        source = { channel ->
            fetched += channel
            feed()
        },
        ciRuns = { ciRun },
        installedApk = { installed() },
        packages = packages,
        installer = installer,
        localBuild = local,
        network = network,
        clock = { now },
        clearStaleDownloads = { cleanups++ },
        io = StandardTestDispatcher(testScheduler)
    )

    private inner class FakePackages : AppUpdatePackageSource {
        var calls = 0
        var failure: Exception? = null
        var gate: CompletableDeferred<Unit>? = null
        var lastProgress: ((AppUpdateProgress) -> Unit)? = null
        val preferDelta = mutableListOf<Boolean>()

        override suspend fun obtain(
            candidate: AppUpdateCandidate,
            base: File?,
            preferDelta: Boolean,
            onProgress: (AppUpdateProgress) -> Unit
        ): File {
            calls++
            this.preferDelta += preferDelta
            lastProgress = onProgress
            onProgress(AppUpdateProgress(AppUpdateProgress.Stage.Download, 50, 100, false))
            gate?.await()
            failure?.let { throw it }
            return apk
        }
    }

    private class FakeInstaller : AppUpdatePackageInstaller {
        val installed = mutableListOf<File>()
        var failure: Exception? = null
        var apkIntent: Intent? = null

        override suspend fun prepareApkIntent(apk: File, expected: AppUpdateDownload): Intent? {
            failure?.let { throw it }
            return apkIntent
        }

        override suspend fun install(apk: File) {
            failure?.let { throw it }
            installed += apk
        }
    }

    private class FakeNetwork : AppUpdateNetwork {
        var connected = true
        var confirmed = true

        override fun isConnected(): Boolean = connected

        override fun isConfirmed(): Boolean = confirmed
    }

    private class FakeMemory : AppUpdateMemory {
        var proxyOffered = false

        override suspend fun isGitHubProxyOffered(): Boolean = proxyOffered

        override suspend fun setGitHubProxyOffered() {
            proxyOffered = true
        }

        var lastCheck = 0L
        var skipped: String? = null

        override suspend fun lastAutomaticCheckAt(): Long = lastCheck

        var fullDisk = false

        override suspend fun setLastAutomaticCheckAt(timestamp: Long) {
            if (fullDisk) throw IOException("No space left on device")
            lastCheck = timestamp
        }

        override suspend fun skippedBuildUuid(): String? = skipped

        override suspend fun setSkippedBuildUuid(buildUuid: String?) {
            skipped = buildUuid
        }
    }
}
