package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.annotation.VisibleForTesting
import androidx.media3.common.util.UnstableApi
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntimeSnapshot
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.LockSupport
import kotlin.math.roundToInt

private const val UNLOAD_IDLE_NANOS = 45_000_000_000L
private const val IDLE_POLL_MS = 5_000L
private const val STATUS_POLL_MS = 500L
private const val URGENT_SECONDS = 2
private const val REST_SLICE_NANOS = 50_000_000L
private const val NANOS_PER_SECOND = 1_000_000_000.0

/** 把一个窗口的立体声分离出人声；实现不要求线程安全，只在推理线程上使用 */
internal interface VocalSeparator {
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
    /** 完成一个窗口：前进了多少秒音频、推理用了多少秒 */
    fun onWindow(model: KaraokeModelSpec, threads: Int, audioSeconds: Double, computeSeconds: Double)

    /** 这个窗口以前算过，直接用了保存的结果 */
    fun onReused(model: KaraokeModelSpec)
    fun onProgress(progress: KaraokeStreamProgress?, sampleRate: Int)
    fun onLoadFailed(model: KaraokeModelSpec, error: Throwable?)

    /** 可用内存不够，没有尝试载入 */
    fun onMemoryShort(model: KaraokeModelSpec)
    fun onUnloaded()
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
    private val monitor = Object()
    private var signalled = false
    private var thread: Thread? = null

    @Volatile
    private var stream: KaraokeStream? = null

    /** 空闲太久卸载过模型，要等真的有窗口要算再载入 */
    @Volatile
    private var resting = false

    private var separator: VocalSeparator? = null
    private var loadedModel: KaraokeModelSpec? = null
    private var loadedThreads = 0
    private var failedModel: KaraokeModelSpec? = null
    private var lastWorkNanos = 0L
    private var scratch = ByteArray(0)
    private var scratchView: ByteBuffer = ByteBuffer.wrap(scratch)
    private var windowIn = FloatArray(0)
    private var windowOut = FloatArray(0)

    fun attach(target: KaraokeStream) {
        connect(target)
        synchronized(monitor) {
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
        synchronized(monitor) {
            signalled = true
            monitor.notifyAll()
        }
    }

    /** 模型文件被删除或替换后调用，让下一次工作重新载入 */
    fun forgetFailure() {
        synchronized(monitor) { failedModel = null }
        wake()
    }

    private fun loop() {
        while (true) {
            val worked = try {
                step()
            } catch (error: RuntimeException) {
                failCurrentModel(error)
                false
            } catch (error: LinkageError) {
                failCurrentModel(error)
                false
            }
            if (worked) continue
            unloadIfIdle()
            synchronized(monitor) {
                if (!signalled) monitor.wait(idleWaitMs())
                signalled = false
            }
        }
    }

    // 正在分离时定期醒来刷新状态；只剩模型还占着内存时偶尔醒来看是否该卸载；否则一直睡到被叫醒
    private fun idleWaitMs(): Long = when {
        stream != null && snapshot().separates -> STATUS_POLL_MS
        separator != null -> IDLE_POLL_MS
        else -> 0L
    }

    /** 做一个窗口的工作；当前没有可做的工作时返回 false */
    @VisibleForTesting
    internal fun step(): Boolean {
        val current = stream
        val state = snapshot()
        val model = state.model
        if (current == null || model == null || !state.separates) {
            current?.setSeparating(false)
            listener.onProgress(current?.progress(), current?.format?.sampleRate ?: 0)
            return false
        }
        if (hasFailed(model)) {
            current.setSeparating(false)
            return false
        }
        val layout = model.layout.at(current.format.modelSampleRate)
        current.useModel(model, layout.windowFrames)
        current.setSeparating(true)
        fitWindowBuffers(current.windowFrames)
        val hop = hopFramesFor(current.windowFrames, state.tuning.overlapPercent)
        val store = if (state.reuseResults) results() else NoVocalResults
        val work = current.takeWork(scratchFor(current), hop)
        if (work == null) {
            // 刚接入时不等窗口凑满就载入模型，与缓冲同时进行，开播更快
            // 存过结果时先看第一个窗口能不能直接用，能用就不必载入
            if (!resting && !store.hasResults) separatorFor(model, layout, state.tuning.threads)
            listener.onProgress(current.progress(), current.format.sampleRate)
            return false
        }
        val key = if (state.reuseResults) vocalResultKey(model, current.format, work, scratch) else ""
        if (store.load(key, windowOut, work.step.validFrames)) {
            current.publish(work, windowOut, chosen = snapshot().model == model)
            listener.onReused(model)
            listener.onProgress(current.progress(), current.format.sampleRate)
            return true
        }
        val active = separatorFor(model, layout, state.tuning.threads)
        if (active == null) {
            current.setSeparating(false)
            return false
        }
        separate(current, work, active, model, state.tuning, hop) {
            store.save(key, windowOut, work.step.validFrames) { snapshot().reuseResults }
        }
        return true
    }

    private inline fun separate(
        current: KaraokeStream,
        work: KaraokeWork,
        active: VocalSeparator,
        model: KaraokeModelSpec,
        tuning: KaraokeTuning,
        hop: Int,
        saveResult: () -> Unit
    ) {
        current.decodeWindow(scratchView, work, windowIn)
        val started = nanoTime()
        active.separate(windowIn, work.step.validFrames, windowOut)
        val elapsed = nanoTime() - started
        lastWorkNanos = nanoTime()
        // 拼接时会原地改动数据，所以要先保存
        saveResult()
        // 算的期间又换了模型时，这一段不能顶掉已经准备好的人声
        current.publish(work, windowOut, chosen = snapshot().model == model)
        val advanced = (if (work.step.last) work.step.validFrames else hop).toDouble() / current.format.modelSampleRate
        listener.onWindow(model, tuning.threads, advanced, elapsed / NANOS_PER_SECOND)
        listener.onProgress(current.progress(), current.format.sampleRate)
        rest(elapsed, tuning.cpuBudgetPercent, current, model)
    }

    private fun hasFailed(model: KaraokeModelSpec): Boolean = synchronized(monitor) { failedModel } == model

    private fun separatorFor(model: KaraokeModelSpec, layout: KaraokeStftLayout, threads: Int): VocalSeparator? {
        val active = separator?.takeIf { loadedModel == model && loadedThreads == threads } ?: load(model, threads) ?: return null
        if (active.useLayout(layout)) return active
        closeSeparator()
        markFailed(model, null)
        return null
    }

    private fun load(model: KaraokeModelSpec, threads: Int): VocalSeparator? {
        closeSeparator()
        if (!separators.hasRoomFor(model)) {
            synchronized(monitor) { failedModel = model }
            listener.onMemoryShort(model)
            return null
        }
        val created = separators.create(model, threads)
        if (created == null) {
            markFailed(model, null)
            return null
        }
        resting = false
        separator = created
        loadedModel = model
        loadedThreads = threads
        lastWorkNanos = nanoTime()
        return created
    }

    private fun fitWindowBuffers(windowFrames: Int) {
        val samples = windowFrames * MODEL_CHANNELS
        if (windowIn.size == samples) return
        windowIn = FloatArray(samples)
        windowOut = FloatArray(samples)
    }

    private fun scratchFor(current: KaraokeStream): ByteArray {
        val needed = current.windowBytes
        if (scratch.size != needed) {
            scratch = ByteArray(needed)
            scratchView = ByteBuffer.wrap(scratch).order(ByteOrder.LITTLE_ENDIAN)
        }
        return scratch
    }

    // 按占用上限让出时间；分成小段，跳转或换模型后马上回来工作
    private fun rest(elapsedNanos: Long, budgetPercent: Int, current: KaraokeStream, model: KaraokeModelSpec) {
        var left = elapsedNanos * (100 - budgetPercent) / budgetPercent.coerceAtLeast(1)
        while (left > 0 && !isUrgent(current, model)) {
            LockSupport.parkNanos(minOf(left, REST_SLICE_NANOS))
            left -= REST_SLICE_NANOS
        }
    }

    // 处理好的音频快用完时优先保证不断流
    private fun isUrgent(current: KaraokeStream, model: KaraokeModelSpec): Boolean =
        stream !== current || snapshot().model != model ||
            current.progress().bufferedVocalFrames < URGENT_SECONDS.toLong() * current.format.sampleRate

    @VisibleForTesting
    internal fun unloadIfIdle() {
        if (separator == null || nanoTime() - lastWorkNanos < UNLOAD_IDLE_NANOS) return
        resting = true
        closeSeparator()
        listener.onUnloaded()
    }

    private fun failCurrentModel(error: Throwable) {
        val model = loadedModel ?: snapshot().model ?: return
        closeSeparator()
        markFailed(model, error)
    }

    private fun markFailed(model: KaraokeModelSpec, error: Throwable?) {
        synchronized(monitor) { failedModel = model }
        listener.onLoadFailed(model, error)
    }

    private fun closeSeparator() {
        separator?.close()
        separator = null
        loadedModel = null
        loadedThreads = 0
    }
}
