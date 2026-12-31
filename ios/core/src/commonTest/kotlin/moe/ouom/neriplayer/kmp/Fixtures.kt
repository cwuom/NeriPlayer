package moe.ouom.neriplayer.kmp

import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.playback.AudioEngine
import moe.ouom.neriplayer.kmp.playback.EngineItem
import moe.ouom.neriplayer.kmp.playback.PlaybackDirector
import moe.ouom.neriplayer.kmp.playback.RepeatMode

internal fun song(id: String, durationMs: Long = 200_000, platform: Platform = Platform.NETEASE) =
    Song(platform = platform, id = id, title = "歌 $id", artist = "歌手", durationMs = durationMs)

internal fun songs(count: Int): List<Song> = (1..count).map { song(it.toString()) }

/** 网易云播客的一期，存下来就是这个样子 */
internal fun episode(id: Int): Song = song(id.toString()).copy(artist = "夜航电台", album = "夜航电台")

/** 每个测试用一个独立的临时数据库文件 */
internal expect fun temporaryDatabasePath(): String

internal class FakeHttp(private val answer: (HttpRequest) -> String) : HttpTransport {
    val requests = mutableListOf<HttpRequest>()

    override suspend fun execute(request: HttpRequest): HttpResponse {
        requests += request
        return HttpResponse(200, emptyMap(), emptyMap(), answer(request).encodeToByteArray())
    }
}

/** 不出声也不回报的引擎 */
internal class SilentEngine : AudioEngine {
    override fun prepareForLoad() = Unit
    override fun load(item: EngineItem, startMs: Long, autoplay: Boolean) = Unit
    override fun enqueueNext(item: EngineItem?) = Unit
    override fun skipToEnqueued() = Unit
    override fun play() = Unit
    override fun pause() = Unit
    override fun stop() = Unit
    override fun seek(positionMs: Long) = Unit
    override fun setRate(rate: Float) = Unit
    override fun positionMs(): Long = 0
}

/** 接管了播放器的房间，什么都不做，只数恢复过几次 */
internal class GuestControls : PlaybackDirector {
    var recoveries = 0
    override var recoversWhenIdle = false
    override fun recover() { recoveries++ }
    override fun interrupt() = Unit
    override fun positionMs() = 0L
    override fun play(songs: List<Song>, startIndex: Int, shuffled: Boolean) = Unit
    override fun playNow(song: Song) = Unit
    override fun toggle() = Unit
    override fun resume() = Unit
    override fun pause() = Unit
    override fun step(direction: Int) = Unit
    override fun select(index: Int) = Unit
    override fun seek(positionMs: Long) = Unit
    override fun insertNext(songs: List<Song>) = Unit
    override fun append(songs: List<Song>) = Unit
    override fun move(from: Int, to: Int) = Unit
    override fun moveNext(keys: List<String>) = Unit
    override fun remove(keys: Set<String>) = Unit
    override fun setRepeat(mode: RepeatMode) = Unit
    override fun setShuffled(isOn: Boolean) = Unit
    override fun refresh(songs: List<Song>) = Unit
    override fun sleep() = Unit
}

internal expect fun testEnvironment(name: String): String?

/** 需要外部服务的测试靠环境变量打开。没设就跳过：先记一笔，再返回 null 让测试自己结束 */
internal fun optionalService(name: String): String? =
    testEnvironment(name)?.takeIf { it.isNotBlank() }.also { if (it == null) markSkipped(name) }

/** JVM 的测试报告会写成“跳过”；苹果平台的测试框架没有这个状态，只能在日志里说一声 */
internal expect fun markSkipped(name: String)

/** 用来认出“主线程” */
internal expect fun currentThreadId(): Long

/** 测试里开的房间不往外广播，免得同一个网络里的手机看到 */
internal expect fun keepRoomsPrivate()
