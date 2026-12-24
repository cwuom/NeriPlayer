package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.bilibili.SponsorBlock
import moe.ouom.neriplayer.kmp.library.SkipRange
import moe.ouom.neriplayer.kmp.library.VideoSkips
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.playback.ListeningSession
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.PlaybackJournal
import moe.ouom.neriplayer.kmp.playback.PlayerController

@OptIn(ExperimentalCoroutinesApi::class)
class VideoSkipsTest {
    private var time = 1_790_000_000_000L
    private val video = song("BV1xx411c7mD", durationMs = 200_000, platform = Platform.BILIBILI).copy(partId = 7)

    private object NoJournal : PlaybackJournal {
        override suspend fun recordPlay(song: Song) = Unit
        override suspend fun recordListening(song: Song, heardMs: Long, session: ListeningSession) = Unit
        override suspend fun save(name: String, value: String?) = Unit
        override suspend fun load(name: String): String? = null
        override suspend fun rememberPosition(song: Song, positionMs: Long) = Unit
        override suspend fun rememberedPosition(song: Song): Long = 0L
    }

    private class Setup(scope: TestScope, val device: Device, stream: ResolvedStream, findPart: suspend (Song) -> Long) {
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val player: PlayerController by lazy {
            PlayerController(source = { _, _ -> stream }, journal = NoJournal, dispatcher = dispatcher, skips = skips.source)
        }
        val skips: VideoSkips = VideoSkips(device.context, SponsorBlock(FakeHttp { "[]" }), findPart, dispatcher) { player }
    }

    private fun stream(id: String? = video.id, part: Long = 7) = ResolvedStream(url = "https://example.com/v", cacheKey = "v", videoId = id, videoPart = part)

    private fun TestScope.setup(
        device: Device, stream: ResolvedStream = stream(), playing: Song = video, findPart: suspend (Song) -> Long = { error("不该去查") }
    ) = Setup(this, device, stream, findPart).also {
        it.player.attach(SilentEngine())
        it.player.play(listOf(playing), 0, shuffle = false)
        runCurrent()
    }

    @Test
    fun overlappingPartsAreJoinedAndOtherDevicesGetThem() = runTest {
        val phone = setup(Device("手机") { time++ })
        assertEquals(
            listOf(SkipRange(0, 15_000), SkipRange(180_000, 200_000)),
            phone.skips.save(video, listOf(SkipRange(180_000, 260_000), SkipRange(5_000, 15_000), SkipRange(0, 6_000)))
        )
        val tablet = setup(Device("平板") { time++ })
        assertTrue(tablet.skips.saved(video).isEmpty())
        phone.device.sync.snapshot().use { assertTrue(tablet.device.sync.apply(it, true, tablet.device.sync.mutationVersion())) }
        assertEquals(phone.skips.saved(video), tablet.skips.saved(video))

        // 在平板上删掉，手机也跟着没有
        assertTrue(tablet.skips.save(video, emptyList()).isEmpty())
        tablet.device.sync.snapshot().use { assertTrue(phone.device.sync.apply(it, true, phone.device.sync.mutationVersion())) }
        assertTrue(phone.skips.saved(video).isEmpty())
        listOf(phone, tablet).forEach { it.player.close() }
    }

    @Test
    fun ownPartsWorkOfflineAndOnlyForTheirPart() = runTest {
        val device = Device("手机") { time++ }
        val online = setup(device)
        online.skips.save(video, listOf(SkipRange(1_000, 4_000)))
        // 下载好的文件没有在线编号，靠歌曲自己的编号认
        val offline = setup(device, stream(id = null, part = 0))
        assertEquals(listOf(SkipRange(1_000, 4_000)), offline.skips.saved(video))
        assertEquals(listOf(1_000L to 4_000L), offline.skips.source.segments(video, stream(id = null, part = 0), 200_000, false).map { it.startMs to it.endMs })
        assertTrue(offline.skips.source.segments(video, stream(part = 8), 200_000, false).isEmpty())
        listOf(online, offline).forEach { it.player.close() }
    }

    @Test
    fun songsWithoutAPartNumberLookItUpOnce() = runTest {
        val plain = video.copy(partId = 0)
        var asked = 0
        val offline = stream(id = null, part = 0)
        val phone = setup(Device("手机") { time++ }, offline, plain) { asked++; 7 }
        assertEquals(listOf(SkipRange(1_000, 4_000)), phone.skips.save(plain, listOf(SkipRange(1_000, 4_000))))
        // 同一个视频另一 P 也划过，得分得清
        phone.skips.save(video.copy(id = video.id, partId = 8), listOf(SkipRange(9_000, 12_000)))
        assertEquals(listOf(SkipRange(1_000, 4_000)), phone.skips.saved(plain))
        assertEquals(listOf(1_000L), phone.skips.source.segments(plain, offline, 200_000, false).map { it.startMs })
        assertEquals(1, asked)
        phone.player.close()
    }

    @Test
    fun unknownPartIsAnErrorInsteadOfAnEmptyList() = runTest {
        val plain = video.copy(partId = 0)
        val device = Device("手机") { time++ }
        val phone = setup(device, stream(id = null, part = 0), plain) { throw NeriException(ErrorKind.OFFLINE, "offline") }
        assertFailsWith<NeriException> { phone.skips.saved(plain) }
        assertFailsWith<NeriException> { phone.skips.save(plain, listOf(SkipRange(1_000, 4_000))) }
        // 只划过一条时不联网也认得出来
        phone.skips.save(video, listOf(SkipRange(1_000, 4_000)))
        assertEquals(listOf(SkipRange(1_000, 4_000)), phone.skips.saved(plain))
        phone.player.close()
    }
}
