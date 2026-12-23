package moe.ouom.neriplayer.kmp.app

import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.stats.report.ListeningReport
import moe.ouom.neriplayer.data.stats.report.ListeningReportRank
import moe.ouom.neriplayer.data.stats.report.ListeningReportRhythm
import moe.ouom.neriplayer.data.stats.report.ListeningReportWindow
import moe.ouom.neriplayer.engine.mcp.ListeningDataEndpoint
import moe.ouom.neriplayer.kmp.library.ListeningRange
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded

/** 让电脑上的 AI 工具查听歌统计。只有用户开着的时候才收连接，每个请求都要带上令牌 */
class ListeningDataServer internal constructor(private val scope: CoroutineScope, private val statistics: ListeningStore) {
    private val gate = Mutex()
    private var endpoint: ListeningDataEndpoint? = null

    /** 同一个网络里别人连得到的地址，没有连上 Wi-Fi 时为空串 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun lanAddress(): String = guarded { ListeningDataEndpoint.lanAddress() }

    /** 返回填进 AI 工具里的地址。[token] 每次请求时再读，换了令牌不用重开 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun start(host: String, port: Int, token: () -> String): String = guarded {
        withContext(Dispatchers.IO) {
            gate.withLock {
                endpoint?.stop()
                endpoint = null
                val opened = ListeningDataEndpoint(host, port, token, ::read)
                opened.start()
                endpoint = opened
                opened.address
            }
        }
    }

    fun stop() {
        // 关闭要等正在回答的请求让开，不占着界面
        scope.launch(Dispatchers.IO) {
            gate.withLock {
                endpoint?.stop()
                endpoint = null
            }
        }
    }

    fun clientConfig(address: String, token: String): String = ListeningDataEndpoint.clientConfig(address, token)

    internal suspend fun read(window: ListeningReportWindow): ListeningReport {
        val range = window.dates?.let { ListeningRange(it.start.toEpochDay(), it.endInclusive.toEpochDay()) }
        val report = statistics.report(range, RANKED)
        return ListeningReport(
            window = window, listenMs = report.totalMs, playCount = report.playCount.toLong(), trackCount = report.songCount.toLong(),
            activeDays = report.activeDays.toLong(), missingBreakdown = statistics.hasUndatedListening(),
            tracks = report.songs.map { ListeningReportRank(it.song.title, it.heardMs, it.playCount.toLong(), it.song.artist) },
            artists = report.artists.map { ListeningReportRank(it.name, it.heardMs, it.playCount.toLong()) },
            rhythm = ListeningReportRhythm(
                report.averageDayMs, report.averagePlayMs, report.weekdays, report.hours, statistics.earliestDay(range)?.let(LocalDate::ofEpochDay)
            )
        )
    }

    companion object {
        const val LOOPBACK: String = ListeningDataEndpoint.LOOPBACK
        const val DEFAULT_PORT: Int = 8765
        private const val RANKED = 10
    }
}
