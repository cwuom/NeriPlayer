package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.engine.netease.PlayRecord
import moe.ouom.neriplayer.engine.netease.PlayRecordWriter
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.encodeQuery
import moe.ouom.neriplayer.kmp.net.int
import moe.ouom.neriplayer.kmp.net.parseJsonObject
import moe.ouom.neriplayer.kmp.netease.NeteaseCipher
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.kmp.playback.PlaySession
import moe.ouom.neriplayer.kmp.playback.PlaybackOptions
import moe.ouom.neriplayer.kmp.playback.PlaybackWatcher
import moe.ouom.neriplayer.kmp.subsonic.SubsonicApi

/**
 * 把听过的歌记到平台账号上，默认全关。
 *
 * 一件件排队发，失败就算了，绝不影响播放
 */
internal class PlayReporter(
    scope: CoroutineScope,
    private val http: HttpTransport,
    private val netease: NeteaseTransport,
    private val bili: BiliApi,
    private val servers: SubsonicApi,
    private val deviceName: String,
    private val now: () -> Long,
    /** 现在登录的是谁 */
    private val accountOf: (Platform) -> String?,
    private val options: () -> PlaybackOptions
) : PlaybackWatcher {
    private val writer = PlayRecordWriter(now)
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** 这一次收听里上次告诉哔哩哔哩时已经听了多久 */
    private var reportedMs = 0f
    private var reportedSession: PlaySession? = null

    /** 这一次收听开始时登录的是谁。听到一半换了账号，剩下的不能算到新账号头上 */
    private var listener: Pair<PlaySession, String?>? = null

    init {
        scope.launch(Dispatchers.Default) {
            for (job in queue) {
                try {
                    job()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // 上报失败不重试，也不打扰用户
                }
            }
        }
    }

    override fun onHeard(session: PlaySession) {
        if (listener?.first !== session) listener = session to accountOf(session.song.platform)
        if (session.song.platform != Platform.BILIBILI || !options().reportsBilibili) return
        if (reportedSession !== session) {
            reportedSession = session
            reportedMs = 0f
        }
        if (session.heardMs - reportedMs < PROGRESS_EVERY_MS) return
        reportedMs = session.heardMs
        reportProgress(session, session.positionMs)
    }

    override fun onPaused(session: PlaySession) {
        if (session.song.platform == Platform.BILIBILI && options().reportsBilibili && session.heardMs > 0) {
            reportedMs = session.heardMs
            reportProgress(session, session.positionMs)
        }
    }

    override fun onFinished(session: PlaySession, completed: Boolean) {
        val wanted = options()
        when (session.song.platform) {
            Platform.BILIBILI -> if (wanted.reportsBilibili && session.heardMs > 0) reportProgress(session, if (completed) FINISHED else session.positionMs)
            Platform.NETEASE -> if (wanted.reportsNetease && session.counts(completed)) reportNetease(session, completed)
            Platform.SUBSONIC -> if (wanted.reportsServers && !session.song.isStation && session.counts(completed)) {
                val song = session.song
                val startedAt = session.startedAtMs
                queue.trySend { servers.scrobble(song, startedAt) }
            }
            else -> Unit
        }
    }

    /** 听满 30 秒，或者短歌听完了且真听了一半以上 */
    private fun PlaySession.counts(completed: Boolean): Boolean =
        heardMs >= COUNTED_AFTER_MS || (completed && heardMs >= durationMs / 2 && heardMs > 0)

    private fun reportProgress(session: PlaySession, positionMs: Long) {
        val video = session.stream.videoId ?: return
        val part = session.stream.videoPart
        enqueue(session) { bili.reportProgress(video, part, if (positionMs < 0) -1 else positionMs / 1000) }
    }

    /** 真的要发的时候再看一遍账号，排队的工夫也可能换 */
    private fun enqueue(session: PlaySession, send: suspend () -> Unit) {
        val platform = session.song.platform
        val account = listener?.takeIf { it.first === session }?.second ?: return
        queue.trySend { if (accountOf(platform) == account) send() }
    }

    private fun reportNetease(session: PlaySession, completed: Boolean) {
        val id = session.song.id.toLongOrNull() ?: return
        val record = PlayRecord(id, (session.heardMs / 1000).toLong(), session.durationMs / 1000, completed)
        enqueue(session) { uploadNetease(record) }
    }

    private suspend fun uploadNetease(record: PlayRecord) {
        val cookies = netease.sessionCookies() ?: return
        writer.namingRequest(cookies, deviceName)?.let { naming ->
            val path = "/" + naming.url.substringAfter("://").substringAfter('/')
            val accepted = runCatchingReport {
                val form = encodeQuery(NeteaseCipher.eapi(path, naming.json)).encodeToByteArray()
                val response = http.execute(HttpRequest(naming.url, "POST", naming.headers + FORM, form))
                parseJsonObject(response.text()).int("code") == 200
            } ?: false
            writer.recordNaming(cookies, deviceName, accepted)
        }
        for (upload in writer.uploads(record, cookies, deviceName)) {
            val boundary = "----NeriPlayer${Random.nextLong().toULong().toString(16)}"
            val head = "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${upload.fileName}\"\r\n" +
                "Content-Type: multipart/form-data\r\n\r\n"
            val body = head.encodeToByteArray() + upload.payload + "\r\n--$boundary--\r\n".encodeToByteArray()
            val headers = upload.headers + ("Content-Type" to "multipart/form-data; boundary=$boundary")
            val response = http.execute(HttpRequest(PlayRecordWriter.UPLOAD_URL, "POST", headers, body))
            if (!upload.isAccepted(response.text())) return
        }
    }

    private suspend fun <T> runCatchingReport(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        null
    }

    private companion object {
        const val PROGRESS_EVERY_MS = 15_000f
        const val COUNTED_AFTER_MS = 30_000f
        const val FINISHED = -1L
        val FORM = mapOf("Content-Type" to "application/x-www-form-urlencoded")
    }
}
