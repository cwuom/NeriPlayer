package moe.ouom.neriplayer.core.player.lifecycle.engine

import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger

private const val SAMPLE_MS = 500L
private const val MIN_SAMPLE_INTERVAL_MS = 30_000L
private const val OTHER_THREADS = 4

// 线程名最多 15 个字符，后面的会被系统截掉
private val PLAYBACK_THREADS = listOf("ExoPlayer:", "MediaCodec_")
private const val NANOS_PER_MILLI = 1_000_000L

/** [runNs] 是真正在跑的时间，[waitNs] 是想跑却没排上 CPU 的时间 */
internal data class ThreadCpuTime(val runNs: Long, val waitNs: Long)

private class ThreadUse(val tid: String, val name: String, val time: ThreadCpuTime)

/**
 * 断音时记下各线程半秒里跑了多久、排队等了多久
 *
 * 跑满了是 CPU 太慢，等得久是被别的程序或系统限制挤占，两样都少就是在等别的服务，三种要分别处理
 */
internal class PlaybackThreadLoad(
    private val scope: () -> CoroutineScope,
    private val elapsedRealtimeMs: () -> Long,
    private val processDir: File = File("/proc/self"),
    private val enabled: () -> Boolean = { NPLogger.isFileLoggingEnabled },
    private val report: (String) -> Unit = { NPLogger.w("NERI-PlaybackDecoder", it) }
) {
    private var lastSampleAtMs: Long? = null

    fun sample() {
        val now = elapsedRealtimeMs()
        if (!enabled() || lastSampleAtMs?.let { now - it < MIN_SAMPLE_INTERVAL_MS } == true) return
        lastSampleAtMs = now
        scope().launch {
            val before = readThreads()
            val startedAtMs = elapsedRealtimeMs()
            delay(SAMPLE_MS)
            report(describe(before, readThreads(), elapsedRealtimeMs() - startedAtMs))
        }
    }

    internal fun readThreads(): Map<String, ThreadCpuTime> =
        File(processDir, "task").list().orEmpty().mapNotNull { tid ->
            parseSchedStat(read("task/$tid/schedstat"))?.let { tid to it }
        }.toMap()

    internal fun describe(
        before: Map<String, ThreadCpuTime>,
        after: Map<String, ThreadCpuTime>,
        elapsedMs: Long
    ): String {
        val used = after.mapNotNull { (tid, now) ->
            before[tid]?.let {
                ThreadUse(tid, read("task/$tid/comm").trim(), ThreadCpuTime(now.runNs - it.runNs, now.waitNs - it.waitNs))
            }
        }.sortedByDescending { it.time.runNs + it.time.waitNs }
        // 播放线程在等别的服务时两样都很少，正是最该看到的，不能被忙的线程挤掉
        val (playback, others) = used.partition { use -> PLAYBACK_THREADS.any(use.name::startsWith) }
        val threads = playback.map { "${it.describe()} ${limitsOf("task/${it.tid}/")}" } +
            others.take(OTHER_THREADS).map { it.describe() }
        return "playback thread load: elapsedMs=$elapsedMs, main=(${limitsOf("")}), " +
            "threadsMs=${threads.joinToString(prefix = "[", postfix = "]")}"
    }

    private fun ThreadUse.describe() = "$name/$tid run=${time.runNs.toMillis()} wait=${time.waitNs.toMillis()}"

    // 系统可以给每个线程分别设限，主线程的限制不代表播放线程
    private fun limitsOf(owner: String) = "group=${schedulingGroup(owner)} cpus=${allowedCpus(owner)}"

    private fun schedulingGroup(owner: String): String = read("${owner}cgroup").lineSequence()
        // 旧系统按 cpu、cpuset 分行写，新系统只有一行 0::/路径
        .filter { line -> line.substringAfter(':').let { it.startsWith("cpu") || it.startsWith(":/") } }
        .joinToString("|") { it.substringAfter(':') }

    private fun allowedCpus(owner: String): String = read("${owner}status").lineSequence()
        .firstOrNull { it.startsWith("Cpus_allowed_list:") }?.substringAfter(':')?.trim().orEmpty()

    // 线程随时会退出，有的系统也不给读，读不到就少记一项
    private fun read(path: String): String = try {
        File(processDir, path).readText()
    } catch (_: IOException) {
        ""
    }
}

internal fun parseSchedStat(text: String): ThreadCpuTime? {
    val fields = text.trim().split(' ')
    val run = fields.getOrNull(0)?.toLongOrNull() ?: return null
    val wait = fields.getOrNull(1)?.toLongOrNull() ?: return null
    return ThreadCpuTime(run, wait)
}

private fun Long.toMillis(): String = String.format(Locale.ROOT, "%.1f", toDouble() / NANOS_PER_MILLI)
