package moe.ouom.neriplayer.core.download.execution

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.host.DefaultDownloadExecutionHost
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionPumpResult
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * 批次准备和共享下载队列会同时接手一批里的第一首歌：
 * 队列已经开始执行时，批次才把新的尝试编号写进来。这首歌必须照常下载，不能被当成已清空而取消
 */
class DownloadExecutionHandoffRaceTest : DownloadExecutionHostTestSupport() {
    private val started = mutableListOf<Long?>()
    private var whenStarted: () -> DownloadExecutionResult = { DownloadExecutionResult.Accepted }

    // 交接发生在执行过程里，那里抛出的断言会被当成下载失败，所以记下来最后再比
    private val expectedHandOvers = mutableListOf<DownloadExecutionSchedule>()
    private val handOvers = mutableListOf<DownloadExecutionSchedule>()
    private val context = mockContext()
    private val journal = CapacityBoundDownloadExecutionJournal(testJournal, admissionCapacity = 1)
    private val store = DownloadExecutionOperationStore { journal }
    private val host = DefaultDownloadExecutionHost(
        operationStore = store,
        entryPoint = { _, request ->
            started += request.attemptId
            whenStarted()
        },
        sdkInt = 28
    )

    /**
     * 和真实情况一样有一轮队列在跑，这时再交接会直接成功，不用惊动 WorkManager
     *
     * 队列是整个进程共用的：前面的测试结束后，它的宿主可能还在后台补调度，会短暂占着队列。
     * 那一次已经和这里无关，让它作废再占
     */
    @Before
    fun startSharedQueue() {
        val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (ForegroundDownloadWorker.reservePumpGeneration() == null) {
            check(System.nanoTime() < deadlineNs) { "the shared queue never became free" }
            ForegroundDownloadWorker.cancelAllOwned(context)
        }
    }

    @After
    fun stopSharedQueue() {
        ForegroundDownloadWorker.cancelAllOwned(context)
        GlobalDownloadManager.taskStore.clearAllTasks()
        assertEquals(expectedHandOvers, handOvers)
    }

    /** 批次先把歌写进数据库，还没有交给后台宿主 */
    private fun queueSong(attempt: Long?) {
        testJournal.savesLikeRoom = true
        store.save(context, song(attempt))
    }

    /** 歌已经交给后台宿主，之后的交接只更新编号，不会另起一次延后的调度 */
    private fun scheduleSong(attempt: Long) {
        testJournal.savesLikeRoom = true
        assertEquals(HANDED_TO_QUEUE, host.schedule(context, song(attempt)))
    }

    private fun song(attempt: Long?) =
        DownloadExecutionRequest(operationId = OPERATION, song = sampleSong(), attemptId = attempt)

    private fun handOverAgain() = handOverAgain(BATCH_ATTEMPT)

    private fun handOverAgain(attempt: Long) {
        // 正在执行的歌只换成新的 attempt，其余直接交给正在跑的队列
        val running = store.currentState(context, OPERATION) == "RUNNING"
        expectedHandOvers += if (running) ATTEMPT_RENEWED else HANDED_TO_QUEUE
        handOvers += host.schedule(context, song(attempt))
    }

    private fun whenRunning(action: () -> Unit) {
        testJournal.afterStateUpdate = { operationId, state ->
            if (operationId == OPERATION && state == "RUNNING") {
                testJournal.afterStateUpdate = null
                action()
            }
        }
    }

    private fun afterReads(count: Int, action: () -> Unit) {
        var reads = 0
        testJournal.afterRead = { operationId ->
            if (operationId == OPERATION && ++reads == count) {
                testJournal.afterRead = null
                action()
            }
        }
    }

    private fun assertDownloadedOnce() {
        assertEquals(listOf<Long?>(BATCH_ATTEMPT), started)
        assertEquals("COMPLETED", store.currentState(context, OPERATION))
    }

    private fun assertDownloadedOnceAndPlaceGivenBack() {
        assertDownloadedOnce()
        assertEquals(emptySet<String>(), journal.admittedOperationIds)
    }

    @Test
    fun `a song without attempt survives the batch handing it over again`() = runTest {
        queueSong(attempt = null)
        whenRunning(::handOverAgain)

        host.pump(context)

        assertDownloadedOnce()
    }

    @Test
    fun `a song with an older attempt survives the batch handing it over again`() = runTest {
        scheduleSong(attempt = 7L)
        whenRunning(::handOverAgain)

        host.pump(context)

        assertDownloadedOnceAndPlaceGivenBack()
    }

    @Test
    fun `a song handed over again right before it is claimed still starts`() = runTest {
        queueSong(attempt = 7L)
        // 队列先为这首歌占一次名额，执行时再确认一次，批次正好插在确认和接管之间
        var admissions = 0
        journal.afterHostAdmission = { operationId ->
            if (operationId == OPERATION && ++admissions == 2) {
                journal.afterHostAdmission = null
                handOverAgain()
            }
        }

        host.pump(context)

        assertDownloadedOnceAndPlaceGivenBack()
    }

    @Test
    fun `a song handed over while its request is read starts with the new attempt`() = runTest {
        scheduleSong(attempt = 7L)
        whenRunning { afterReads(1, ::handOverAgain) }

        host.pump(context)

        assertDownloadedOnceAndPlaceGivenBack()
    }

    @Test
    fun `a song handed over right before it starts goes back to the queue`() = runTest {
        scheduleSong(attempt = 7L)
        // 读取请求、绑定票据、核对票据各读一次，第三次之后只剩启动前的最后核对
        whenRunning { afterReads(3, ::handOverAgain) }

        assertEquals(DownloadExecutionPumpResult.ContinueAfterRetry, host.pump(context))
        assertEquals("RETRYABLE", store.currentState(context, OPERATION))
        host.pump(context)

        assertDownloadedOnceAndPlaceGivenBack()
    }

    @Test
    fun `a song handed over before it is claimed is taken up by the next run`() = runTest {
        queueSong(attempt = 7L)
        // 执行开头读取请求和绑定票据各读一次，接着就是接管前的核对
        afterReads(2, ::handOverAgain)

        assertEquals(DownloadExecutionPumpResult.ContinueAfterRetry, host.pump(context))
        host.pump(context)

        assertDownloadedOnceAndPlaceGivenBack()
    }

    @Test
    fun `a song that only got a new attempt before it is claimed gives its place back`() = runTest {
        queueSong(attempt = 7L)
        afterReads(2) { store.save(context, song(BATCH_ATTEMPT)) }

        assertEquals(DownloadExecutionPumpResult.ContinueAfterRetry, host.pump(context))
        assertEquals(emptySet<String>(), journal.admittedOperationIds)
        host.pump(context)

        assertDownloadedOnceAndPlaceGivenBack()
    }

    @Test
    fun `a song handed over while its new attempt is checked gives its place back at once`() = runTest {
        scheduleSong(attempt = 7L)
        // 读取请求、绑定票据各读一次，第二次之后票据就过期了，执行还没来得及换成新的 attempt
        whenRunning { afterReads(2, ::handOverAgain) }

        assertEquals(DownloadExecutionPumpResult.ContinueAfterRetry, host.pump(context))
        assertEquals(emptySet<String>(), journal.admittedOperationIds)
        host.pump(context)

        assertDownloadedOnceAndPlaceGivenBack()
    }

    @Test
    fun `a song stopped by the user while its attempt is checked is not retried`() = runTest {
        assertStoppedByUserDuringHandOver(readsBeforeStop = 2)
    }

    @Test
    fun `a song stopped by the user right before it starts is not retried`() = runTest {
        assertStoppedByUserDuringHandOver(readsBeforeStop = 3)
    }

    private suspend fun assertStoppedByUserDuringHandOver(readsBeforeStop: Int) {
        scheduleSong(attempt = 7L)
        whenRunning {
            afterReads(readsBeforeStop) {
                handOverAgain()
                store.markStopped(context, OPERATION)
            }
        }

        assertEquals(DownloadExecutionResult.UserStopped, host.execute(context, OPERATION))
        assertEquals(true, store.isStopped(context, OPERATION))
        assertEquals(emptySet<String>(), journal.admittedOperationIds)
        assertEquals(emptyList<Long?>(), started)
    }

    @Test
    fun `a song the system stops after the hand-over waits under its new attempt`() = runTest {
        whenStarted = { throw CancellationException("worker stopped") }

        assertWaitsUnderNewAttempt(whenHandedOver = ::handOverAgain)

        assertEquals(listOf<Long?>(BATCH_ATTEMPT), started)
    }

    @Test
    fun `a song the system stops between the hand-over and its start waits under its new attempt`() = runTest {
        assertWaitsUnderNewAttempt {
            handOverAgain()
            // 读取请求、绑定票据、核对票据各读一次，第四次是启动前的最后核对
            afterReads(4) { throw CancellationException("worker stopped") }
        }

        assertEquals(emptyList<Long?>(), started)
    }

    @Test
    fun `a song the system stops before it noticed the hand-over waits under its new attempt`() = runTest {
        assertWaitsUnderNewAttempt {
            handOverAgain()
            afterReads(1) { throw CancellationException("worker stopped") }
        }

        assertEquals(emptyList<Long?>(), started)
    }

    private suspend fun assertWaitsUnderNewAttempt(whenHandedOver: () -> Unit) {
        val key = sampleSong().stableKey()
        val tasks = GlobalDownloadManager.taskStore
        tasks.ensureDownloadTasks(listOf(sampleSong()), durableAttemptIds = mapOf(key to BATCH_ATTEMPT))
        assertEquals(BATCH_ATTEMPT, tasks.findTask(key)?.attemptId)
        scheduleSong(attempt = 7L)
        whenRunning(whenHandedOver)

        // 停下之后还要把歌登记进真正的数据库，这里没有，所以只看任务有没有跟上
        assertNotNull(runCatching { host.execute(context, OPERATION) }.exceptionOrNull())

        assertEquals("RETRYABLE", store.currentState(context, OPERATION))
        assertEquals(DownloadStatus.WAITING_NETWORK, tasks.findTask(key)?.status)
    }

    private companion object {
        const val OPERATION = "operation-first-of-batch"
        const val BATCH_ATTEMPT = 8L
        val HANDED_TO_QUEUE =
            DownloadExecutionSchedule.Scheduled(DownloadExecutionSchedule.Backend.FOREGROUND_WORK)
        val ATTEMPT_RENEWED =
            DownloadExecutionSchedule.Deferred("download schedule identity changed during host handoff")
    }
}
