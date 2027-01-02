package moe.ouom.neriplayer.kmp

import android.os.SystemClock
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.engine.lan.LanRooms
import moe.ouom.neriplayer.kmp.app.LanPhase
import moe.ouom.neriplayer.kmp.app.LanRules
import moe.ouom.neriplayer.kmp.app.LanState
import moe.ouom.neriplayer.kmp.app.LanTogether
import moe.ouom.neriplayer.kmp.lan.LanAudioFile
import moe.ouom.neriplayer.kmp.lan.LanOutput
import moe.ouom.neriplayer.kmp.lan.LanOutputListener
import moe.ouom.neriplayer.kmp.lan.LanPlatform
import moe.ouom.neriplayer.kmp.lan.LanPlayer
import moe.ouom.neriplayer.kmp.lan.LanSound
import moe.ouom.neriplayer.kmp.library.ROOM_COVERS
import moe.ouom.neriplayer.kmp.lyrics.LyricLine
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.lyrics.Lyrics
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.createPlatformHttpTransport
import moe.ouom.neriplayer.kmp.playback.ListeningSession
import moe.ouom.neriplayer.kmp.playback.PlaybackJournal
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.RepeatMode

/** 两台“设备”在本机上真连一次，走的是真的房间、真的媒体服务器，只有出声是假的 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
class LanTogetherTest {
    private val main = newSingleThreadContext("lan-main")
    private val sessionMain = SessionMain(main)
    private val http = createPlatformHttpTransport()
    private val mainThread = runBlocking(main) { currentThreadId() }

    @BeforeTest
    fun prepare() {
        Dispatchers.setMain(sessionMain)
        keepRoomsPrivate()
    }

    @AfterTest
    fun finish() {
        try {
            assertEquals(emptyList(), runBlocking { sessionMain.stopJobs() }, "房间的任务没有停下来")
        } finally {
            Dispatchers.resetMain()
        }
    }

    /**
     * 会话的任务都在 Dispatchers.Main 上，作用域是它自己的，外面等不到。派到这里时记下来，收尾时让它们都结束。
     * 退出房间以后还可能有文件或网络操作没做完，做完了要回主线程，那时主线程已经换掉就会抛异常，算到后面的测试头上
     */
    private class SessionMain(private val thread: CoroutineDispatcher) : CoroutineDispatcher() {
        private val jobs = MutableStateFlow(emptySet<Job>())

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            context[Job]?.let { job -> jobs.update { known -> known.filterNot { it.isCompleted }.toSet() + job } }
            thread.dispatch(context, block)
        }

        /** 取消以后等到真的结束，正在关的服务器会先关完。等不到就返回还在跑的 */
        suspend fun stopJobs(): List<Job> {
            withTimeoutOrNull(10.seconds) { while (running().isNotEmpty()) running().onEach { it.cancel() }.joinAll() }
            return running()
        }

        private fun running() = jobs.value.filterNot { it.isCompleted }
    }

    /** 按时钟走的播放器。成员会真的去房主那里把整份声音取回来 */
    private inner class ClockOutput(private val scope: CoroutineScope, private val durationMs: Long, private val listener: LanOutputListener) : LanOutput {
        private var base = 0.0
        private var since: Long? = null
        private var rate = 1f
        private var running: Job? = null
        val sounds = mutableListOf<LanSound>()
        val received = mutableListOf<ByteArray>()
        var loudness = 1f
        var isBroken = false

        /** 通话中，系统不让出声 */
        var isInCall = false

        /** 不为空时，被拒绝的话先压在这里，由测试决定什么时候传到 */
        var heldRefusals: MutableList<() -> Unit>? = null

        /** 又压住一句时叫一次 */
        var onRefusalHeld: () -> Unit = {}

        /** 这份的地址过期了，装不上 */
        var expired: LanAudioFile? = null

        /** 定位要多久，出声以后多久才说自己在放 */
        var cueMs = 15L
        var reportsLateMs = 0L

        /** 忙不过来的机器不会准点出声 */
        var startsLateMs = 0L

        /** 开始过几次 */
        var starts = 0
            private set

        /** 进度为 0 的那一刻在时钟上的位置，两台设备一样就是齐的。按此刻的进度算，起步差一点、后来追上的也看得出来 */
        val zeroAt: Double?
            get() = since?.let { at ->
                val now = SystemClock.elapsedRealtime()
                if (now < at) at - base else now - exactPositionMs()
            }

        /** 让不让出声是问的那一刻定的，答复可能过一会儿才到 */
        private fun refuse(onReady: (String?) -> Unit) {
            val answer = { onReady("AUDIO_SUSPENDED") }
            val held = heldRefusals ?: return answer()
            held += answer
            onRefusalHeld()
        }

        override fun load(sound: LanSound, positionMs: Long, onReady: (String?) -> Unit) {
            pause()
            if (isInCall) return refuse(onReady)
            if (sound.file != null && sound.file === expired) return onReady("LOCAL_TRANSFER")
            sounds += sound
            scope.launch {
                if (sound.file == null) received += http.execute(HttpRequest(sound.url, headers = mapOf("Authorization" to "Bearer ${sound.token}"))).body
                else assertTrue(checkNotNull(sound.file).available(0) > 0)
                base = positionMs.toDouble()
                onReady(null)
            }
        }

        override fun cue(positionMs: Long, onReady: (String?) -> Unit) {
            pause()
            base = positionMs.toDouble()
            if (isInCall) return refuse(onReady)
            if (expired != null && sounds.last().file === expired) return onReady("LOCAL_TRANSFER")
            scope.launch {
                delay(cueMs)
                onReady(null)
            }
        }

        override fun start(positionMs: Long, delayMs: Long) {
            running?.cancel()
            if (isBroken) return
            base = positionMs.toDouble()
            rate = 1f
            val at = SystemClock.elapsedRealtime() + delayMs + startsLateMs
            since = at
            starts++
            running = scope.launch {
                delay(delayMs + durationMs - positionMs)
                pause()
                listener.onOutputEnded()
            }
        }

        override fun pause() {
            base = exactPositionMs()
            since = null
            running?.cancel()
        }

        override fun clear() { pause(); base = 0.0 }
        override fun close() = pause()
        override fun setRate(rate: Float) {
            base = exactPositionMs()
            if (since != null) since = SystemClock.elapsedRealtime()
            this.rate = rate
        }
        override fun setGain(gain: Float) { loudness = gain }
        override fun isPlaying(): Boolean = since?.let { SystemClock.elapsedRealtime() >= it + reportsLateMs } == true
        override fun exactPositionMs(): Double = base + (since?.let { (SystemClock.elapsedRealtime() - it).coerceAtLeast(0) * rate } ?: 0f)
        override fun bufferedMs(): Long = durationMs
        override fun durationMs(): Long = durationMs

        fun stall() {
            pause()
            listener.onOutputStalled()
        }
    }

    private object Journal : PlaybackJournal {
        override suspend fun recordPlay(song: Song) = Unit
        override suspend fun recordListening(song: Song, heardMs: Long, session: ListeningSession) = Unit
        override suspend fun save(name: String, value: String?) = Unit
        override suspend fun load(name: String): String? = null
    }

    private inner class Phone(val name: String, private val durationMs: Long) : LanPlatform {
        val scope = CoroutineScope(SupervisorJob() + main)
        private val folder = File(temporaryDatabasePath() + "-lan").also { it.mkdirs() }
        val player = PlayerController({ song, _ -> resolve(song) }, Journal, main).also { it.attach(SilentEngine()) }
        var output: ClockOutput? = null
        var isInCloud = false
        var mimeType = "audio/mpeg"
        /** 给真的设备听的，要是能放的文件 */
        var audio: File? = null
        val opened = mutableListOf<String>()
        /** 房主找一首歌要等到它完成 */
        var openGate: Job? = null
        val covers = File(folder, ROOM_COVERS)
        val library = Device(name) { 1_790_000_000_000L }.library
        /** 界面那边的能力只能在主线程用，从别处来的在应用里会直接崩溃 */
        val strays = mutableListOf<String>()
        val together: LanTogether = LanTogether(
            scope, player, library, resolve = ::resolve,
            loadLyrics = { song, _ -> Lyrics(listOf(LyricLine("第一句 ${song.id}", 1_000, 3_000, translation = "first")), isSynced = true) },
            isInCloudRoom = { isInCloud }, deviceName = name, coverDirectory = covers
        ) {}
        var state = LanState()

        /** 出现过的提示，一闪而过的也算 */
        val problems = mutableSetOf<String>()

        init {
            together.attach(this)
            together.observe {
                state = it
                it.problem?.let(problems::add)
            }
        }

        private fun resolve(song: Song) = ResolvedStream(url = "https://example.invalid/${song.id}", cacheKey = song.key)

        private fun onMain(what: String) { if (currentThreadId() != mainThread) strays += what }

        override fun createOutput(listener: LanOutputListener): LanOutput = ClockOutput(scope, durationMs, listener).also { output = it }

        override fun open(stream: ResolvedStream, onOpened: (LanAudioFile?, String?) -> Unit) {
            onMain("open")
            opened += stream.cacheKey
            val file = File(folder, "${opened.size}.mp3").also { it.writeBytes(audio?.readBytes() ?: content(stream.cacheKey)) }
            val type = mimeType
            val sound = object : LanAudioFile {
                override val path = file.path
                override val mimeType = type
                override val lengthBytes = file.length()
                override fun available(offset: Long): Long = lengthBytes - offset
                override fun close() { file.delete() }
            }
            val gate = openGate ?: return onOpened(sound, null)
            scope.launch {
                gate.join()
                onOpened(sound, null)
            }
        }

        override fun cover(reference: String, pixels: Int, onReady: (String?) -> Unit) {
            onMain("cover")
            val file = File(folder, "cover-${reference.length}.png").also { it.writeBytes(PNG) }
            onReady(file.path)
        }

        override fun lyrics(song: Song, onReady: (LyricTexts?) -> Unit) {
            onMain("lyrics")
            onReady(null)
        }

        suspend fun <T> act(block: suspend () -> T): T = withContext(main) { block() }
        val song get() = player.current.song?.id
        /** 房主设备上的文件到了别人那里编号会换，歌名不变 */
        val title get() = player.current.song?.title
        val status get() = player.current.status
        val queue get() = player.current.queue.songs.map { it.id }

        suspend fun waitUntil(what: String, seconds: Int = 15, done: () -> Boolean) {
            val reached = withTimeoutOrNull(seconds.seconds) {
                while (!act { done() }) delay(20)
                true
            }
            assertTrue(reached == true, "$name 等不到：$what（现在 $song $status ${act { player.positionMs() }} ms，$state）")
        }
    }

    private fun content(key: String) = ByteArray(SIZE) { (it * 31 + key.hashCode()).toByte() }

    private fun rooms(durationMs: Long = 200_000, songs: List<Song> = songs(4), block: suspend (Phone, Phone) -> Unit) = runBlocking {
        val host = Phone("房主", durationMs)
        val guest = Phone("成员", durationMs)
        try {
            host.act { host.player.play(songs, 1, shuffle = false) }
            guest.act { guest.player.play(listOf(song("99")), 0, shuffle = false) }
            block(host, guest)
        } finally {
            for (phone in listOf(guest, host)) {
                phone.act { phone.together.leave() }
                phone.waitUntil("退出") { !phone.state.isActive }
                phone.player.close()
                phone.scope.cancel()
                assertEquals(emptyList(), phone.strays)
            }
        }
    }

    private suspend fun open(host: Phone) {
        host.act { host.together.host("Alice") }
        host.waitUntil("房间开好") { host.state.isSynced }
    }

    private suspend fun connect(host: Phone, guest: Phone) {
        open(host)
        guest.act { guest.together.join("127.0.0.1:${host.state.address.substringAfterLast(':')}", "Bob") }
        guest.waitUntil("进房间") { guest.state.isSynced && guest.state.people.size == 2 }
    }

    /** 走进一台真的设备开的房间，`NERI_LAN_ROOM` 是它屏幕上的地址和端口 */
    @Test
    fun visitsARealDevice() = runBlocking {
        val address = optionalService("NERI_LAN_ROOM") ?: return@runBlocking
        val guest = Phone("访客", 200_000)
        guest.act { guest.together.join(address, "Visitor") }
        guest.waitUntil("进房间") { guest.state.isSynced && guest.state.people.size > 1 }
        guest.waitUntil("一起出声") { guest.status == PlaybackStatus.PLAYING }
        println("playing ${guest.act { guest.player.current.song?.title }}, received ${guest.output?.received?.last()?.size} bytes, rtt ${guest.state.rttMs} ms")
        guest.act { guest.player.togglePlay() }
        guest.waitUntil("一起停下") { guest.status == PlaybackStatus.PAUSED && !guest.state.isPlaying }
        delay(2.seconds)
        guest.act { guest.player.seekTo(60_000) }
        guest.act { guest.player.togglePlay() }
        guest.waitUntil("从新的位置接着放") { guest.status == PlaybackStatus.PLAYING && guest.player.positionMs() > 60_000 }
        delay(5.seconds)
        println("position ${guest.act { guest.player.positionMs() }} ms, ${guest.state}")
        guest.act { guest.together.leave() }
        guest.waitUntil("退出") { !guest.state.isActive }
    }

    /** 开一个房间等真的设备进来，`NERI_LAN_AUDIO` 是一首 200 秒的歌 */
    @Test
    fun hostsForARealDevice() = runBlocking {
        val audio = optionalService("NERI_LAN_AUDIO") ?: return@runBlocking
        val host = Phone("主人", 200_000).also { it.audio = File(audio); it.mimeType = "audio/mp4" }
        host.act { host.player.play(songs(3), 0, shuffle = false) }
        open(host)
        println("join ${host.state.address}")
        host.waitUntil("有人来", seconds = 60) { host.state.people.size > 1 }
        for (round in 1..2) {
            host.waitUntil("一起出声") { host.status == PlaybackStatus.PLAYING && host.state.readyCount == 2 }
            delay(8.seconds)
            println("round $round: ${host.state}")
            host.act { host.player.next() }
            host.waitUntil("换歌") { !host.state.isPreparing && host.state.songTitle == "歌 ${round + 1}" }
        }
        delay(5.seconds)
        host.act { host.together.leave() }
        host.waitUntil("退出") { !host.state.isActive }
    }

    private suspend fun assertInSync(host: Phone, guest: Phone) {
        for (phone in listOf(host, guest)) phone.waitUntil("一起出声") { host.title == guest.title && phone.status == PlaybackStatus.PLAYING }
        guest.waitUntil("差不到几毫秒") { abs((host.output?.zeroAt ?: 0.0) - (guest.output?.zeroAt ?: 1e9)) < 25 }
    }

    @Test
    fun twoDevicesPlayTheSameAudioAtTheSameMoment() = rooms { host, guest ->
        connect(host, guest)
        assertTrue(host.state.isHost)
        assertEquals(listOf("Alice", "Bob"), host.state.people.map { it.name })
        assertInSync(host, guest)
        assertEquals("2", guest.song)
        assertEquals(listOf("1", "2", "3", "4"), guest.queue)
        // 成员拿到的就是房主手里那一份，自己不用上网找
        assertTrue(guest.opened.isEmpty())
        assertContentEquals(content(song("2").key), guest.output!!.received.last())
        assertNotNull(host.output!!.sounds.last().file)

        host.act { host.player.next() }
        guest.waitUntil("换歌") { guest.song == "3" }
        assertInSync(host, guest)
        assertContentEquals(content(song("3").key), guest.output!!.received.last())

        guest.act { guest.player.pause() }
        host.waitUntil("成员按了暂停") { host.status == PlaybackStatus.PAUSED && guest.status == PlaybackStatus.PAUSED }
        // 拖完马上按播放，这时还在定位；播放器出声也比约好的时刻晚一点才报
        guest.output!!.cueMs = 300
        guest.output!!.reportsLateMs = 60
        guest.act { guest.player.seekTo(120_000) }
        host.waitUntil("成员拖了进度") { host.state.isPreparing && !host.player.current.wantsToPlay }
        host.act { host.player.resume() }
        assertInSync(host, guest)
        assertTrue(guest.act { guest.player.positionMs() } in 119_900..125_000)

        guest.act { guest.together.leave() }
        guest.waitUntil("回到自己的队列") { !guest.state.isActive && guest.queue == listOf("99") && guest.status == PlaybackStatus.PAUSED }
        host.waitUntil("只剩自己") { host.state.people.size == 1 }
        host.act { host.together.leave() }
        host.waitUntil("房主接着用房间的队列") { !host.state.isActive && host.song == "3" && host.queue.size == 4 }
    }

    @Test
    fun queueIsEditedThroughTheRoom() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        guest.act { guest.player.append(listOf(song("7"), song("8"))) }
        host.waitUntil("加到最后") { host.queue == listOf("1", "2", "3", "4", "7", "8") }
        guest.act { guest.player.playNext(listOf(song("5"), song("6"))) }
        host.waitUntil("下一首播放") { host.queue == listOf("1", "2", "5", "6", "3", "4", "7", "8") }
        guest.waitUntil("自己也看到") { guest.queue == host.queue }
        guest.act { guest.player.moveItem(7, 0) }
        assertEquals("8", guest.act { guest.queue.first() }, "松手就该是新的顺序")
        host.waitUntil("拖动") { host.queue.first() == "8" }
        // 连着改两下，第二下发出去时还没收到第一下的结果
        guest.act {
            guest.player.removeItems(listOf(song("8").key, song("7").key))
            guest.player.playNextFromQueue(listOf(song("4").key))
        }
        host.waitUntil("删除，再挪到后面") { host.queue == listOf("1", "2", "4", "5", "6", "3") }
        guest.act { guest.player.setRepeat(RepeatMode.ONE) }
        host.waitUntil("循环") { host.player.current.queue.repeat == RepeatMode.ONE }
        guest.act { guest.player.jumpTo(3) }
        host.waitUntil("点了一首") { host.song == "5" }
        assertInSync(host, guest)
        // 成员手机里的文件别人拿不到
        guest.act { guest.player.append(listOf(song("a.mp3", platform = Platform.LOCAL))) }
        guest.waitUntil("加不了本机歌曲") { guest.state.problem == "QUEUE_SOURCE" }
        assertEquals(6, host.queue.size)
        // 整批里有一首房间不收，其余的照样放进去
        val mixed = listOf(song("30"), song("a.mp3", platform = Platform.LOCAL)) + (31..60).map { song("$it") }
        assertEquals(1, guest.act { guest.player.enqueue(mixed) })
        host.waitUntil("一次加进来") { host.queue.takeLast(31) == (30..60).map { "$it" } }
        guest.act { guest.player.play(listOf(song("20"), song("21")), 1, shuffle = false) }
        host.waitUntil("换了整个队列") { host.queue == listOf("20", "21") && host.song == "21" }
        assertInSync(host, guest)
    }

    @Test
    fun guestsHearFilesTheyDoNotHave() = rooms(songs = listOf(song("专辑/一.mp3", platform = Platform.LOCAL).copy(coverUrl = "neri-cover://1"), song("专辑/二.mp3", platform = Platform.LOCAL))) { host, guest ->
        host.act { host.player.jumpTo(0) }
        connect(host, guest)
        assertInSync(host, guest)
        val borrowed = assertNotNull(guest.player.current.song)
        assertTrue(borrowed.isBorrowed)
        assertEquals("歌 专辑/一.mp3", borrowed.title)
        // 文件在哪不会说出去
        assertFalse("专辑" in borrowed.id)
        guest.waitUntil("封面传过来") { guest.player.current.song?.coverUrl?.startsWith("file://") == true }
        assertContentEquals(PNG, File(guest.player.current.song!!.coverUrl!!.removePrefix("file://")).readBytes())
        guest.waitUntil("歌词传过来") { guest.together.lyrics(borrowed)?.lines?.singleOrNull()?.text == "第一句 专辑/一.mp3" }
        val received = assertNotNull(guest.act { guest.together.lyrics(borrowed) })
        assertEquals("first", received.lines.single().translation)
        // 收到的人都会加上网易云的一秒提前量，这份不是网易云的，房主要先扣掉，两边才会同时换句
        assertEquals(LyricSource.ROOM to -1_000L, received.source to received.offsetMs)
        guest.act { guest.together.leave() }
        guest.waitUntil("不留下别人的歌") { !guest.state.isActive && guest.queue == listOf("99") }
        assertFalse(guest.covers.exists())
    }

    /** 成员的界面一进房就会来要队列里的小封面，这时房主那边是后台线程在应答 */
    @Test
    fun guestsAskTheHostForQueueCovers() = rooms(songs = songs(3).map { it.copy(coverUrl = "https://p1.music.126.net/cover/${it.id}.jpg") }) { host, guest ->
        connect(host, guest)
        val cover = guest.act { guest.together.thumbnail("https://p1.music.126.net/cover/${host.queue.first()}.jpg") }
        assertContentEquals(PNG, File(assertNotNull(cover).removePrefix("file://")).readBytes())
    }

    /** 房间只记得有哪些歌，关掉以后房主还能把随机的顺序还原，也还知道是从哪张歌单来的 */
    @Test
    fun hostKeepsTheOriginalOrderAfterTheRoom() = rooms { host, _ ->
        host.act { host.player.play(songs(6), 2, shuffle = true, playlistId = 7) }
        open(host)
        host.act { host.player.append(listOf(song("20"))) }
        host.waitUntil("加进房间") { "20" in host.queue }
        host.act { host.together.leave() }
        host.waitUntil("关掉房间") { !host.state.isActive }
        val queue = host.act { host.player.current.queue }
        assertEquals(7, queue.playlistId)
        assertTrue(queue.shuffled)
        host.act { host.player.toggleShuffle() }
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "20"), host.queue)
        assertEquals("3", host.song)
    }

    @Test
    fun editedNamesStayInTheRoomAndInTheOwnQueue() = rooms { host, guest ->
        guest.act { guest.player.play(songs(2), 0, shuffle = false) }
        connect(host, guest)
        guest.act { guest.player.updateSong(song("2").copy(title = "改过的名字")) }
        assertEquals("改过的名字", guest.title)
        // 房间再发来一次队列，也不会变回去
        host.act { host.player.append(listOf(song("30"))) }
        guest.waitUntil("新加的歌") { "30" in guest.queue }
        assertEquals("改过的名字", guest.title)
        guest.act { guest.together.leave() }
        guest.waitUntil("回到自己的队列") { !guest.state.isActive && guest.queue == listOf("1", "2") }
        assertEquals("改过的名字", guest.player.current.queue.songs[1].title)
    }

    @Test
    fun savedSettingsSurviveOpeningTheLobbyFirst() = runBlocking {
        val phone = Phone("手机", 200_000)
        phone.library.setValue("lan_together", """{"name":"小明","nudgeMs":120,"rules":{"queue":false}}""")
        phone.act { phone.together.search() }
        assertEquals("小明", phone.act { phone.together.load() })
        phone.waitUntil("上次调好的偏移") { phone.state.nudgeMs == 120 && !phone.state.rules.queue }
        phone.act { phone.together.stopSearching() }
        phone.player.close()
        phone.scope.cancel()
    }

    @Test
    fun everyoneWaitsWhenOneDeviceStalls() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        val before = host.output!!.starts
        guest.act { guest.output!!.stall() }
        guest.waitUntil("重新一起开始") { host.output!!.starts > before && guest.status == PlaybackStatus.PLAYING }
        assertInSync(host, guest)
    }

    @Test
    fun songsFollowOneAnotherUntilTheQueueEnds() = rooms(durationMs = 4_000) { host, guest ->
        connect(host, guest)
        host.waitUntil("放到最后一首", seconds = 40) { host.song == "4" }
        assertInSync(host, guest)
        host.waitUntil("放完停下", seconds = 20) { host.status == PlaybackStatus.PAUSED && guest.status == PlaybackStatus.PAUSED }
        assertEquals("4", guest.song)
    }

    @Test
    fun interruptionRecoveryDoesNotFollowThePlayerIntoOrOutOfARoom() = runTest {
        val director = GuestControls()
        val player = PlayerController({ song, _ -> ResolvedStream(url = "https://example.invalid/song", cacheKey = song.key) }, Journal, StandardTestDispatcher(testScheduler))
        try {
            player.attach(SilentEngine())
            player.play(songs(2), 1, shuffle = false)
            runCurrent()
            player.pause()
            player.takeOver(director)
            player.beginInterruption(wasPlaying = true)
            player.giveBack(restoresQueue = true)
            player.resumeAfterInterruption()
            assertEquals("2", player.current.song?.id)
            assertEquals(PlaybackStatus.PAUSED, player.current.status)

            player.beginInterruption(wasPlaying = true)
            player.takeOver(director)
            player.resumeAfterInterruption()
            assertEquals(0, director.recoveries)
        } finally {
            player.close()
        }
    }

    @Test
    fun guestSleepAtTrackEndDuringACallCancelsRecovery() = runTest {
        val director = GuestControls()
        val player = PlayerController({ _, _ -> error("房间接管了播放") }, Journal, StandardTestDispatcher(testScheduler))
        val platform = object : LanPlatform {
            override fun createOutput(listener: LanOutputListener): LanOutput = error("不需要出声")
            override fun open(stream: ResolvedStream, onOpened: (LanAudioFile?, String?) -> Unit) = Unit
            override fun cover(reference: String, pixels: Int, onReady: (String?) -> Unit) = Unit
            override fun lyrics(song: Song, onReady: (LyricTexts?) -> Unit) = Unit
        }
        val room = LanPlayer(this, player, platform, LanRooms(), { error("不需要音源") }, { null },
            File(temporaryDatabasePath()), { testScheduler.currentTime }) {}
        val reasons = mutableListOf<String>()
        room.watchAudioFailure { reasons += it }
        try {
            player.takeOver(director)
            player.sleepAtTrackEnd()
            player.beginInterruption(wasPlaying = true)
            room.roomTrackEnded(lastInPlaylist = false)
            assertEquals(listOf("SLEEP_TIMER"), reasons)
            assertFalse(player.current.sleepAtTrackEnd)
            player.resumeAfterInterruption()
            assertEquals(0, director.recoveries)
            player.beginInterruption(wasPlaying = true)
            room.roomTrackEnded(lastInPlaylist = false)
            player.resumeAfterInterruption()
            assertEquals(1, director.recoveries)
        } finally {
            player.close()
        }
    }

    /** 来电时没在放的，要不要记着由房间说；通话中按了暂停、拔了耳机，挂断后就不再响 */
    @Test
    fun aCallWhileNothingPlaysIsRememberedOnlyIfTheRoomWantsIt() = runTest {
        val director = GuestControls()
        val player = PlayerController({ _, _ -> error("房间接管了播放") }, Journal, StandardTestDispatcher(testScheduler))
        try {
            player.takeOver(director)
            fun call(during: () -> Unit = {}): Int {
                director.recoveries = 0
                player.beginInterruption(wasPlaying = false)
                during()
                player.resumeAfterInterruption()
                return director.recoveries
            }
            assertEquals(0, call())
            director.recoversWhenIdle = true
            assertEquals(1, call())
            assertEquals(0, call { player.pause() })
            assertEquals(0, call { player.onOutputDisconnected() })
            assertEquals(1, call { director.recoversWhenIdle = false }, "以来电的那一刻为准")
        } finally {
            player.close()
        }
    }

    @Test
    fun phoneCallOnlyStopsOneGuest() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        guest.act { guest.player.onInterrupted() }
        guest.waitUntil("自己停下") { guest.state.isSuspended && guest.status == PlaybackStatus.PAUSED }
        assertEquals(PlaybackStatus.PLAYING, host.status)
        guest.act { guest.player.resumeAfterInterruption() }
        guest.waitUntil("接着跟上") { !guest.state.isSuspended && guest.status == PlaybackStatus.PLAYING }
        assertInSync(host, guest)
    }

    /** 成员在通话，房间在换歌，还没开始放。返回的任务完成以后房主才找到那首歌 */
    private suspend fun prepareDuringACall(host: Phone, guest: Phone): CompletableJob {
        connect(host, guest)
        assertInSync(host, guest)
        guest.act { guest.player.onInterrupted() }
        guest.waitUntil("自己停下") { guest.state.isSuspended }
        val found = Job().also { host.openGate = it }
        host.act { host.player.next() }
        guest.waitUntil("房间在准备") { guest.state.songTitle == "歌 3" && guest.state.isPreparing && !guest.state.isPlaying }
        return found
    }

    /** 通话在这一会儿结束，也要自己接着放，不用再点一下。恢复的只是自己的声音，不需要播放的权限 */
    @Test
    fun aCallThatEndsWhileTheRoomPreparesResumesByItself() = rooms { host, guest ->
        val found = prepareDuringACall(host, guest)
        host.act { host.together.changeRules(LanRules(playPause = false, queue = false, volume = false)) }
        guest.waitUntil("没有权限") { !guest.state.canPlayPause }
        guest.act { guest.player.resumeAfterInterruption() }
        guest.waitUntil("通话结束") { !guest.state.isSuspended }
        found.complete()
        assertInSync(host, guest)
        assertEquals("3", guest.song)
        guest.waitUntil("不再转圈") { !guest.state.isPreparing && guest.state.problem == null }
    }

    /** 通话结束时房主正好按了暂停，成员还不知道。房间要停着 */
    @Test
    fun aCallThatEndsAsTheRoomStopsDoesNotStartItAgain() = rooms { host, guest ->
        val found = prepareDuringACall(host, guest)
        host.act {
            host.player.pause()
            guest.player.resumeAfterInterruption()
        }
        found.complete()
        guest.waitUntil("房间停下") { !guest.state.isPreparing && !guest.state.isSuspended }
        delay(500)
        assertEquals(PlaybackStatus.PAUSED to PlaybackStatus.PAUSED, host.status to guest.status)
        assertFalse(host.state.isPreparing || host.state.isPlaying)
    }

    /** 房间停着的时候，通话结束不能替大家按播放；房主接着放时，自己要跟着响 */
    @Test
    fun aCallThatEndsInAPausedRoomLeavesItPaused() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        // 有权限时误按了播放，房间会响起来；没有权限时会被房主拒绝
        for (mayPlay in listOf(true, false)) {
            host.act { host.together.changeRules(LanRules(playPause = mayPlay, queue = false, volume = false)) }
            guest.waitUntil("权限") { guest.state.canPlayPause == mayPlay }
            guest.act { guest.player.onInterrupted() }
            guest.waitUntil("自己停下") { guest.state.isSuspended }
            host.act { host.player.pause() }
            guest.waitUntil("房间停下") { !guest.state.isPlaying && !guest.state.isPreparing }
            guest.act { guest.player.resumeAfterInterruption() }
            delay(500)
            assertEquals(PlaybackStatus.PAUSED to PlaybackStatus.PAUSED, host.status to guest.status)
            assertFalse(host.state.isPreparing || host.state.isPlaying || guest.state.isSuspended)
            assertNull(guest.state.problem)
            host.act { host.player.resume() }
            assertInSync(host, guest)
        }
    }

    /** 来电时房间停着，系统那边看到的是没有在放 */
    private suspend fun callInAPausedRoom(host: Phone, guest: Phone) {
        if (!host.state.isActive) connect(host, guest)
        assertInSync(host, guest)
        host.act { host.player.pause() }
        guest.waitUntil("停下") { guest.status == PlaybackStatus.PAUSED && !guest.state.isPlaying }
        guest.output!!.isInCall = true
        guest.act { guest.player.beginInterruption(wasPlaying = false) }
    }

    /** 通话中房主才按了播放 */
    private suspend fun startDuringACall(host: Phone, guest: Phone, beforeStart: () -> Unit = {}) {
        callInAPausedRoom(host, guest)
        beforeStart()
        host.act { host.player.resume() }
    }

    /** [late] 是压着没送到的拒绝，挂断后马上送到，赶在房主的新安排前面 */
    private suspend fun endCall(guest: Phone, late: List<() -> Unit> = emptyList()) = guest.act {
        guest.output!!.isInCall = false
        guest.player.resumeAfterInterruption()
        late.forEach { it() }
    }

    @Test
    fun aGuestLeftOutDuringACallComesBackByItself() = rooms { host, guest ->
        startDuringACall(host, guest)
        guest.waitUntil("自己没算上") { guest.state.isSuspended }
        host.waitUntil("房主接着放") { host.status == PlaybackStatus.PLAYING }
        endCall(guest)
        assertInSync(host, guest)
        assertNull(guest.state.problem)
    }

    /** 别人还在准备，自己还不知道这次没算上，通话就结束了 */
    @Test
    fun aCallThatEndsBeforeTheOthersStartedIsNotMissed() = rooms { host, guest ->
        startDuringACall(host, guest) { host.output!!.cueMs = 3_000 }
        guest.waitUntil("系统不让出声") { guest.state.problem == "AUDIO_SUSPENDED" }
        // 原因可能被别的提示盖掉，这里是一首别人拿不到的歌
        guest.act { guest.player.append(listOf(song("a.mp3", platform = Platform.LOCAL))) }
        guest.waitUntil("换了提示") { guest.state.problem == "QUEUE_SOURCE" }
        assertFalse(guest.state.isSuspended)
        endCall(guest)
        host.output!!.cueMs = 15
        assertInSync(host, guest)
        assertNull(guest.state.problem)
    }

    /** 通话中房主拖了进度，那次准备没算上自己。挂断后还没准备完，房主就按了播放 */
    @Test
    fun aCallThatEndsWhileAPausedRoomPreparesIsNotMissed() = rooms { host, guest ->
        callInAPausedRoom(host, guest)
        host.output!!.cueMs = 3_000
        host.act { host.player.seekTo(60_000) }
        guest.waitUntil("系统不让出声") { guest.state.problem == "AUDIO_SUSPENDED" }
        endCall(guest)
        host.act { host.player.resume() }
        host.output!!.cueMs = 15
        assertInSync(host, guest)
        assertNull(guest.state.problem)
    }

    /** 系统说不让出声，话还没传到，通话就结束了 */
    @Test
    fun aRefusalThatArrivesAfterTheCallDoesNotSilenceTheGuest() = rooms { host, guest ->
        val refusals = mutableListOf<() -> Unit>()
        startDuringACall(host, guest) { guest.output!!.heldRefusals = refusals }
        guest.waitUntil("系统不让出声") { refusals.isNotEmpty() }
        assertNull(guest.state.problem)
        endCall(guest, refusals)
        assertInSync(host, guest)
        assertNull(guest.state.problem)
    }

    /**
     * 刚挂断又来一通，再问的那句也被拒绝，而且也是挂断以后才传到。
     * 记成没有声音的话，路上还有一条旧的暂停状态时又会静音
     */
    @Test
    fun aRefusalThatArrivesAfterASecondCallDoesNotSilenceTheGuestEither() = rooms { host, guest ->
        val refusals = mutableListOf<() -> Unit>()
        startDuringACall(host, guest) { guest.output!!.heldRefusals = refusals }
        guest.waitUntil("系统不让出声") { refusals.isNotEmpty() }
        val output = guest.output!!
        var calls = 1
        fun hangUp() {
            output.isInCall = false
            guest.player.resumeAfterInterruption()
        }
        guest.act {
            output.onRefusalHeld = {
                output.onRefusalHeld = {}
                calls++
                hangUp()
                refusals.last()()
            }
            hangUp()
            output.isInCall = true
            guest.player.onInterrupted()
            refusals.toList().forEach { it() }
        }
        guest.waitUntil("第二通也挂断了") { calls == 2 }
        assertInSync(host, guest)
        guest.waitUntil("没有留下提示") { !guest.state.isSuspended && guest.state.problem == null }
        assertFalse("AUDIO_SUSPENDED" in guest.act { guest.problems.toSet() })
    }

    /** 换歌时来了电话，系统不让装。这句话也是通话结束以后才传到，迟到的拒绝不能再让自己静音 */
    @Test
    fun aLoadRefusedDuringTheCallIsForgottenAfterIt() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        val refusals = mutableListOf<() -> Unit>().also { guest.output!!.heldRefusals = it }
        guest.output!!.isInCall = true
        host.act { host.player.next() }
        guest.waitUntil("系统不让装") { refusals.isNotEmpty() }
        guest.act { guest.player.onInterrupted() }
        guest.waitUntil("自己停下") { guest.state.isSuspended }
        endCall(guest, refusals)
        assertInSync(host, guest)
        assertEquals("3", guest.song)
        guest.waitUntil("没有留下提示") { !guest.state.isSuspended && guest.state.problem == null }
    }

    /** 停着的房间接了个电话，什么都没错过，挂断后也什么都不做 */
    @Test
    fun aCallInAPausedRoomDoesNotStartIt() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        host.act { host.player.pause() }
        for (phone in listOf(host, guest)) phone.waitUntil("停下") { phone.status == PlaybackStatus.PAUSED && !phone.state.isPlaying }
        host.output!!.cueMs = 1_000
        for ((phone, positionMs) in listOf(guest to 60_000L, host to 90_000L)) {
            // 拖一下进度，房间在准备，但不是要放。房主一接电话准备就作废，所以两边都看到了才来电话
            host.act { host.player.seekTo(positionMs) }
            for (each in listOf(host, guest)) each.waitUntil("在准备") { each.state.isPreparing }
            phone.act { phone.player.beginInterruption(wasPlaying = false) }
            phone.waitUntil("自己停下") { phone.state.isSuspended }
            phone.act { phone.player.resumeAfterInterruption() }
            delay(500)
            for (each in listOf(host, guest)) each.waitUntil("准备好了") { !each.state.isPreparing }
            delay(300)
            assertEquals(PlaybackStatus.PAUSED to PlaybackStatus.PAUSED, host.status to guest.status)
            assertFalse(host.state.isPlaying || guest.state.isSuspended)
            assertNull(guest.state.problem)
        }
    }

    /** 拔了耳机以后又来电话，挂断时不能从扬声器里响起来 */
    @Test
    fun aCallDoesNotUndoUnpluggedHeadphones() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        guest.act { guest.player.onOutputDisconnected() }
        guest.waitUntil("自己停下") { guest.state.isSuspended }
        guest.act {
            guest.player.beginInterruption(wasPlaying = false)
            guest.player.resumeAfterInterruption()
        }
        delay(500)
        assertTrue(guest.state.isSuspended)
        assertEquals(PlaybackStatus.PLAYING to PlaybackStatus.PAUSED, host.status to guest.status)
    }

    /** 歌早就在手上，只是出不了声。别人照常放，自己通话结束后按一下就回来 */
    @Test
    fun aCallThatBeganInAPausedRoomDoesNotStopTheOthers() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        host.act { host.player.pause() }
        guest.waitUntil("停下") { guest.status == PlaybackStatus.PAUSED && !guest.state.isPlaying }
        guest.output!!.isInCall = true
        host.act { host.player.resume() }
        host.waitUntil("房主接着放") { host.status == PlaybackStatus.PLAYING }
        guest.waitUntil("自己没算上") { guest.state.isSuspended }
        delay(500)
        assertEquals(PlaybackStatus.PLAYING, host.status)
        assertNull(host.state.problem)
        guest.output!!.isInCall = false
        guest.act { guest.player.togglePlay() }
        assertInSync(host, guest)
        assertNull(guest.state.problem)
    }

    @Test
    fun hostDecidesWhatGuestsMayDo() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        assertTrue(guest.player.canSeek)
        host.act { host.together.changeRules(LanRules(playPause = false, queue = false, volume = false)) }
        guest.waitUntil("没有权限") { !guest.state.canPlayPause && !guest.state.canSeek && !guest.state.canSetVolume }
        assertTrue(host.player.canSeek)
        assertFalse(guest.player.canSeek)
        guest.act {
            guest.player.pause()
            guest.player.next()
            guest.player.append(songs(1))
        }
        delay(400)
        assertEquals("2" to PlaybackStatus.PLAYING, host.song to host.status)
        assertEquals(4, host.queue.size)
        host.act { host.together.setVolume(0.5f) }
        guest.waitUntil("整个房间的音量") { guest.state.volume == 0.5f }
        host.act { host.together.setVolume(0.2f, host.state.people.single { !it.isHost }.id) }
        guest.waitUntil("单独一台的音量") { guest.state.people.single { it.isMe }.volume == 0.2f }
        guest.waitUntil("真的小声了") { guest.output!!.loudness < 0.5f }
        guest.act { guest.together.nudge(50) }
        guest.waitUntil("往前挪") { guest.state.nudgeMs == 50 && abs((host.output!!.zeroAt ?: 0.0) - (guest.output!!.zeroAt ?: 1e9) - 50) < 25 }
    }

    @Test
    fun cloudRoomsAndBadAddressesAreRefused() = rooms { host, guest ->
        guest.act { guest.together.join("not an address", "Bob") }
        guest.waitUntil("地址不对") { guest.state.problem == "ADDRESS" && !guest.state.isActive }
        guest.isInCloud = true
        guest.act { guest.together.join("127.0.0.1:1", "Bob") }
        guest.waitUntil("在云端房间里") { guest.state.problem == "CLOUD_ACTIVE" && !guest.state.isActive }
        guest.isInCloud = false
        connect(host, guest)
        assertInSync(host, guest)
        host.act { host.together.leaveForCloud() }
        assertFalse(host.state.isActive)
        guest.waitUntil("房间没了", seconds = 40) { !guest.state.isActive }
        assertEquals(listOf("99"), guest.queue)
    }

    /** 晚了几十毫秒出声的那台会放快一点追上来，不用重新开始 */
    @Test
    fun aLateStartIsCaughtUp() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        guest.output!!.startsLateMs = 40
        host.act { host.player.next() }
        guest.waitUntil("换歌") { guest.song == "3" }
        assertInSync(host, guest)
    }

    /** 只差十毫秒也要追平。以前不管，和另一台自己的误差加起来就听得出来 */
    @Test
    fun aSmallErrorIsCaughtUpToo() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        guest.output!!.startsLateMs = 10
        host.act { host.player.next() }
        guest.waitUntil("换歌") { guest.song == "3" }
        assertInSync(host, guest)
        guest.waitUntil("追到几毫秒以内") { abs((host.output?.zeroAt ?: 0.0) - (guest.output?.zeroAt ?: 1e9)) < 6.5 }
    }

    @Test
    fun foreignFormatsAreFoundOnTheGuestsOwn() = rooms { host, guest ->
        host.mimeType = "audio/webm"
        connect(host, guest)
        assertInSync(host, guest)
        val opened = guest.opened.toList()
        assertEquals(setOf(song("2").key), opened.toSet())
        // 拖进度要重新准备，手上那份接着用，不再去取
        guest.act { guest.player.seekTo(60_000) }
        guest.waitUntil("从新的位置接着放") { guest.status == PlaybackStatus.PLAYING && guest.player.positionMs() > 60_000 }
        assertEquals(opened, guest.opened)
        assertNull(guest.state.problem)
    }

    /** 自己找来的那份还在手上，通话结束不用再找：这时找不到的话，整个房间都会停 */
    @Test
    fun aCallDoesNotSendTheGuestLookingForItsOwnCopyAgain() = rooms { host, guest ->
        host.mimeType = "audio/webm"
        connect(host, guest)
        assertInSync(host, guest)
        val opened = guest.opened.toList()
        startDuringACall(host, guest)
        guest.waitUntil("自己没算上") { guest.state.isSuspended }
        endCall(guest)
        assertInSync(host, guest)
        assertEquals(opened, guest.opened)
        assertNull(host.state.problem)
    }

    /** 留着的那份在通话中过期了，要重新找一次，不能让整个房间停下 */
    @Test
    fun aCopyThatExpiredDuringTheCallIsFoundAgain() = rooms { host, guest ->
        host.mimeType = "audio/webm"
        connect(host, guest)
        assertInSync(host, guest)
        val opened = guest.opened.toList()
        startDuringACall(host, guest)
        guest.waitUntil("自己没算上") { guest.state.isSuspended }
        guest.output!!.expired = guest.output!!.sounds.last().file
        assertEquals(opened, guest.opened, "通话中不用找")
        endCall(guest)
        assertInSync(host, guest)
        assertEquals(opened + song("2").key, guest.opened)
        assertNull(host.state.problem)
    }

    /** 正常放着的时候来电，手上那份一直是装好的，断在了通话中间。也要重新找一次 */
    @Test
    fun aReadyCopyThatBrokeDuringTheCallIsFoundAgainToo() = rooms { host, guest ->
        host.mimeType = "audio/webm"
        connect(host, guest)
        assertInSync(host, guest)
        val opened = guest.opened.toList()
        guest.act { guest.player.onInterrupted() }
        guest.waitUntil("自己停下") { guest.state.isSuspended }
        guest.output!!.expired = guest.output!!.sounds.last().file
        endCall(guest)
        assertInSync(host, guest)
        assertEquals(opened + song("2").key, guest.opened)
        assertNull(host.state.problem)
        assertFalse("LOCAL_TRANSFER" in host.act { host.problems.toSet() })
    }

    /** 房间停着，房主拖进度时来了电话。挂断后房间还停着，但成员按播放时房主要能出声，不然大家都放不了 */
    @Test
    fun aHostCalledWhileSeekingInAPausedRoomCanStillBeStartedByAGuest() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        host.act { host.player.pause() }
        for (phone in listOf(host, guest)) phone.waitUntil("停下") { phone.status == PlaybackStatus.PAUSED && !phone.state.isPlaying }
        host.output!!.cueMs = 1_000
        host.act { host.player.seekTo(60_000) }
        host.waitUntil("在准备") { host.state.isPreparing }
        host.output!!.isInCall = true
        host.act { host.player.beginInterruption(wasPlaying = false) }
        host.waitUntil("自己停下") { host.state.isSuspended }
        host.output!!.cueMs = 15
        endCall(host)
        host.waitUntil("找回了声音") { !host.state.isSuspended }
        delay(500)
        assertEquals(PlaybackStatus.PAUSED to PlaybackStatus.PAUSED, host.status to guest.status)
        guest.act { guest.player.resume() }
        assertInSync(host, guest)
        assertNull(host.state.problem)
    }

    /** 拔了耳机的房主，之后来过电话也不能自己找回声音 */
    @Test
    fun aCallDoesNotUndoTheHostsUnpluggedHeadphones() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        host.act { host.player.onOutputDisconnected() }
        host.waitUntil("停下") { host.state.isSuspended && host.status == PlaybackStatus.PAUSED }
        host.act {
            host.player.beginInterruption(wasPlaying = false)
            host.player.resumeAfterInterruption()
        }
        delay(500)
        assertTrue(host.state.isSuspended)
        assertEquals(PlaybackStatus.PAUSED to PlaybackStatus.PAUSED, host.status to guest.status)
    }

    /** 停着的时候拖进度，状态和时长都没变，锁屏和歌词靠跳转的次数知道位置变了 */
    @Test
    fun seekingInAPausedRoomIsToldToEveryScreen() = rooms { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        host.act { host.player.pause() }
        for (phone in listOf(host, guest)) phone.waitUntil("停下") { phone.status == PlaybackStatus.PAUSED && !phone.state.isPlaying && !phone.state.isPreparing }
        delay(300)
        for ((phone, positionMs) in listOf(host to 60_000L, guest to 90_000L)) {
            val shown = mutableMapOf<Phone, Long>()
            // 和界面一样，只在数字变了的时候才去看一眼位置
            val watching = listOf(host, guest).map { each ->
                var seen = each.act { each.player.current.seeks }
                each.act { each.player.observe { state -> if (state.seeks != seen) { seen = state.seeks; shown[each] = each.player.positionMs() } } }
            }
            phone.act { phone.player.seekTo(positionMs) }
            for (each in listOf(host, guest)) each.waitUntil("知道拖到了哪里") { shown[each] == positionMs }
            assertEquals(PlaybackStatus.PAUSED to PlaybackStatus.PAUSED, host.status to guest.status)
            watching.forEach { it.cancel() }
        }
        // 停着不动时不再一直说
        val before = host.act { host.player.current.seeks } to guest.act { guest.player.current.seeks }
        delay(700)
        assertEquals(before, host.act { host.player.current.seeks } to guest.act { guest.player.current.seeks })
    }

    /** 房主手机里的歌被成员清掉以后，成员自己加不回来，就不能说还可以撤销 */
    @Test
    fun aGuestIsOnlyOfferedAnUndoThatWorks() = rooms(songs = songs(2) + song("专辑/一.mp3", platform = Platform.LOCAL) + song("4")) { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        val before = guest.act { guest.player.current.queue }
        assertEquals(4, before.songs.size)
        assertFalse(guest.act { guest.player.canPutBack(before) })
        val own = host.act { host.player.current.queue }
        // 硬要撤销，房主手机里的那一首也回不来
        guest.act { guest.player.clearUpcoming() }
        host.waitUntil("清掉") { host.queue.size == 2 }
        guest.act { guest.player.putBack(before) }
        host.waitUntil("只加得回一首") { host.queue == listOf("1", "2", "4") }

        assertTrue(host.act { host.player.canPutBack(own) })
        host.act {
            host.player.clearUpcoming()
            host.player.putBack(own)
        }
        host.waitUntil("房主都加得回来") { host.queue.size == 4 }
        guest.act { guest.player.jumpTo(2) }
        guest.waitUntil("放到那一首") { guest.title == before.songs[2].title }
        // 后面只剩大家都找得到的歌，撤销照常
        val rest = guest.act { guest.player.current.queue }
        assertTrue(guest.act { guest.player.canPutBack(rest) })
        guest.act { guest.player.clearUpcoming() }
        host.waitUntil("清掉") { host.queue.size == 3 }
        guest.act { guest.player.putBack(rest) }
        host.waitUntil("加回来") { host.queue.lastOrNull() == "4" }
    }

    private companion object {
        const val SIZE = 200_000
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) + ByteArray(64)
    }
}
