package moe.ouom.neriplayer.kmp

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncResultMessage
import moe.ouom.neriplayer.data.sync.engine.SyncEngine
import moe.ouom.neriplayer.data.sync.engine.SyncFailure
import moe.ouom.neriplayer.data.sync.engine.SyncProblem
import moe.ouom.neriplayer.engine.youtube.YouTubeLogin
import moe.ouom.neriplayer.kmp.app.CloudSync
import moe.ouom.neriplayer.kmp.app.CoreConfig
import moe.ouom.neriplayer.kmp.app.CredentialVault
import moe.ouom.neriplayer.kmp.app.decodeServers
import moe.ouom.neriplayer.kmp.app.encodeServers
import moe.ouom.neriplayer.kmp.app.LoginArchive
import moe.ouom.neriplayer.kmp.app.RestoredLogins
import moe.ouom.neriplayer.kmp.app.MusicCore
import moe.ouom.neriplayer.kmp.app.SavedTargets
import moe.ouom.neriplayer.kmp.app.SyncConnection
import moe.ouom.neriplayer.kmp.app.SyncPace
import moe.ouom.neriplayer.kmp.app.SyncTarget
import moe.ouom.neriplayer.kmp.app.SyncTrouble
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.subsonic.ServerAccount
import moe.ouom.neriplayer.kmp.youtube.YouTubeAccount
import moe.ouom.neriplayer.kmp.youtube.YouTubeApi

/** 一台装着应用的设备，[open] 相当于冷启动 */
private class Phone(name: String, now: () -> Long = { Clock.System.now().toEpochMilliseconds() }) {
    private val folder = temporaryDatabasePath() + "-files"
    private val config = CoreConfig("$folder/db", "$folder/documents", "$folder/downloads", "$folder/sync", "$folder/cache", name)
    var credentialsAvailable = true

    /** 钥匙串写不进去时不报错，只是内容没变 */
    var refusedSecret: String? = null
    var unreadableSecret: String? = null
    val vault = object : CredentialVault {
        val values = HashMap<String, String>()
        override fun read(name: String): String? = if (credentialsAvailable && name != unreadableSecret) values[name] else null
        override fun write(name: String, value: String?) {
            if (name == refusedSecret) return
            if (value == null) values.remove(name) else values[name] = value
        }
        override fun clear() = values.clear()
    }
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher()), now)
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val library = LibraryStore(context)
    lateinit var sync: CloudSync
        private set

    suspend fun open() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        sync = CloudSync(scope, context, config, vault) {}
        library.ensureFavorites()
        sync.start()
    }

    fun close() = scope.cancel()

    suspend fun automatic(scope: CoroutineScope, onRequest: (Boolean) -> Unit = {}, onApplied: suspend () -> Unit = {}, send: suspend SyncEngine.(SyncTarget) -> Result<SyncResult>): CloudSync {
        val automatic = CloudSync(scope, context, config, vault, syncTarget = { target, isRequested -> onRequest(isRequested); send(target) }, onApplied = onApplied)
        automatic.restoreTargets(SavedTargets(listOf("owner", "repo", "test"), listOf("https://example.test", "sync", "user", "test")))
        return automatic
    }

    /** 等到 [time] 之后的那次自动同步做完 */
    suspend fun awaitSync(time: Long) = withTimeout(60_000) {
        val states = MutableStateFlow(emptyList<SyncConnection>())
        val watching = sync.observe { states.value = it }
        states.first { list -> list.any { !it.isRunning && it.lastSyncedAt > time } }
        watching.cancel()
    }

    fun logins(swapYouTube: suspend (suspend () -> String?) -> Unit = { it() }, onRestored: suspend () -> Unit = {}) = LoginArchive(vault, library, sync, swapYouTube, onRestored)

    suspend fun names() = library.playlists().filterNot { it.isLocalFiles }.map { it.name }.toSet()
}

/** 界面这一刻看到的样子。每次都重新订阅：一直开着的订阅要等测试停下来才轮得到，读到的可能还是上一步的 */
private suspend fun CloudSync.shown(target: SyncTarget): SyncConnection {
    val seen = CompletableDeferred<SyncConnection>()
    val watching = observe { list -> list.find { it.target == target }?.let(seen::complete) }
    return seen.await().also { watching.cancel() }
}

class CloudSyncTest {
    @Test
    fun disablingTheNextTargetDuringAutomaticSyncStillAllowsManualSync() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        lateinit var sync: CloudSync
        sync = phone.automatic(this) { target ->
            calls += target
            if (target == SyncTarget.WEBDAV) sync.setAutomatic(SyncTarget.GITHUB, enabled = false)
            Result.success(SyncResult(true, "ok"))
        }
        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV), calls)
        sync.run(SyncTarget.GITHUB)
        assertEquals(listOf(SyncTarget.WEBDAV, SyncTarget.GITHUB), calls)
        phone.close()
    }

    /** 开关已经关掉，界面上的名单还没来得及跟上，这时轮到它也不能再同步 */
    @Test
    fun aTargetIsNotSyncedByItselfRightAfterItWasSwitchedOff() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        val sync = phone.automatic(this) { target ->
            calls += target
            github.setAutoSyncEnabled(false)
            Result.success(SyncResult(true, "ok"))
        }
        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV), calls)
        phone.close()
    }

    /** 同步到一半关掉了自动同步，后来的改动不能再趁着重试传上去 */
    @Test
    fun switchingOffDuringTheRunStopsTheRetries() = runTest {
        val phone = Phone("手机")
        var calls = 0
        lateinit var sync: CloudSync
        sync = phone.automatic(this) { target ->
            if (target == SyncTarget.GITHUB) return@automatic Result.success(SyncResult(true, "ok"))
            calls++
            if (calls == 2) sync.setAutomatic(target, enabled = false)
            Result.success(SyncResult(true, "", messageKind = SyncResultMessage.LOCAL_CHANGES_PENDING))
        }
        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        assertEquals(2, calls)
        phone.close()
    }

    /** 只在 Wi-Fi 下同步时，同步到一半离开了 Wi-Fi 也一样停下；用户自己点的照常做完 */
    @Test
    fun leavingWifiDuringTheRunStopsTheRetries() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        lateinit var sync: CloudSync
        sync = phone.automatic(this) { target ->
            calls += target
            sync.changePace(SyncPace.PAUSED)
            Result.success(SyncResult(true, "", messageKind = SyncResultMessage.LOCAL_CHANGES_PENDING))
        }
        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        assertEquals(1, calls.size)
        sync.run(SyncTarget.GITHUB)
        assertEquals(3, calls.size)
        phone.close()
    }

    @Test
    fun aTargetSwitchedOffDuringTheRunStillGetsTheEditsLater() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        lateinit var sync: CloudSync
        sync = phone.automatic(this) { target ->
            calls += target
            if (calls.size == 1) sync.setAutomatic(SyncTarget.GITHUB, enabled = false)
            Result.success(SyncResult(true, "ok"))
        }
        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV), calls, "关着的那个不用管，另一个也已经传过了")
        sync.setAutomatic(SyncTarget.GITHUB, enabled = true)
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV, SyncTarget.WEBDAV, SyncTarget.GITHUB), calls)
        sync.syncEdits()
        assertEquals(3, calls.size)
        phone.close()
    }

    @Test
    fun aSyncTheUserStartsCountsForItsTargetOnly() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        val sync = phone.automatic(this) { target ->
            calls += target
            Result.success(SyncResult(true, "ok"))
        }
        phone.library.createPlaylist("待同步")
        sync.run(SyncTarget.WEBDAV)
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV, SyncTarget.WEBDAV, SyncTarget.GITHUB), calls)
        sync.syncEdits()
        assertEquals(3, calls.size)
        phone.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun failedTargetLeavesEditsForBackgroundSync() = runTest {
        val phone = Phone("手机") { testScheduler.currentTime }
        val calls = mutableListOf<SyncTarget>()
        val sync = phone.automatic(backgroundScope) { target ->
            calls += target
            if (calls.size == 1) Result.failure(IllegalStateException("offline")) else Result.success(SyncResult(true, "ok"))
        }
        sync.start()
        runCurrent()
        phone.library.createPlaylist("离线")
        sync.syncEdits()
        val both = listOf(SyncTarget.WEBDAV, SyncTarget.GITHUB)
        assertEquals(both, calls)
        advanceTimeBy(31_000)
        assertEquals(both, calls, "启动检查和改动防抖都不能额外重试")
        sync.syncEdits()
        assertEquals(both + both, calls)
        sync.syncEdits()
        assertEquals(4, calls.size)
        phone.close()
    }

    /** 只让用 Wi-Fi 时，在移动网络上自己不去同步，自己点的照样同步，回到 Wi-Fi 马上补上 */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun automaticSyncWaitsForWifiWhenAskedTo() = runTest {
        val phone = Phone("手机") { testScheduler.currentTime + 3_600_000L }
        val calls = mutableListOf<SyncTarget>()
        val sync = phone.automatic(backgroundScope) { target -> calls += target; Result.success(SyncResult(true, "ok")) }
        sync.changePace(SyncPace.PAUSED)
        sync.start()
        runCurrent()
        phone.library.createPlaylist("路上改的")
        advanceTimeBy(60_000)
        sync.syncHistory()
        sync.syncIfStale()
        sync.syncEdits()
        runCurrent()
        assertEquals(emptyList(), calls)
        sync.run(SyncTarget.GITHUB)
        assertEquals(listOf(SyncTarget.GITHUB), calls)
        sync.changePace(SyncPace.FULL)
        testScheduler.advanceUntilIdle()
        sync.syncEdits()
        assertEquals(1, calls.count { it == SyncTarget.WEBDAV }, "攒下的改动只补一次")
        phone.close()
    }

    /** 低电量模式里一首接一首地听、慢慢改歌单都不去同步，切到后台和回来时才同步 */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun savingPowerOnlySyncsWhenLeavingAndComingBack() = runTest {
        val phone = Phone("手机") { testScheduler.currentTime + 3_600_000L }
        val calls = mutableListOf<SyncTarget>()
        val sync = phone.automatic(backgroundScope) { target -> calls += target; Result.success(SyncResult(true, "ok")) }
        val both = listOf(SyncTarget.WEBDAV, SyncTarget.GITHUB)
        // 自己点的排在前面的后面，等它做完就知道之前都同步过什么
        suspend fun callsSoFar(): List<SyncTarget> {
            runCurrent()
            sync.run(SyncTarget.GITHUB)
            return calls.dropLast(1).also { calls.clear() }
        }
        sync.changePace(SyncPace.SPARING)
        sync.start()
        advanceTimeBy(20_000)
        assertEquals(both, callsSoFar(), "打开应用时")
        phone.library.createPlaylist("听歌时改的")
        runCurrent()
        advanceTimeBy(60_000)
        assertEquals(emptyList(), callsSoFar(), "改动停下来以后")
        advanceTimeBy(11 * 60_000L)
        sync.syncHistory()
        assertEquals(emptyList(), callsSoFar(), "又听了一首")
        sync.syncEdits()
        assertEquals(both, callsSoFar(), "切到后台")
        advanceTimeBy(11 * 60_000L)
        sync.syncIfStale()
        assertEquals(both, callsSoFar(), "回到应用")
        sync.syncHistory()
        assertEquals(emptyList(), callsSoFar(), "只听歌，没有改动")
        sync.syncEdits()
        assertEquals(both, callsSoFar(), "听过的歌切到后台时也要传")
        sync.syncEdits()
        assertEquals(emptyList(), callsSoFar(), "传过就不再传")
        sync.syncHistory()
        sync.changePace(SyncPace.FULL)
        assertEquals(both, callsSoFar(), "关掉低电量模式以后补上")
        phone.close()
    }

    /** 少同步的这一阵只听过歌，切到后台时没传成，恢复以后要补上，不能当成传过了 */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun playsThatFailedToUploadAreStillOwed() = runTest {
        val phone = Phone("手机") { testScheduler.currentTime + 3_600_000L }
        val calls = mutableListOf<SyncTarget>()
        var isOnline = true
        val sync = phone.automatic(backgroundScope) { target ->
            calls += target
            if (isOnline || target == SyncTarget.GITHUB) Result.success(SyncResult(true, "ok")) else Result.failure(SyncFailure(SyncProblem.OFFLINE, "offline"))
        }
        val both = listOf(SyncTarget.WEBDAV, SyncTarget.GITHUB)
        sync.changePace(SyncPace.SPARING)
        // 先建好再启动。启动以后再建，等数据库的工夫启动那次同步就已经跑过了
        phone.library.createPlaylist("先传一次")
        sync.start()
        sync.syncEdits()
        assertEquals(both, calls)
        isOnline = false
        sync.syncHistory()
        sync.syncEdits()
        assertEquals(both + both, calls)
        isOnline = true
        sync.changePace(SyncPace.FULL)
        runCurrent()
        // 恢复时已经开始补了。自己点的排在它后面，等到它就知道前面的整轮都做完了
        sync.run(SyncTarget.GITHUB)
        assertEquals(both + both + both + SyncTarget.GITHUB, calls)
        sync.syncEdits()
        assertEquals(7, calls.size, "都传到了，不再传")
        phone.close()
    }

    /** 服务器说账号不对以后，自动同步不能每听一首就拿它再试一次；锁屏时读不到密码的不算 */
    @Test
    fun aRejectedAccountIsNotTriedAgainByItself() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        var problem: SyncProblem? = SyncProblem.NOT_CONFIGURED
        val sync = phone.automatic(this) { target ->
            calls += target
            problem?.takeIf { target == SyncTarget.WEBDAV }?.let { Result.failure(SyncFailure(it, "no")) } ?: Result.success(SyncResult(true, "ok"))
        }
        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        val afterLock = calls.size
        problem = SyncProblem.SIGN_IN_FAILED
        sync.syncEdits()
        assertTrue(calls.drop(afterLock).contains(SyncTarget.WEBDAV), "锁屏时读不到密码的，下次还要试")
        val rejected = calls.size
        phone.library.createPlaylist("又改了")
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.GITHUB), calls.drop(rejected))
        sync.run(SyncTarget.WEBDAV)
        assertEquals(SyncTarget.WEBDAV, calls.last(), "用户自己点的照样去试")
        problem = SyncProblem.OFFLINE
        sync.run(SyncTarget.WEBDAV)
        val offline = calls.size
        sync.syncEdits()
        assertFalse(calls.drop(offline).contains(SyncTarget.WEBDAV), "断网说明不了账号好了没有")
        problem = null
        sync.run(SyncTarget.WEBDAV)
        val usable = calls.size
        phone.library.createPlaylist("还在改")
        sync.syncEdits()
        assertTrue(calls.drop(usable).contains(SyncTarget.WEBDAV), "账号又能用了就恢复自动同步")
        phone.close()
    }

    /** GitHub 的令牌失效时，和安卓共用的那部分会把自动同步关掉。不是用户关的就不能一直关着 */
    @Test
    fun anExpiredTokenDoesNotTurnAutomaticSyncOffForGood() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        var isExpired = true
        val sync = phone.automatic(this) { target ->
            calls += target
            if (target == SyncTarget.WEBDAV || !isExpired) return@automatic Result.success(SyncResult(true, "ok"))
            github.setAutoSyncEnabled(false)
            Result.failure(SyncFailure(SyncProblem.SIGN_IN_FAILED, "expired"))
        }

        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        sync.refresh()
        assertTrue(sync.shown(SyncTarget.GITHUB).isAutomatic, "开关是用户的，不能自己跳到关")
        phone.library.createPlaylist("又改了")
        val rejected = calls.size
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV), calls.drop(rejected), "失效的这一阵不自己去试")

        isExpired = false
        sync.run(SyncTarget.GITHUB)
        phone.library.createPlaylist("再改")
        val usable = calls.size
        sync.syncEdits()
        assertTrue(calls.drop(usable).contains(SyncTarget.GITHUB), "手动同步成功以后接着自动同步")

        isExpired = true
        sync.setAutomatic(SyncTarget.GITHUB, enabled = false)
        sync.run(SyncTarget.GITHUB)
        sync.refresh()
        assertFalse(sync.shown(SyncTarget.GITHUB).isAutomatic, "用户自己关掉的不能打开")
        phone.close()
    }

    /** 同步还没结束时用户动了开关。收尾时换回去的是用户刚点的，不是开始时的 */
    @Test
    fun theSwitchStaysAsTheUserLeftItDuringARun() = runTest {
        val phone = Phone("手机")
        for (isOn in listOf(false, true)) {
            lateinit var sync: CloudSync
            sync = phone.automatic(this) {
                sync.setAutomatic(SyncTarget.GITHUB, isOn)
                github.setAutoSyncEnabled(false)
                Result.failure(SyncFailure(SyncProblem.SIGN_IN_FAILED, "expired"))
            }
            sync.setAutomatic(SyncTarget.GITHUB, !isOn)
            sync.run(SyncTarget.GITHUB)
            assertEquals(isOn, sync.shown(SyncTarget.GITHUB).isAutomatic)
        }
        phone.close()
    }

    /** 自己关掉的，断开再连上也不能悄悄打开；没关过的一直开着，登录失效过也一样 */
    @Test
    fun disconnectingDoesNotTouchTheSwitch() = runTest {
        val phone = Phone("手机")
        val sync = phone.automatic(this) {
            github.setAutoSyncEnabled(false)
            Result.failure(SyncFailure(SyncProblem.SIGN_IN_FAILED, "expired"))
        }
        sync.run(SyncTarget.GITHUB)
        for (isOn in listOf(true, false)) {
            if (!isOn) sync.setAutomatic(SyncTarget.GITHUB, false)
            sync.disconnect(SyncTarget.GITHUB)
            sync.restoreTargets(SavedTargets(github = listOf("owner", "repo", "new")))
            assertEquals(isOn, sync.shown(SyncTarget.GITHUB).isAutomatic)
        }
        phone.close()
    }

    /** 自己点的同步，两边一直没对上：不能只显示“上次同步：刚刚” */
    @Test
    fun aRequestedSyncThatNeverCatchesUpSaysSo() = runTest {
        val phone = Phone("手机")
        val sync = phone.automatic(this) { Result.success(SyncResult(true, "pending", messageKind = SyncResultMessage.LOCAL_CHANGES_PENDING)) }
        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        assertNull(sync.shown(SyncTarget.GITHUB).trouble, "自动的下一次会接着做，不用打扰")
        sync.run(SyncTarget.GITHUB)
        assertEquals(SyncTrouble.STILL_CHANGING, sync.shown(SyncTarget.GITHUB).trouble)
        phone.close()
    }

    /** 登录失效以后断开，再从备份里恢复一个能用的，不用重启应用也要接着自动同步。没有断开的不会被换掉，也就不用再试 */
    @Test
    fun aRestoredConnectionIsTriedAgain() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        var isExpired = true
        val sync = phone.automatic(this) { target ->
            calls += target
            if (target == SyncTarget.GITHUB && isExpired) Result.failure(SyncFailure(SyncProblem.SIGN_IN_FAILED, "expired")) else Result.success(SyncResult(true, "ok"))
        }
        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        isExpired = false
        for ((name, isDisconnected) in listOf("没断开" to false, "断开过" to true)) {
            if (isDisconnected) sync.disconnect(SyncTarget.GITHUB)
            sync.restoreTargets(SavedTargets(github = listOf("owner", "repo", "new")))
            calls.clear()
            phone.library.createPlaylist(name)
            sync.syncEdits()
            assertEquals(isDisconnected, SyncTarget.GITHUB in calls, name)
        }
        phone.close()
    }

    /** 自己点的同步要一直做到两边一样，自动的那种可以留到下一次 */
    @Test
    fun onlySyncsTheUserAskedForAreMarkedAsRequested() = runTest {
        val phone = Phone("手机")
        val requested = mutableListOf<Boolean>()
        val sync = phone.automatic(this, onRequest = { requested += it }) { Result.success(SyncResult(true, "ok")) }
        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        sync.run(SyncTarget.WEBDAV)
        assertEquals(listOf(false, false, true), requested)
        phone.close()
    }

    @Test
    fun onlyEditsPresentAtTheStartAreAcknowledged() = runTest {
        val phone = Phone("手机")
        var calls = 0
        val sync = phone.automatic(this) {
            if (++calls == 1) phone.library.createPlaylist("传输期间")
            Result.success(SyncResult(true, "ok"))
        }
        phone.library.createPlaylist("传输之前")
        sync.syncEdits()
        sync.syncEdits()
        assertEquals(4, calls)
        sync.syncEdits()
        assertEquals(4, calls)
        phone.close()
    }

    @Test
    fun cancellationAndDeferredResultsKeepTheSameEditsPending() = runTest {
        val phone = Phone("手机")
        var calls = 0
        val sync = phone.automatic(this) {
            when (++calls) {
                1 -> throw CancellationException("cancelled")
                in 2..4 -> Result.success(SyncResult(true, "pending", messageKind = SyncResultMessage.LOCAL_CHANGES_PENDING))
                else -> Result.success(SyncResult(true, "ok"))
            }
        }
        phone.library.createPlaylist("待上传")
        assertFailsWith<CancellationException> { sync.syncEdits() }
        sync.syncEdits()
        assertEquals(5, calls)
        sync.syncEdits()
        assertEquals(7, calls)
        sync.syncEdits()
        assertEquals(7, calls)
        phone.close()
    }

    /** 云端收下了、本机没写回来，补做时又断了网：不能当成已经好了 */
    @Test
    fun aRequestedSyncThatStaysUnfinishedSaysWhy() = runTest {
        val phone = Phone("手机")
        var calls = 0
        val sync = phone.automatic(this) {
            if (++calls == 1) Result.success(SyncResult(true, "pending", messageKind = SyncResultMessage.LOCAL_CHANGES_PENDING))
            else Result.failure(SyncFailure(SyncProblem.OFFLINE, "offline"))
        }
        val states = MutableStateFlow(emptyList<SyncConnection>())
        val watching = sync.observe { states.value = it }
        sync.run(SyncTarget.GITHUB)
        val state = states.first { list -> list.any { it.trouble != null } }.first { it.trouble != null }
        assertEquals(listOf<Any?>(2, SyncTarget.GITHUB, SyncTrouble.OFFLINE, false), listOf(calls, state.target, state.trouble, state.isRunning))
        watching.cancel()
        phone.close()
    }

    /** 一个进程里同时只能有一次同步，两台设备要轮着来 */
    @Test
    fun changesTravelWithoutAnybodyPressingSync() = runBlocking {
        val address = optionalService("NERI_WEBDAV_URL") ?: return@runBlocking
        val folder = "auto-${temporaryDatabasePath().hashCode().toUInt()}"
        val phone = Phone("手机")
        val tablet = Phone("平板")
        for (device in listOf(phone, tablet)) {
            device.open()
            assertNull(device.sync.connectWebDav(address, folder, "neri", "neri-test"))
            device.awaitSync(0)
            if (device === phone) device.close()
        }
        tablet.library.createPlaylist("平板上建的")
        tablet.credentialsAvailable = false
        tablet.sync.syncEdits()
        tablet.credentialsAvailable = true
        tablet.sync.syncEdits()
        tablet.close()

        val opened = Clock.System.now().toEpochMilliseconds()
        phone.open()
        phone.awaitSync(opened)
        phone.close()
        assertEquals(setOf("我喜欢的音乐", "平板上建的"), phone.names())
    }

    /** 自动同步的开关跟着文件里的来；以前导出的没有记，就保持现状 */
    @Test
    fun theAutomaticSwitchComesWithTheConnection() = runBlocking {
        val github = listOf("someone", "neri-sync", "token")
        val phone = Phone("新手机")
        phone.open()
        phone.sync.setAutomatic(SyncTarget.GITHUB, false)
        phone.sync.restoreTargets(SavedTargets(github = github))
        assertEquals(listOf("GITHUB"), phone.sync.savedTargets().manual)
        phone.sync.disconnect(SyncTarget.GITHUB)
        phone.sync.setAutomatic(SyncTarget.GITHUB, false)
        phone.sync.restoreTargets(SavedTargets(github = github, manual = emptyList()))
        assertEquals(emptyList<String>(), phone.sync.savedTargets().manual)
        phone.close()
    }

    @Test
    fun loginsMoveToANewDeviceAndLeaveTheRestAlone() = runBlocking {
        val old = Phone("旧手机")
        val new = Phone("新手机")
        old.open()
        new.open()
        old.vault.write(MusicCore.KEY_NETEASE, "{\"MUSIC_U\":\"old\"}")
        old.library.setValue("account_${MusicCore.KEY_NETEASE}", "旧昵称")
        old.sync.restoreTargets(SavedTargets(github = listOf("someone", "neri-sync", "token")))
        new.vault.write(MusicCore.KEY_BILI, "{\"SESSDATA\":\"new\"}")
        new.sync.restoreTargets(SavedTargets(github = listOf("other", "other-sync", "kept")))

        old.vault.write(MusicCore.KEY_SERVERS, encodeServers(listOf(server("a", "从文件来"))))
        new.vault.write(MusicCore.KEY_SERVERS, encodeServers(listOf(server("a", "旧的"), server("b", "后来加的"))))

        old.sync.setAutomatic(SyncTarget.GITHUB, false)
        old.sync.restoreTargets(SavedTargets(webDav = listOf("https://example.test", "sync", "user", "secret"), manual = listOf("WEBDAV")))
        val before = new.logins().export()
        var restored = 0
        val imported = old.logins().export()
        assertEquals(RestoredLogins(setOf(MusicCore.KEY_NETEASE), setOf("a"), setOf("WEBDAV")), new.logins { restored++ }.restore(imported), "本来就连着的不是文件里的")
        assertEquals(listOf("WEBDAV"), new.sync.savedTargets().manual, "新连上的照原来的开关，已经连着的不动")

        assertEquals("{\"MUSIC_U\":\"old\"}", new.vault.read(MusicCore.KEY_NETEASE))
        assertEquals("旧昵称", new.library.value("account_${MusicCore.KEY_NETEASE}"))
        assertEquals("{\"SESSDATA\":\"new\"}", new.vault.read(MusicCore.KEY_BILI), "文件里没有的账号不能动")
        assertEquals(listOf("other", "other-sync", "kept"), new.sync.savedTargets().github, "已经连着的同步不能换掉")
        assertEquals(
            mapOf("a" to "从文件来", "b" to "后来加的"),
            decodeServers(new.vault.read(MusicCore.KEY_SERVERS)).associate { it.id to it.password }, "导出之后才加的服务器要留着"
        )
        assertEquals(1, restored)
        assertEquals(ErrorKind.BAD_RESPONSE, assertFailsWith<NeriException> { new.logins().restore("not json") }.kind)

        // 撤销以后和导入之前一模一样
        new.logins().rewind(before, imported)
        assertEquals(before, new.logins().export())
        assertNull(new.vault.read(MusicCore.KEY_NETEASE))
        assertEquals("旧的", decodeServers(new.vault.read(MusicCore.KEY_SERVERS)).first { it.id == "a" }.password)
        assertTrue(new.sync.savedTargets().webDav.isEmpty())

        // 导入以后才登录的账号、才添加的服务器，撤销时不能跟着没了
        new.logins().restore(imported)
        new.vault.write(MusicCore.KEY_BILI, "{\"SESSDATA\":\"later\"}")
        new.vault.write(MusicCore.KEY_SERVERS, encodeServers(decodeServers(new.vault.read(MusicCore.KEY_SERVERS)).filter { it.id != "b" } + server("c", "刚加的")))
        new.logins().rewind(before, imported)
        assertEquals("{\"SESSDATA\":\"later\"}", new.vault.read(MusicCore.KEY_BILI))
        assertEquals(listOf("a" to "旧的", "c" to "刚加的"), decodeServers(new.vault.read(MusicCore.KEY_SERVERS)).map { it.id to it.password }, "导入之后删掉的不能又回来")
        old.close()
        new.close()
    }

    private fun server(id: String, password: String) = ServerAccount(id, id, "https://$id.example.com", "neri", password)

    private suspend fun Phone.signIn(key: String, secret: String, user: String) {
        vault.write(key, secret)
        library.setValue("account_$key", "{\"userId\":\"$user\",\"name\":\"听众 $user\"}")
    }

    /** 另一台设备上登了三个平台、加了两台服务器、连着 GitHub，导出的一份 */
    private suspend fun fullBackup(): String {
        val phone = Phone("旧手机")
        phone.open()
        listOf(MusicCore.KEY_NETEASE, MusicCore.KEY_BILI, MusicCore.KEY_YOUTUBE).forEach { phone.signIn(it, "文件里的", "1") }
        phone.vault.write(MusicCore.KEY_SERVERS, encodeServers(listOf(server("a", "文件里的"), server("b", "文件里的"))))
        phone.sync.restoreTargets(SavedTargets(github = listOf("someone", "neri-sync", "token"), manual = listOf("GITHUB")))
        return phone.logins().export().also { phone.close() }
    }

    /** 导入以后又换过的登录、服务器和同步，撤销时要留着。自己续期换了内容的不算换过 */
    @Test
    fun whatWasChangedAfterAnImportSurvivesItsUndo() = runBlocking {
        val imported = fullBackup()
        val phone = Phone("新手机")
        phone.open()
        phone.signIn(MusicCore.KEY_YOUTUBE, "原来的", "7")
        val before = phone.logins().export()
        phone.logins().restore(imported)
        phone.signIn(MusicCore.KEY_NETEASE, "后来登的", "2")
        phone.vault.write(MusicCore.KEY_BILI, null)
        phone.vault.write(MusicCore.KEY_YOUTUBE, "续过期的")
        phone.vault.write(MusicCore.KEY_SERVERS, encodeServers(listOf(server("a", "改过的"), server("b", "文件里的"))))
        phone.sync.disconnect(SyncTarget.GITHUB)
        val later = listOf("me", "later", "mine")
        phone.sync.restoreTargets(SavedTargets(github = later))
        phone.logins().rewind(before, imported)
        assertEquals("后来登的", phone.vault.read(MusicCore.KEY_NETEASE))
        assertTrue("听众 2" in phone.library.value("account_${MusicCore.KEY_NETEASE}").orEmpty())
        assertNull(phone.vault.read(MusicCore.KEY_BILI))
        assertEquals("原来的", phone.vault.read(MusicCore.KEY_YOUTUBE))
        assertTrue("听众 7" in phone.library.value("account_${MusicCore.KEY_YOUTUBE}").orEmpty())
        assertEquals(listOf("a" to "改过的"), decodeServers(phone.vault.read(MusicCore.KEY_SERVERS)).map { it.id to it.password })
        assertEquals(later, phone.sync.savedTargets().github)
        phone.close()
    }

    /** 换手机以后只剩地址、等着重新登录的，导入又撤销以后地址还在 */
    @Test
    fun anAddressWithoutItsLoginComesBackWhenAnImportIsUndone() = runBlocking {
        val imported = fullBackup()
        val phone = Phone("新手机")
        phone.open()
        phone.sync.restoreTargets(SavedTargets(github = listOf("me", "mine", "lost"), webDav = listOf("https://example.test", "sync", "user", "lost")))
        phone.vault.write("sync_github_token", null)
        phone.vault.write("sync_webdav_password", null)
        phone.sync.refresh()
        assertEquals(listOf(false, false), phone.sync.currentConnections.map { it.hasLogin })
        val before = phone.logins().export()
        assertEquals(mapOf("GITHUB" to listOf("me", "mine"), "WEBDAV" to listOf("https://example.test", "sync", "user")), phone.sync.savedTargets().addresses)
        assertTrue(phone.sync.savedTargets().github.isEmpty() && phone.sync.savedTargets().webDav.isEmpty())
        phone.logins().restore(imported)
        assertEquals("neri-sync", phone.sync.savedTargets().github[1])
        assertEquals(mapOf("WEBDAV" to false, "GITHUB" to true), phone.sync.currentConnections.associate { it.target.name to it.hasLogin }, "文件里只有 GitHub 的")
        assertEquals(listOf("GITHUB"), phone.sync.savedTargets().manual)
        phone.logins().rewind(before, imported)
        assertEquals(before, phone.logins().export())
        // 登录那一步没成，已经换好的同步也要换回来
        phone.refusedSecret = MusicCore.KEY_NETEASE
        assertFailsWith<NeriException> { phone.logins().restore(imported) }
        phone.logins().rewind(before, imported)
        assertEquals(before, phone.logins().export())
        phone.close()
    }

    /** 密码没存进钥匙串，地址和开关就都不能换 */
    @Test
    fun aTargetWhoseLoginCannotBeSavedIsNotConnected() = runBlocking {
        val phone = Phone("新手机")
        phone.open()
        phone.sync.restoreTargets(SavedTargets(webDav = listOf("https://example.test", "sync", "user", "lost")))
        phone.vault.write("sync_webdav_password", null)
        val before = phone.logins().export()
        phone.refusedSecret = "sync_webdav_password"
        val wanted = SavedTargets(webDav = listOf("https://other.test", "sync", "user", "secret"), manual = listOf("WEBDAV"))
        assertEquals(ErrorKind.STORAGE, assertFailsWith<NeriException> { phone.sync.restoreTargets(wanted) }.kind)
        assertEquals(before, phone.logins().export())
        phone.close()
    }

    /** 上一版导出的登录信息照样能恢复，那时存的 YouTube 登录也认得，不用重新登录 */
    @Test
    fun loginsSavedByTheLastReleaseStillWork() = runBlocking {
        val cookies = listOf("SID", "SAPISID", "APISID", "__Secure-1PSID", "__Secure-3PSID", "LOGIN_INFO").joinToString(",") { "\"$it\":\"old\"" }
        val youtube = "{\"auth\":{\"cookies\":{$cookies},\"xGoogAuthUser\":\"0\",\"origin\":\"https://music.youtube.com\",\"userAgent\":\"Mozilla/5.0\",\"savedAt\":1}," +
            "\"visitor\":\"v\",\"session\":\"\"}"
        fun quoted(text: String) = "\"${text.replace("\"", "\\\"")}\""
        val saved = "{\"secrets\":{\"netease_cookies\":${quoted("{\"MUSIC_U\":\"old\"}")},\"youtube_login\":${quoted(youtube)}}," +
            "\"profiles\":{\"netease_cookies\":\"旧昵称\"},\"sync\":{\"github\":[\"neri\",\"backup\",\"token\"]}}"
        val phone = Phone("新手机")
        phone.open()
        val http = object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResponse = error("恢复登录不用联网")
        }
        val account = YouTubeAccount(http, YouTubeApi(http), { 1_000_000L }) { phone.vault.write(MusicCore.KEY_YOUTUBE, it) }
        phone.logins(account::restore) { account.restore { phone.vault.read(MusicCore.KEY_YOUTUBE) } }.restore(saved)
        assertEquals("{\"MUSIC_U\":\"old\"}", phone.vault.read(MusicCore.KEY_NETEASE))
        assertEquals("旧昵称", phone.library.value("account_netease_cookies"))
        assertEquals(youtube, phone.vault.read(MusicCore.KEY_YOUTUBE))
        val login = YouTubeLogin.read(youtube)
        assertTrue(login?.hasAccount == true)
        assertEquals(login?.identity, account.identity)
        assertEquals(listOf("neri", "backup", "token"), phone.sync.savedTargets().github)
        phone.close()
    }

    private fun youtube(who: String) = YouTubeLogin(
        listOf("SID", "SAPISID", "APISID", "__Secure-1PSID", "__Secure-3PSID", "LOGIN_INFO").associateWith { who }, "0", "Mozilla/5.0", 1
    ).save()

    private suspend fun youtubeBackup(): String {
        val old = Phone("旧手机")
        old.open()
        old.signIn(MusicCore.KEY_YOUTUBE, youtube("file"), "2")
        return old.logins().export().also { old.close() }
    }

    /** 续期问出去以后先不回答，等放行 */
    private class SlowRenewal(phone: Phone) {
        private var asked = CompletableDeferred<Unit>()
        private var answer = CompletableDeferred<Unit>()
        private var now = 1_000_000L
        private val http = object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResponse {
                asked.complete(Unit)
                answer.await()
                return HttpResponse(200, emptyMap(), mapOf("SIDCC" to "renewed"), "[]".encodeToByteArray())
            }
        }
        val account = YouTubeAccount(http, YouTubeApi(http), { now }) { phone.vault.write(MusicCore.KEY_YOUTUBE, it) }

        /** 续期还没有回答时依次做 [changes]，都排上队以后才回答 */
        suspend fun during(vararg changes: suspend () -> Unit) = coroutineScope {
            now += 60_000
            asked = CompletableDeferred()
            answer = CompletableDeferred()
            launch(Dispatchers.Default) { account.pass(renew = true) }
            asked.await()
            for (change in changes) {
                launch(Dispatchers.Default) { change() }
                delay(300)
            }
            answer.complete(Unit)
        }
    }

    /** 旧账号正在续期时换了登录，续期的回答晚到，不能把旧的又写回钥匙串 */
    @Test
    fun aRenewalUnderWayDoesNotBringTheOldLoginBack() = runBlocking {
        val imported = youtubeBackup()
        val phone = Phone("新手机")
        phone.open()
        phone.signIn(MusicCore.KEY_YOUTUBE, youtube("mine"), "1")
        val renewal = SlowRenewal(phone)
        val account = renewal.account
        val logins = phone.logins(account::restore) { account.restore { phone.vault.read(MusicCore.KEY_YOUTUBE) } }
        account.restore { phone.vault.read(MusicCore.KEY_YOUTUBE) }
        val before = logins.export()
        for ((who, change) in listOf<Pair<String, suspend () -> Unit>>("file" to { logins.restore(imported) }, "mine" to { logins.rewind(before, imported) })) {
            withTimeout(10_000) { renewal.during(change) }
            assertEquals(youtube(who), phone.vault.read(MusicCore.KEY_YOUTUBE), who)
            assertEquals(YouTubeLogin.read(youtube(who))?.identity, account.identity, who)
        }
        phone.close()
    }

    /** 撤销导入在排队时先退出了登录，轮到它时不能又登录回去 */
    @Test
    fun undoingAnImportDoesNotSignInAgainAfterSigningOut() = runBlocking {
        val imported = youtubeBackup()
        val phone = Phone("新手机")
        phone.open()
        phone.signIn(MusicCore.KEY_YOUTUBE, youtube("mine"), "1")
        val renewal = SlowRenewal(phone)
        val account = renewal.account
        val logins = phone.logins(account::restore)
        val before = logins.export()
        logins.restore(imported)
        withTimeout(10_000) { renewal.during({ account.signOut() }, { logins.rewind(before, imported) }) }
        assertNull(phone.vault.read(MusicCore.KEY_YOUTUBE))
        assertNull(account.identity)
        phone.close()
    }

    /** 有一项换不回来时要说出来，别的照样换回来 */
    @Test
    fun oneLoginThatCannotBeUndoneDoesNotKeepTheRest() = runBlocking {
        val imported = fullBackup()
        val phone = Phone("新手机")
        phone.open()
        val before = phone.logins().export()
        phone.logins().restore(imported)
        phone.refusedSecret = MusicCore.KEY_NETEASE
        assertEquals(ErrorKind.STORAGE, assertFailsWith<NeriException> { phone.logins().rewind(before, imported) }.kind)
        assertEquals("文件里的", phone.vault.read(MusicCore.KEY_NETEASE))
        assertNull(phone.vault.read(MusicCore.KEY_BILI))
        assertNull(phone.vault.read(MusicCore.KEY_SERVERS))
        assertTrue(phone.sync.savedTargets().github.isEmpty())
        phone.close()
    }

    /** 两个同步是分开的，一个的令牌删不掉，另一个也要换回来 */
    @Test
    fun oneTargetThatCannotBeUndoneDoesNotKeepTheOther() = runBlocking {
        val phone = Phone("新手机")
        phone.open()
        val before = phone.sync.savedTargets()
        val imported = SavedTargets(github = listOf("someone", "neri-sync", "token"), webDav = listOf("https://example.test", "sync", "user", "secret"))
        phone.sync.restoreTargets(imported)
        phone.refusedSecret = "sync_github_token"
        assertEquals(ErrorKind.STORAGE, assertFailsWith<NeriException> { phone.sync.rewindTargets(before, imported) }.kind)
        val left = phone.sync.savedTargets()
        assertEquals(imported.github to emptyList(), left.github to left.webDav, "没删掉的还算连着，界面上看得到")
        phone.close()
    }

    /** 导入以后去同步页拨过开关，这个连接就算是用户自己的了 */
    @Test
    fun aTargetWhoseSwitchWasMovedStaysAfterTheUndo() = runBlocking {
        val phone = Phone("新手机")
        phone.open()
        val before = phone.sync.savedTargets()
        val login = listOf("someone", "neri-sync", "token")
        for (manual in listOf(null, listOf("GITHUB"))) for (isMoved in listOf(true, false)) {
            val imported = SavedTargets(github = login, manual = manual)
            phone.sync.restoreTargets(imported)
            if (isMoved) phone.sync.setAutomatic(SyncTarget.GITHUB, enabled = manual != null)
            phone.sync.rewindTargets(before, imported)
            assertEquals(if (isMoved) login else emptyList(), phone.sync.savedTargets().github, "$manual $isMoved")
            phone.sync.disconnect(SyncTarget.GITHUB)
            phone.sync.setAutomatic(SyncTarget.GITHUB, enabled = true)
        }
        phone.close()
    }

    /** 和云端合并过的歌单撤销不了，“撤销”的提示还在时先不自己同步 */
    @Test
    fun nothingIsSyncedByItselfWhileAnImportCanBeUndone() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        val sync = phone.automatic(this) { target -> calls += target; Result.success(SyncResult(true, "ok")) }
        phone.library.createPlaylist("待同步")
        sync.hold(true)
        sync.syncEdits()
        assertEquals(emptyList(), calls)
        sync.hold(false)
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV, SyncTarget.GITHUB), calls, "放开以后补上，只补一次")
        phone.close()
    }

    /** 以前导出的可能带着空密码，不能拿它换掉这里等着重新登录的地址 */
    @Test
    fun aTargetWithoutAPasswordInTheFileIsLeftOut() = runBlocking {
        val phone = Phone("新手机")
        phone.open()
        phone.sync.restoreTargets(SavedTargets(webDav = listOf("https://example.test", "sync", "user", "lost")))
        phone.vault.write("sync_webdav_password", null)
        val before = phone.logins().export()
        phone.sync.restoreTargets(SavedTargets(github = listOf("someone", "neri-sync", " "), webDav = listOf("https://other.test", "sync", "user", "")))
        assertEquals(before, phone.logins().export())
        phone.sync.restoreTargets(SavedTargets(github = listOf("someone", "", "token"), webDav = listOf("", "sync", "user", "secret")))
        assertEquals(before, phone.logins().export())
        phone.close()
    }

    /** 钥匙串一时读不出来，不能当成一台服务器都没有 */
    @Test
    fun serversThatCannotBeReadAreNotWipedByAnUndo() = runBlocking {
        val imported = fullBackup()
        val phone = Phone("新手机")
        phone.open()
        phone.vault.write(MusicCore.KEY_SERVERS, encodeServers(listOf(server("c", "自己的"))))
        val before = phone.logins().export()
        phone.logins().restore(imported)
        phone.unreadableSecret = MusicCore.KEY_SERVERS
        phone.logins().rewind(before, imported)
        phone.unreadableSecret = null
        assertEquals(listOf("c", "a", "b"), decodeServers(phone.vault.read(MusicCore.KEY_SERVERS)).map { it.id })
        phone.close()
    }

    /** 歌单已经写进来，后面的统计才出错。内存里的红心和名单也要跟上，不然一直是旧的 */
    @Test
    fun whatWasWrittenBeforeAFailureIsShown() = runTest {
        val phone = Phone("手机")
        phone.open()
        var refreshes = 0
        val sync = phone.automatic(this, onApplied = { refreshes++ }) { target ->
            if (target == SyncTarget.GITHUB) phone.library.createPlaylist("写进来的")
            Result.failure(IllegalStateException("统计写不进去"))
        }
        sync.run(SyncTarget.WEBDAV)
        assertEquals(0, refreshes, "什么都没写就不用刷新")
        sync.run(SyncTarget.GITHUB)
        assertEquals(1, refreshes)
        phone.close()
    }
}
