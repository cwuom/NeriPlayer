package moe.ouom.neriplayer.core.player.download.transfer

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class ByteRangeSlice(val start: Long, val length: Long) {
    val endExclusive: Long get() = start + length
}

/** 每一片按下标现算，规划占用的内存不随 clen 增长 */
internal fun planRangeSlices(start: Long, total: Long, sliceBytes: Long): List<ByteRangeSlice> {
    require(sliceBytes > 0L) { "sliceBytes must be positive" }
    val first = start.coerceAtLeast(0L)
    val remaining = (total - first).coerceAtLeast(0L)
    val count = remaining / sliceBytes + if (remaining % sliceBytes > 0L) 1L else 0L
    require(count <= Int.MAX_VALUE) { "too many slices: $count" }
    return object : AbstractList<ByteRangeSlice>() {
        override val size: Int = count.toInt()

        override fun get(index: Int): ByteRangeSlice {
            if (index !in 0 until size) throw IndexOutOfBoundsException("index=$index, size=$size")
            val sliceStart = first + index * sliceBytes
            return ByteRangeSlice(sliceStart, minOf(sliceBytes, total - sliceStart))
        }
    }
}

/**
 * 慢分片对冲的参数
 *
 * @param minDelayMs 一片至少拉了这么久才考虑对冲，免得刚建连、速率还没稳定就重开连接
 * @param tickMs 没有分片完成时多久重新评估一次
 */
internal class SliceHedging(val minDelayMs: Long, val tickMs: Long)

/**
 * 原连接预计还要多久超过一条新连接的 [HEDGE_GAIN_FACTOR] 倍时才对冲
 *
 * 新连接要多久按已完成整片的耗时中位数估；一个字节都还没收到时按已等待时长判断。
 * 网络整体慢时各片一样慢、参照也跟着变大，不会对冲，免得在慢网上白白多耗流量
 */
internal fun shouldHedgeSlice(
    sliceLength: Long,
    elapsedMs: Long,
    receivedBytes: Long,
    receivingMs: Long?,
    typicalSliceMs: Long,
    minDelayMs: Long
): Boolean {
    if (elapsedMs < maxOf(minDelayMs, typicalSliceMs)) return false
    val budgetMs = typicalSliceMs * HEDGE_GAIN_FACTOR
    if (receivedBytes <= 0L || receivingMs == null || receivingMs <= 0L) {
        return elapsedMs >= budgetMs
    }
    val remainingMs = (sliceLength - receivedBytes).coerceAtLeast(0L) * receivingMs / receivedBytes
    return remainingMs > budgetMs
}

/** 一个分片的一次请求；对冲后同一分片会有两次 */
internal class SliceAttempt(
    val slice: ByteRangeSlice,
    val hedge: Boolean,
    private val sliceReceived: AtomicLong,
    private val onSliceProgress: (Long) -> Unit,
    private val nowNs: () -> Long
) {
    val startedNs: Long = nowNs()

    @Volatile
    private var firstByteNs: Long = NOT_RECEIVED
    private val received = AtomicLong()

    /** 同一分片两次请求的进度只按较多的那份往上报，对冲不会把进度算两遍 */
    fun onBytes(count: Long) {
        if (firstByteNs == NOT_RECEIVED) firstByteNs = nowNs()
        val total = received.addAndGet(count)
        val previous = sliceReceived.getAndAccumulate(total) { current, candidate -> maxOf(current, candidate) }
        if (total > previous) onSliceProgress(total - previous)
    }

    fun isLagging(atNs: Long, typicalSliceMs: Long, minDelayMs: Long): Boolean {
        val firstByte = firstByteNs
        return shouldHedgeSlice(
            sliceLength = slice.length,
            elapsedMs = (atNs - startedNs) / NANOS_PER_MILLI,
            receivedBytes = received.get(),
            receivingMs = if (firstByte == NOT_RECEIVED) null else (atNs - firstByte) / NANOS_PER_MILLI,
            typicalSliceMs = typicalSliceMs,
            minDelayMs = minDelayMs
        )
    }

    private companion object {
        const val NOT_RECEIVED = Long.MIN_VALUE
    }
}

/**
 * 最多 [workers] 个请求同时在途，结果按原顺序交给 [consume]
 *
 * 空出来的连接领下一片 (NewPipe、Metrolist 都是这样动态领块)，但已领未交付的分片最多 [windowSlices] 个，
 * 内存上限就是这么多片；给了 [hedging] 时，有空闲名额且某片明显拖后腿就对同一区间再发一次请求，
 * 先拉完的那次胜出、另一次取消。同一分片的请求全部失败才算失败，这时取消其余分片并抛出最后一次的错误
 */
internal suspend fun <T> fetchSlicesInOrder(
    slices: List<ByteRangeSlice>,
    workers: Int,
    fetch: suspend (SliceAttempt) -> T,
    consume: suspend (ByteRangeSlice, T) -> Unit,
    windowSlices: Int = workers,
    hedging: SliceHedging? = null,
    onProgress: (Long) -> Unit = {},
    nowNs: () -> Long = System::nanoTime
) = coroutineScope {
    val normalizedWorkers = workers.coerceAtLeast(1)
    RangeSliceScheduler(
        scope = this,
        slices = slices,
        workers = normalizedWorkers,
        windowSlices = windowSlices.coerceAtLeast(normalizedWorkers),
        fetch = fetch,
        hedging = hedging,
        onProgress = onProgress,
        nowNs = nowNs
    ).run(consume)
}

private class RangeSliceScheduler<T>(
    private val scope: CoroutineScope,
    private val slices: List<ByteRangeSlice>,
    private val workers: Int,
    private val windowSlices: Int,
    private val fetch: suspend (SliceAttempt) -> T,
    private val hedging: SliceHedging?,
    private val onProgress: (Long) -> Unit,
    private val nowNs: () -> Long
) {
    private class Running<T>(val attempt: SliceAttempt) {
        lateinit var job: Job

        @Volatile
        var outcome: Result<T>? = null

        @Volatile
        var elapsedMs = 0L
    }

    private class Task<T>(val slice: ByteRangeSlice) {
        val received = AtomicLong()
        val running = mutableListOf<Running<T>>()
        val failures = mutableListOf<Throwable>()
        var hedged = false
        var result: Result<T>? = null
    }

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val window = ArrayDeque<Task<T>>()
    // 已交付分片里被取消、还没退出的请求；退出前仍占着连接，要算进并发数
    private val draining = mutableListOf<Running<T>>()
    private val finishedMs = mutableListOf<Long>()
    // 只有末片可能比别的短
    private val fullSliceLength = slices.firstOrNull()?.length ?: 0L
    private var nextIndex = 0

    suspend fun run(consume: suspend (ByteRangeSlice, T) -> Unit) {
        while (true) {
            window.forEach(::settleFinished)
            draining.removeAll { it.job.isCompleted }
            while (window.firstOrNull()?.result != null) {
                val task = window.removeFirst()
                draining += task.running
                consume(task.slice, task.result!!.getOrThrow())
            }
            if (window.isEmpty() && nextIndex >= slices.size) return
            schedule()
            awaitChange()
        }
    }

    private fun settleFinished(task: Task<T>) {
        // 同一轮里一成一败时先认成功的那次，否则会被失败的那次误判为整片失败
        val finished = task.running.filter { it.job.isCompleted }.sortedBy { it.outcome?.isSuccess != true }
        task.running.removeAll(finished)
        finished.forEach { run ->
            // 胜负已分后落败请求的结果一律不看；被取消前还没开跑的请求也没有结果
            val outcome = run.outcome ?: return@forEach
            if (task.result != null) return@forEach
            if (outcome.isSuccess) {
                task.result = outcome
                // 末尾短片几乎全是首包耗时，拿它当参照会把正常的整片误判成拖后腿
                if (task.slice.length == fullSliceLength) finishedMs += run.elapsedMs
                task.running.forEach { it.job.cancel() }
            } else {
                task.failures += outcome.exceptionOrNull()!!
            }
        }
        if (task.result == null && task.running.isEmpty() && task.failures.isNotEmpty()) {
            // 先失败的那次多半带着状态码 (403/416)，后失败的常是拖到超时的慢连接；报前者调用方才会刷新直链或重启
            val first = task.failures.first()
            task.failures.drop(1).forEach(first::addSuppressed)
            throw first
        }
    }

    private fun schedule() {
        while (window.sumOf { it.running.size } + draining.size < workers) {
            val lagging = laggingTask()
            when {
                lagging != null -> start(lagging, hedge = true)
                nextIndex < slices.size && window.size < windowSlices -> {
                    val task = Task<T>(slices[nextIndex++])
                    window.addLast(task)
                    start(task, hedge = false)
                }
                else -> return
            }
        }
    }

    private fun laggingTask(): Task<T>? {
        val policy = hedging ?: return null
        if (finishedMs.isEmpty()) return null
        val typicalMs = finishedMs.sorted()[finishedMs.size / 2]
        val atNs = nowNs()
        return window.firstOrNull { task ->
            task.result == null && !task.hedged && task.running.size == 1 &&
                task.running.single().attempt.isLagging(atNs, typicalMs, policy.minDelayMs)
        }
    }

    private fun start(task: Task<T>, hedge: Boolean) {
        task.hedged = task.hedged || hedge
        val run = Running<T>(SliceAttempt(task.slice, hedge, task.received, onProgress, nowNs))
        run.job = scope.launch(Dispatchers.IO) {
            // 失败交给调度协程按分片裁决，不能直接取消整个作用域
            run.outcome = runCatching { fetch(run.attempt) }
            run.elapsedMs = (nowNs() - run.attempt.startedNs) / NANOS_PER_MILLI
        }
        // 调度协程按 isCompleted 收结果，协程体里就唤醒会赶在 Job 完成之前，这一片就再也没人收
        run.job.invokeOnCompletion { wake.trySend(Unit) }
        task.running += run
    }

    private suspend fun awaitChange() {
        val tickMs = hedging?.tickMs
        if (tickMs == null) {
            wake.receive()
        } else {
            withTimeoutOrNull(tickMs) { wake.receive() }
        }
    }
}

private const val HEDGE_GAIN_FACTOR = 2L
private const val NANOS_PER_MILLI = 1_000_000L
