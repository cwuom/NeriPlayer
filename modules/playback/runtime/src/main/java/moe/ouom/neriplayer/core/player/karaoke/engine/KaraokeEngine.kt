package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.annotation.VisibleForTesting
import androidx.media3.common.util.UnstableApi
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntimeSnapshot
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

private const val UNLOAD_IDLE_NANOS = 45_000_000_000L
private const val IDLE_POLL_MS = 5_000L
private const val STATUS_POLL_MS = 500L
private const val URGENT_SECONDS = 2
private const val NANOS_PER_SECOND = 1_000_000_000.0

/** 把一个窗口的立体声分离出人声；实现不要求线程安全，只在推理线程上使用 */
internal interface VocalSeparator {
    /** 用几个线程在处理器上算；交给加速处理器的为空 */
    val threads: Int? get() = null

    /** 换一套频谱布局，不重新载入模型；模型不支持时返回 false */
    fun useLayout(layout: KaraokeStftLayout): Boolean

    /**
     * 先由 [useLayout] 确定窗口长度
     * input 和 output 都是立体声交错存放的一个窗口，只有前 validFrames 帧是真实音频
     */
    fun separate(input: FloatArray, validFrames: Int, output: FloatArray)

    fun close()
}

internal fun interface VocalSeparatorFactory {
    /** 载入失败时抛异常或返回 null */
    fun create(model: KaraokeModelSpec, threads: Int): VocalSeparator?

    /** 现在的可用内存放不放得下这个模型；在上一个模型释放之后询问 */
    fun hasRoomFor(model: KaraokeModelSpec): Boolean = true
}

internal interface KaraokeEngineListener {
    /** 交付一个窗口，报告前进的音频秒数和从取窗到可播放的耗时 */
    fun onWindow(model: KaraokeModelSpec, threads: Int, audioSeconds: Double, computeSeconds: Double)

    /** 这个窗口以前算过，直接用了保存的结果 */
    fun onReused(model: KaraokeModelSpec)
    fun onProgress(progress: KaraokeStreamProgress?, sampleRate: Int)
    fun onLoadFailed(model: KaraokeModelSpec, error: Throwable?)

    /** 可用内存不够，没有尝试载入 */
    fun onMemoryShort(model: KaraokeModelSpec)
    fun onUnloaded()

    /** 在手机上编译网络这件事结束了，磁盘上可能多了编译结果；在准备线程上调用 */
    fun onSetupEnded() = Unit
}

/** 重叠比例对应的窗口步长，不小于半个窗口 */
internal fun hopFramesFor(windowFrames: Int, overlapPercent: Int): Int {
    val hop = (windowFrames * (100 - overlapPercent) / 100.0).roundToInt()
    return hop.coerceIn((windowFrames + 1) / 2, windowFrames)
}

/**
 * 推理线程：有流接入且需要分离时逐窗口工作，空闲一段时间后卸载模型释放内存
 * 推理期间不持有任何锁，播放线程永远不会等它
 */
@UnstableApi
internal class KaraokeEngine(
    private val snapshot: () -> KaraokeRuntimeSnapshot,
    private val separators: VocalSeparatorFactory,
    private val listener: KaraokeEngineListener,
    private val results: () -> VocalResultStore = { NoVocalResults },
    private val nanoTime: () -> Long = System::nanoTime
) {
    private val monitor = ReentrantLock()
    private val signal = monitor.newCondition()
    private var signalled = false
    private var thread: Thread? = null

    @Volatile
    private var stream: KaraokeStream? = null

    /** 空闲太久卸载过模型，要等真的有窗口要算再载入 */
    @Volatile
    private var resting = false

    /** 播放侧正载着或者正要载入模型；停了一阵放掉以后为假，别的地方可以拿去用 */
    @Volatile
    var holdsModel = false
        private set

    /** 这一步在用的模型；载入或推理途中可能又换了一个，出错时只能停用真正出错的那个 */
    private var workingModel: KaraokeModelSpec? = null
    private var separator: VocalSeparator? = null
    private var loadedModel: KaraokeModelSpec? = null
    private var loadedThreads = 0
    private var failedModel: KaraokeModelSpec? = null

    /** 正在后台准备、还不能用的网络 */
    private var setup: NetworkSetup? = null

    /** 不要了但还没做完的准备 */
    private var leaving: NetworkSetup? = null
    private var lastWorkNanos = 0L
    private var nextInferenceNanos: Long? = null
    private var lastBufferUseNanos = 0L
    private var scratch = ByteArray(0)
    private var scratchView: ByteBuffer = ByteBuffer.wrap(scratch)
    private var windowIn = FloatArray(0)
    private var windowOut = FloatArray(0)

    @VisibleForTesting
    internal val retainedWindowBytes: Int
        get() = scratch.size + (windowIn.size + windowOut.size) * Float.SIZE_BYTES

    fun attach(target: KaraokeStream) {
        connect(target)
        monitor.withLock {
            if (thread == null) {
                thread = Thread(::loop, "NeriKaraoke").apply {
                    isDaemon = true
                    start()
                }
            }
        }
        wake()
    }

    /** 只接入流，不启动线程；测试里由用例自己调用 [step] */
    @VisibleForTesting
    internal fun attachForTest(target: KaraokeStream) = connect(target)

    private fun connect(target: KaraokeStream) {
        resting = false
        stream = target
    }

    fun detach(target: KaraokeStream) {
        if (stream === target) stream = null
        wake()
    }

    /** 设置变化或有新数据时唤醒推理线程 */
    fun wake() {
        monitor.withLock {
            signalled = true
            signal.signal()
        }
    }

    /** 模型文件被删除或替换后调用，让下一次工作重新载入 */
    fun forgetFailure() {
        monitor.withLock { failedModel = null }
        wake()
    }

    private fun loop() {
        while (true) {
            if (stepOrDisableModel()) continue
            unloadIfIdle()
            monitor.withLock {
                if (!signalled) awaitChange(TimeUnit.MILLISECONDS.toNanos(idleWaitMs()))
                signalled = false
            }
        }
    }

    /** 出错时只停用当前模型，播放线程和界面不受影响 */
    @VisibleForTesting
    internal fun stepOrDisableModel(): Boolean = try {
        step()
    } catch (error: RuntimeException) {
        failCurrentModel(error)
        false
    } catch (error: LinkageError) {
        failCurrentModel(error)
        false
    } catch (error: OutOfMemoryError) {
        // 模型和窗口缓冲都要大块内存，载入前的估算挡不住别处同时在申请
        NPLogger.w("NERI-Karaoke", "not enough memory for vocal separation", error)
        workingModel?.let(::disableForMemory)
        false
    }

    private fun disableForMemory(model: KaraokeModelSpec) {
        closeSeparator()
        monitor.withLock { failedModel = model }
        listener.onMemoryShort(model)
        // 不要了的准备可能在检查之后、报告之前才放掉内存，它的结束通知就来早了；补一次，否则没人知道现在可以再试
        if (leaving?.busy == false) {
            leaving = null
            listener.onSetupEnded()
        }
    }

    private fun awaitChange(nanos: Long, keepBudget: Boolean = false): Long = try {
        if (nanos > 0) {
            signal.awaitNanos(nanos)
        } else {
            signal.await()
            0L
        }
    } catch (_: InterruptedException) {
        // 重新检查当前流，线程中断本身不能解除温控限制
        if (keepBudget) nanos else 0L
    }

    // 正在分离时定期醒来刷新状态；只剩模型还占着内存时偶尔醒来看是否该卸载；否则一直睡到被叫醒
    @VisibleForTesting
    internal fun idleWaitMs(): Long = when {
        separator == null && scratch.isEmpty() -> 0L
        stream != null && snapshot().separates -> STATUS_POLL_MS
        else -> IDLE_POLL_MS
    }

    /** 做一个窗口的工作；当前没有可做的工作时返回 false */
    @VisibleForTesting
    internal fun step(): Boolean {
        val current = stream
        val state = snapshot()
        val model = state.model
        workingModel = model
        if (current == null || model == null || !state.separates) {
            dropSetup()
            current?.setSeparating(false)
            listener.onProgress(current?.progress(), current?.format?.sampleRate ?: 0)
            return false
        }
        if (hasFailed(model) || !isSetUp(model, state.threads)) {
            current.setSeparating(false, vocalsComing = setup == null)
            listener.onProgress(current.progress(), current.format.sampleRate)
            return false
        }
        val layout = model.layout.at(current.format.modelSampleRate)
        current.useModel(model.weights, layout.windowFrames)
        current.setSeparating(true)
        val hop = hopFramesFor(current.windowFrames, state.tuning.overlapPercent)
        val store = if (state.reuseResults) results() else NoVocalResults
        val started = nanoTime()
        val work = takeWindow(current, hop, started)
        if (work == null) {
            // 刚接入时不等窗口凑满就载入模型，与缓冲同时进行，开播更快
            // 存过结果时先看第一个窗口能不能直接用，能用就不必载入
            if (!resting && !store.hasResults) separatorFor(model, layout, state.threads)
            listener.onProgress(current.progress(wakeAfterMs = STATUS_POLL_MS), current.format.sampleRate)
            return false
        }
        val key = if (state.reuseResults) vocalResultKey(model, current.format, work, scratch) else ""
        val hit = store.load(key, windowOut, work.step.validFrames)
        if (stream !== current || !state.stillApplies() || !current.isCurrent(work)) return true
        if (hit) {
            if (!current.publish(work, windowOut, chosen = snapshot().model == model, budgetPercent = state.forcedBudget())) return true
            listener.onReused(model)
            listener.onProgress(current.progress(), current.format.sampleRate)
            return true
        }
        val active = separatorFor(model, layout, state.threads)
        if (active == null) {
            current.setSeparating(false)
            return false
        }
        // 跳转可丢弃旧结果，但已经完成的推理仍占用温控预算，命中缓存则不必等待
        val waited = if (state.powerLimited) awaitBudget(current, work, state, nextInferenceNanos) else 0L
        if (stream !== current || !state.stillApplies() || !current.isCurrent(work)) return true
        val computeStart = started + waited
        current.decodeWindow(scratchView, work, windowIn)
        try {
            active.separate(windowIn, work.step.validFrames, windowOut)
        } finally {
            if (state.powerLimited) {
                val now = nanoTime()
                nextInferenceNanos = now + state.budgetDelay(now - computeStart)
            }
        }
        if (stream !== current || !state.stillApplies()) return true
        // 拼接会改写开头的重叠段，复用空闲的输入缓冲拼接，原始输出留给缓存
        val cacheable = state.reuseResults && snapshot().reuseResults
        val output = if (cacheable) {
            windowOut.copyInto(windowIn, endIndex = work.step.validFrames * MODEL_CHANNELS)
        } else {
            windowOut
        }
        // 检查之后又换了模型时，这一段不能顶掉已经准备好的人声
        if (!current.publish(work, output, chosen = snapshot().model == model, budgetPercent = state.forcedBudget())) return true
        lastWorkNanos = nanoTime()
        val advanced = (if (work.step.last) work.step.validFrames else hop).toDouble() / current.format.modelSampleRate
        listener.onProgress(current.progress(), current.format.sampleRate)
        listener.onWindow(model, state.tuning.threads, advanced, (lastWorkNanos - computeStart) / NANOS_PER_SECOND)
        if (cacheable) {
            store.save(key, windowOut, work.step.validFrames) { snapshot().reuseResults && current.isCurrent(work) }
        }
        val deadline = if (state.powerLimited) nextInferenceNanos else bufferedDeadline(current, state, computeStart)
        awaitBudget(current, work, state, deadline)
        return true
    }

    private fun hasFailed(model: KaraokeModelSpec): Boolean = monitor.withLock { failedModel } == model

    private fun separatorFor(model: KaraokeModelSpec, layout: KaraokeStftLayout, threads: Int): VocalSeparator? {
        val active = separator?.takeIf { loadedModel == model && loadedThreads == threads } ?: load(model, threads) ?: return null
        if (active.useLayout(layout)) return active
        closeSeparator()
        markFailed(model, null)
        return null
    }

    /** 还没在手机上编译过的网络放到后台准备，做好之前返回 false，这段时间只放原声；编译过的和别的网络一样，用到才载入 */
    private fun isSetUp(model: KaraokeModelSpec, threads: Int): Boolean {
        if (setup?.model != model) dropSetup()
        if (setup == null && (loadedModel == model || !needsSetup(model))) return true
        val running = setup ?: run {
            closeSeparator()
            if (separators.hasRoomFor(model)) {
                setup = NetworkSetup(model, { separators.create(model, threads) }, ::endSetup).start()
            } else {
                disableForMemory(model)
            }
            return false
        }
        if (!running.finished) return false
        setup = null
        return adopt(running.take(), model, threads) != null
    }

    // 编译结果写好以后还要核对一遍才算做完；这时直接载入的话，前一个放掉时会擦掉这一次的尝试记录，所以排在它后面
    private fun needsSetup(model: KaraokeModelSpec): Boolean {
        val accelerated = model.accelerated ?: return false
        return accelerated.needsSetup || leaving?.busy == true
    }

    private fun endSetup() {
        listener.onSetupEnded()
        wake()
    }

    private fun dropSetup() {
        val dropped = setup ?: return
        setup = null
        dropped.drop()
        // 还在排队的已经撤掉，前面那个可能仍在做
        if (dropped.busy) leaving = dropped
    }

    private fun load(model: KaraokeModelSpec, threads: Int): VocalSeparator? {
        closeSeparator()
        if (!separators.hasRoomFor(model)) {
            disableForMemory(model)
            return null
        }
        holdsModel = true
        return adopt(separators.create(model, threads), model, threads)
    }

    private fun adopt(created: VocalSeparator?, model: KaraokeModelSpec, threads: Int): VocalSeparator? {
        if (created == null) {
            holdsModel = false
            markFailed(model, null)
            return null
        }
        holdsModel = true
        resting = false
        separator = created
        loadedModel = model
        loadedThreads = threads
        lastWorkNanos = nanoTime()
        return created
    }

    private fun takeWindow(current: KaraokeStream, hop: Int, started: Long): KaraokeWork? {
        val resizing = scratch.size != current.windowBytes
        if (resizing && !current.prepareWork(hop)) return null
        val work = current.takeWork(scratchFor(current), hop)
        if (resizing || work != null) lastBufferUseNanos = started
        if (work != null) fitWindowBuffers(current.windowFrames)
        return work
    }

    private fun fitWindowBuffers(windowFrames: Int) {
        val samples = windowFrames * MODEL_CHANNELS
        if (windowIn.size == samples) return
        // 先放掉旧的，新旧四块不必同时占内存
        windowIn = FloatArray(0)
        windowOut = FloatArray(0)
        // 两块都申请到才换上：只换了一半就内存不足的话，重试时会以为大小已经对了
        val input = FloatArray(samples)
        val output = FloatArray(samples)
        windowIn = input
        windowOut = output
    }

    private fun scratchFor(current: KaraokeStream): ByteArray {
        val needed = current.windowBytes
        if (scratch.size != needed) {
            scratch = ByteArray(needed)
            scratchView = ByteBuffer.wrap(scratch).order(ByteOrder.LITTLE_ENDIAN)
        }
        return scratch
    }

    // 只调混音响度无需重算窗口，也不能打断温控等待
    private fun KaraokeRuntimeSnapshot.stillApplies(): Boolean {
        val latest = snapshot()
        return latest.separates && latest.model == model && latest.tuning == tuning && latest.powerLimited == powerLimited
    }

    // 受温度或省电限制时每算完一段都必须歇够，新模型接管时要留出这段时间的人声
    private fun KaraokeRuntimeSnapshot.forcedBudget(): Int = if (powerLimited) tuning.cpuBudgetPercent.coerceIn(1, 100) else 100

    private fun KaraokeRuntimeSnapshot.budgetDelay(elapsed: Long): Long {
        val percent = tuning.cpuBudgetPercent.coerceIn(1, 100)
        return (elapsed * (100.0 - percent) / percent).toLong()
    }

    private fun bufferedDeadline(current: KaraokeStream, state: KaraokeRuntimeSnapshot, started: Long): Long? {
        if (state.tuning.cpuBudgetPercent >= 100) return null
        val rate = current.format.sampleRate
        val spare = current.progress().bufferedVocalFrames - URGENT_SECONDS.toLong() * rate
        if (spare <= 0) return null
        val now = nanoTime()
        return now + minOf(state.budgetDelay(now - started), (spare * NANOS_PER_SECOND / rate).toLong())
    }

    private fun awaitBudget(
        current: KaraokeStream,
        work: KaraokeWork,
        state: KaraokeRuntimeSnapshot,
        deadline: Long?
    ): Long {
        if (deadline == null) return 0L
        val before = nanoTime()
        monitor.withLock {
            var remaining = deadline - before
            while (remaining > 0L && stream === current && state.stillApplies() && current.isCurrent(work)) {
                val left = awaitChange(remaining, keepBudget = state.powerLimited)
                remaining = minOf(left, deadline - nanoTime())
            }
            if (state.powerLimited && remaining <= 0L) nextInferenceNanos = null
        }
        return nanoTime() - before
    }

    @VisibleForTesting
    internal fun unloadIfIdle() {
        val now = nanoTime()
        // 复用缓存时也会用到窗口，但可能从未载入模型
        if (scratch.isNotEmpty() && now - lastBufferUseNanos >= UNLOAD_IDLE_NANOS) {
            scratch = ByteArray(0)
            scratchView = ByteBuffer.wrap(scratch)
            windowIn = FloatArray(0)
            windowOut = FloatArray(0)
        }
        if (separator == null || now - lastWorkNanos < UNLOAD_IDLE_NANOS) return
        resting = true
        closeSeparator()
        listener.onUnloaded()
    }

    private fun failCurrentModel(error: Throwable) {
        val model = workingModel ?: return
        closeSeparator()
        markFailed(model, error)
    }

    private fun markFailed(model: KaraokeModelSpec, error: Throwable?) {
        monitor.withLock { failedModel = model }
        listener.onLoadFailed(model, error)
    }

    private fun closeSeparator() {
        holdsModel = false
        val previous = separator ?: return
        separator = null
        loadedModel = null
        loadedThreads = 0
        releaseVocalResource { previous.close() }
    }
}

// 卸载也可能在处理推理失败时发生，清理异常不能盖过最初的故障
internal inline fun releaseVocalResource(release: () -> Unit) {
    try {
        release()
    } catch (error: RuntimeException) {
        NPLogger.w("NERI-Karaoke", "resource release failed", error)
    } catch (error: LinkageError) {
        NPLogger.w("NERI-Karaoke", "native release unavailable", error)
    }
}
