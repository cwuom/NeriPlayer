package moe.ouom.neriplayer.core.player.usb.session

import java.util.concurrent.atomic.AtomicReference
import moe.ouom.neriplayer.core.player.policy.usb.UsbExclusiveRuntimeReportSamplingPolicy

/**
 * 最近一份原生运行报告，以及写 PCM 时各种记录隔多久才做一次
 *
 * 写入线程不拿会话锁，打开、暂停、重配等控制线程也会更新报告，所以每个值都能跨线程读写
 */
internal class PlayerPcmReports(private val elapsedRealtimeMs: () -> Long) {
    private data class Report(val handle: Long = 0L, val text: String = "idle")

    private val latest = AtomicReference(Report())
    @Volatile
    private var lastSampleAtMs = 0L
    @Volatile
    private var lastStateEmitAtMs = 0L
    @Volatile
    private var lastShortWriteLogAtMs = 0L
    @Volatile
    private var lastBackpressureLogAtMs = 0L

    fun remember(handle: Long, report: String) {
        if (handle == 0L || report.isBlank()) return
        latest.set(Report(handle, report))
        lastSampleAtMs = elapsedRealtimeMs()
    }

    fun clear() = latest.set(Report())

    /** 只有同一个会话的报告才算数 */
    fun latestFor(handle: Long): String? = latest.get().takeIf { it.handle == handle && it.text.isNotBlank() }?.text

    fun sampledAt(nowMs: Long) {
        lastSampleAtMs = nowMs
    }

    fun shouldSample(nowMs: Long): Boolean = UsbExclusiveRuntimeReportSamplingPolicy.shouldSampleFullRuntimeReport(
        nowMs = nowMs, lastSampleAtMs = lastSampleAtMs, intervalMs = SAMPLE_INTERVAL_MS
    )

    fun shouldEmitState(nowMs: Long): Boolean = nowMs - lastStateEmitAtMs >= STATE_EMIT_INTERVAL_MS

    fun stateEmittedAt(nowMs: Long) {
        lastStateEmitAtMs = nowMs
    }

    /** 返回 true 就算这次已经记过 */
    fun takeBackpressureLogTurn(nowMs: Long): Boolean {
        if (nowMs - lastBackpressureLogAtMs < BACKPRESSURE_LOG_INTERVAL_MS) return false
        lastBackpressureLogAtMs = nowMs
        return true
    }

    fun takeShortWriteLogTurn(nowMs: Long): Boolean {
        if (nowMs - lastShortWriteLogAtMs < SHORT_WRITE_LOG_INTERVAL_MS) return false
        lastShortWriteLogAtMs = nowMs
        return true
    }

    private companion object {
        const val STATE_EMIT_INTERVAL_MS = 500L
        const val SAMPLE_INTERVAL_MS = 2_000L
        const val BACKPRESSURE_LOG_INTERVAL_MS = 5_000L
        const val SHORT_WRITE_LOG_INTERVAL_MS = 1_000L
    }
}
