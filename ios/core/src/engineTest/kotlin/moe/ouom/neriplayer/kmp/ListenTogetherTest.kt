package moe.ouom.neriplayer.kmp

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.ltw.mapping.DefaultListenTogetherSongMapper
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.kmp.app.ListenTogether
import moe.ouom.neriplayer.kmp.app.TogetherRules
import moe.ouom.neriplayer.kmp.app.TogetherState
import moe.ouom.neriplayer.kmp.app.TogetherText
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.AudioEngine
import moe.ouom.neriplayer.kmp.playback.EngineItem
import moe.ouom.neriplayer.kmp.playback.ListeningSession
import moe.ouom.neriplayer.kmp.playback.PlaybackJournal
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.RepeatMode
import moe.ouom.neriplayer.kmp.together.RoomSongs
import moe.ouom.neriplayer.kmp.together.RoomStreams

class ListenTogetherTest {
    private val mapper = DefaultListenTogetherSongMapper(isLocalSong = { it.channelId == "local" }, localAlbumIdentity = "")

    private fun key(item: SongItem) = with(mapper) { item.toListenTogetherTrackOrNull()?.stableKey }

    @Test
    fun songsKeepTheirRoomIdentityBothWays() {
        val songs = listOf(
            song("186016"), song("BV1GJ411x7h7", platform = Platform.BILIBILI).copy(partId = 137649199), song("BV1GJ411x7h7", platform = Platform.BILIBILI),
            song("dQw4w9WgXcQ", platform = Platform.YOUTUBE)
        )
        assertEquals(
            listOf("netease:186016", "bilibili:80433022:137649199", "bilibili:80433022", "youtubeMusic:dQw4w9WgXcQ"),
            songs.map { key(RoomSongs.convert(it)) }
        )
        songs.forEach { song ->
            val track = with(mapper) { assertNotNull(RoomSongs.convert(song).toListenTogetherTrackOrNull()) }
            assertEquals(song.key, RoomSongs.toSong(with(mapper) { track.toSongItem() }).key)
        }
    }

    @Test
    fun songsFromTheRoomComeBackUnchangedAndLocalOnesStayHome() {
        val songs = RoomSongs()
        val received = RoomSongs.convert(song("dQw4w9WgXcQ", platform = Platform.YOUTUBE)).copy(playlistContextId = "PL123")
        val mine = songs.receive(listOf(received)).single()
        assertEquals("youtubeMusic:dQw4w9WgXcQ:PL123", key(songs.item(mine)))
        songs.forget()
        assertEquals("youtubeMusic:dQw4w9WgXcQ", key(songs.item(mine)))
        assertNull(key(RoomSongs.convert(song("a", platform = Platform.LOCAL))))
        assertNull(key(RoomSongs.convert(song("home/12", platform = Platform.SUBSONIC))))
    }

    @Test
    fun hostStreamsCarryTheQualityAndOnlyTrustedOnesAreUsed() {
        val song = song("1")
        val stream = ResolvedStream(url = "https://m701.music.126.net/a/b.flac?x=1", cacheKey = "k", quality = AudioQuality.LOSSLESS)
        val shared = RoomStreams.shareable(song, stream).single()
        assertEquals("https://m701.music.126.net/a/b.flac?x=1#neriplayer-ltw-quality=netease:lossless", shared)
        val received = assertNotNull(RoomStreams.fromHost(song, listOf("https://evil.example.com/a.mp3", shared)))
        assertEquals(stream.url, received.url)
        assertEquals("flac", received.fileExtension)
        assertEquals(AudioQuality.LOSSLESS, received.quality)
        assertEquals(shared, received.roomUrl)
        assertNull(RoomStreams.fromHost(song, listOf("https://evil.example.com/a.mp3")))
        assertTrue(RoomStreams.shareable(song, stream.copy(isPreview = true)).isEmpty())
        assertTrue(RoomStreams.shareable(song, stream.copy(replacement = Platform.BILIBILI)).isEmpty())
        assertTrue(RoomStreams.shareable(song, stream.copy(isLocalFile = true)).isEmpty())
    }

    @Test
    fun noticesAreTurnedIntoCodes() {
        assertEquals("@notice_member_joined|小明", TogetherText.token("member_joined:小明"))
        assertEquals("@notice_controller_offline|9", TogetherText.token("controller_offline:9"))
        assertEquals("@unauthorized", TogetherText.token("ListenTogether POST failed (401): {}"))
        assertEquals("@notice_room_closed", TogetherText.token("room closed"))
        assertEquals("@room_id_length|6", TogetherText.token("@room_id_length|6"))
        assertEquals("whatever", TogetherText.token(" whatever "))
    }

    // region 两台设备真连一次，要先开着 ios/tools/room-test-server.mjs

    /** 按真实时间走的引擎，不出声 */
    private class ClockEngine(private val scope: CoroutineScope, private val player: () -> PlayerController) : AudioEngine {
        private var item: EngineItem? = null
        private var base = 0L
        private var since: TimeSource.Monotonic.ValueTimeMark? = null
        private var rate = 1f
        val loads = mutableListOf<EngineItem>()
        val rates = mutableListOf<Float>()

        init {
            scope.launch {
                while (true) {
                    delay(100)
                    val playing = item ?: continue
                    if (since == null) continue
                    if (positionMs() >= playing.song.durationMs) {
                        base = playing.song.durationMs
                        since = null
                        player().onEnded(playing.token)
                    } else player().onProgress(playing.token, positionMs(), playing.song.durationMs)
                }
            }
        }

        override fun prepareForLoad() = halt()
        override fun load(item: EngineItem, startMs: Long, autoplay: Boolean) {
            this.item = item
            loads += item
            base = startMs
            since = null
            if (autoplay) play()
        }

        override fun enqueueNext(item: EngineItem?) = Unit
        override fun skipToEnqueued() = Unit
        override fun play() {
            val playing = item ?: return
            if (since == null) since = TimeSource.Monotonic.markNow()
            scope.launch { if (item === playing && since != null) player().onPlaybackChanged(playing.token, playing = true, buffering = false) }
        }

        override fun pause() = halt()
        override fun stop() {
            halt()
            item = null
        }

        override fun seek(positionMs: Long) {
            base = positionMs
            if (since != null) since = TimeSource.Monotonic.markNow()
        }

        override fun setRate(rate: Float) {
            base = positionMs()
            if (since != null) since = TimeSource.Monotonic.markNow()
            this.rate = rate
            rates += rate
        }

        override fun positionMs(): Long = base + (since?.elapsedNow()?.inWholeMilliseconds?.let { (it * rate).toLong() } ?: 0L)

        private fun halt() {
            base = positionMs()
            since = null
        }
    }

    private object Journal : PlaybackJournal {
        override suspend fun recordPlay(song: Song) = Unit
        override suspend fun recordListening(song: Song, heardMs: Long, session: ListeningSession) = Unit
        override suspend fun save(name: String, value: String?) = Unit
        override suspend fun load(name: String): String? = null
    }

    private class Phone(val name: String, isFollowing: Boolean = false) {
        @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
        val main = newSingleThreadContext(name)
        private val mainThread = runBlocking(main) { currentThreadId() }
        val scope = CoroutineScope(SupervisorJob() + main)
        var purchases: Set<String> = emptySet()
        private val own: suspend (Song) -> ResolvedStream = { song ->
            if (song.id in purchases) throw NeriException(ErrorKind.PURCHASE_REQUIRED, "test")
            ResolvedStream(url = "https://m701.music.126.net/${song.id}.mp3", cacheKey = song.key, quality = AudioQuality.HIGH)
        }
        val player: PlayerController = PlayerController({ song, _ -> together.resolve(song) { own(song) } }, Journal, main)
        val engine = ClockEngine(scope) { player }.also(player::attach)
        var departures = 0
        val together: ListenTogether = ListenTogether(
            scope, player, Device(name) { 1_790_000_000_000L }.library, own, main, isMainThread = { currentThreadId() == mainThread },
            onJoining = { departures++ }, isFollowing = { isFollowing }
        ) {}
        var state = TogetherState()
        val notices = mutableListOf<String>()

        init {
            together.observe { state = it }
            together.observeNotices { notices += it }
        }

        suspend fun <T> act(block: suspend () -> T): T = withContext(main) { block() }
        suspend fun position() = act { player.positionMs() }
        val song get() = player.current.song?.id
        val status get() = player.current.status

        suspend fun waitUntil(what: String, seconds: Int = 12, done: suspend () -> Boolean) {
            val reached = withTimeoutOrNull(seconds.seconds) {
                while (!done()) delay(50)
                true
            }
            assertTrue(reached == true, "$name 等不到：$what（现在 $song $status ${position()} ms，$state，$notices）")
        }

        fun close() {
            runBlocking(main) { together.leave() }
            player.close()
            // 线程不关：和真的主线程一样，退出房间的收尾还会往上面派活
            scope.cancel()
        }
    }

    private fun room(rules: TogetherRules = TogetherRules(pausesOnChange = false), durationMs: Long = 200_000, block: suspend (Phone, Phone) -> Unit) = runBlocking {
        val server = testEnvironment("NERI_ROOM_URL")?.takeIf { it.isNotBlank() } ?: return@runBlocking
        val host = Phone("房主")
        val guest = Phone("听众")
        try {
            for (phone in listOf(host, guest)) {
                assertNull(phone.together.useServer(server))
                assertNull(phone.together.checkServer(server))
                assertNull(phone.together.rename(if (phone === host) "Alice" else "Bob"))
            }
            assertNull(host.together.changeRules(rules))
            host.act { host.player.play((1..4).map { song("$it", durationMs) }, 1, shuffle = false) }
            host.waitUntil("开始播放") { host.status == PlaybackStatus.PLAYING }
            block(host, guest)
        } finally {
            guest.close()
            host.close()
        }
    }

    /** 手机里的歌分享不了，说一声就行，正在用的 Wi-Fi 房间要留着。跟着别人听的，退出来以后放什么还不知道 */
    @Test
    fun aSongThatCannotBeSharedDoesNotEndTheRoomInUse() = runBlocking {
        for (isFollowing in listOf(false, true)) {
            val phone = Phone("房主", isFollowing)
            try {
                phone.act { phone.player.play(listOf(song("1").copy(platform = Platform.LOCAL)), 0, shuffle = false) }
                assertNotNull(phone.together.create())
                assertEquals(if (isFollowing) 1 else 0, phone.departures)
            } finally {
                phone.close()
            }
        }
    }

    private suspend fun connect(host: Phone, guest: Phone) {
        assertNull(host.together.create())
        host.waitUntil("房间连上") { host.state.connection.name == "ONLINE" && host.state.inviteLink != null }
        assertTrue(host.state.isHost)
        val invite = assertNotNull(guest.together.readInvite("来一起听歌吧 ${host.state.inviteLink} 快点"))
        assertEquals("Alice", invite.inviter)
        assertNull(guest.together.join(invite))
        guest.waitUntil("进房间") { guest.state.connection.name == "ONLINE" && guest.state.members.size == 2 }
        host.waitUntil("看到两个人") { host.state.members.map { it.name } == listOf("Alice", "Bob") }
    }

    private suspend fun assertInSync(host: Phone, guest: Phone, toleranceMs: Long = 1_200) {
        guest.waitUntil("和房主放同一首") { guest.song == host.song && guest.status == host.status }
        guest.waitUntil("进度跟上") { abs(guest.position() - host.position()) < toleranceMs }
    }

    @Test
    fun guestFollowsTheHostAndCanControl() = room { host, guest ->
        host.act { host.player.seekTo(60_000) }
        connect(host, guest)
        assertInSync(host, guest)
        assertTrue(guest.position() > 55_000)
        assertEquals(listOf("1", "2", "3", "4"), guest.player.current.queue.songs.map { it.id })

        host.act { host.player.next() }
        assertInSync(host, guest)
        assertEquals("3", guest.song)

        guest.act { guest.player.pause() }
        host.waitUntil("听众按了暂停") { host.status == PlaybackStatus.PAUSED }
        host.act { host.player.resume() }
        guest.waitUntil("房主继续") { guest.status == PlaybackStatus.PLAYING }

        guest.act { guest.player.seekTo(120_000) }
        host.waitUntil("听众拖了进度") { host.position() in 119_000..125_000 }

        host.act { host.player.setRepeat(RepeatMode.ALL) }
        guest.waitUntil("循环方式") { guest.player.current.queue.repeat == RepeatMode.ALL }
        host.act { host.player.toggleShuffle() }
        guest.waitUntil("随机的顺序") {
            guest.player.current.queue.let { it.shuffled && it.songs.map { song -> song.id } == host.player.current.queue.songs.map { song -> song.id } }
        }
        assertInSync(host, guest)
        host.act { host.player.append(listOf(song("9"))) }
        guest.waitUntil("加了一首") { guest.player.current.queue.songs.any { it.id == "9" } }
        assertEquals(host.song, guest.song)

        guest.together.leave()
        guest.waitUntil("离开") { !guest.state.isActive }
        host.waitUntil("只剩自己") { host.state.members.size == 1 }
        assertTrue(host.notices.any { it == "@notice_member_left|Bob" }, host.notices.toString())
    }

    @Test
    fun guestWithoutControlIsRefusedLocally() = room(TogetherRules(membersControl = false, pausesOnChange = false)) { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        guest.waitUntil("没有控制权") { !guest.state.canControl }
        guest.act {
            guest.player.next()
            guest.player.pause()
            guest.player.append(songs(1))
        }
        delay(300)
        assertEquals("2", guest.song)
        assertEquals(PlaybackStatus.PLAYING, guest.status)
        assertTrue("@member_control_disabled" in guest.notices, guest.notices.toString())
        assertNull(host.together.changeRules(TogetherRules(membersControl = true, pausesOnChange = false)))
        guest.waitUntil("放开控制权") { guest.state.canControl }
        guest.act { guest.player.next() }
        assertInSync(host, guest)
        host.waitUntil("听众切了歌") { host.song == "3" }
    }

    @Test
    fun everyoneMovesOnTogetherWhenASongEnds() = room(durationMs = 5_000) { host, guest ->
        connect(host, guest)
        host.waitUntil("放到最后一首", seconds = 40) { host.song == "4" }
        assertInSync(host, guest)
        host.waitUntil("全部放完", seconds = 30) { host.status == PlaybackStatus.PAUSED && guest.status == PlaybackStatus.PAUSED }
    }

    @Test
    fun guestUsesTheHostStreamForSongsItCannotPlay() = room { host, guest ->
        guest.purchases = setOf("2", "3")
        connect(host, guest)
        assertInSync(host, guest)
        assertEquals("https://m701.music.126.net/2.mp3#neriplayer-ltw-quality=netease:exhigh", guest.player.current.stream?.roomUrl)
        assertEquals("https://m701.music.126.net/2.mp3", guest.engine.loads.last().stream.url)
        host.act { host.player.next() }
        assertInSync(host, guest)
        assertEquals("3", guest.engine.loads.last().song.id)
        assertNotNull(guest.player.current.stream?.roomUrl)
        host.act { host.player.next() }
        assertInSync(host, guest)
        assertNull(guest.player.current.stream?.roomUrl)
    }

    @Test
    fun aCallOnlySilencesTheGuest() = room { host, guest ->
        connect(host, guest)
        assertInSync(host, guest)
        guest.act { guest.player.onInterrupted() }
        delay(1_500)
        assertEquals(PlaybackStatus.PAUSED, guest.status)
        assertEquals(PlaybackStatus.PLAYING, host.status)
        guest.act { guest.player.resume() }
        assertInSync(host, guest)
        host.together.leave()
        guest.waitUntil("房间关了") { !guest.state.isActive }
        assertTrue(guest.notices.any { it.startsWith("@notice_") }, guest.notices.toString())
        host.act { host.player.next() }
        host.waitUntil("离开后照常放歌") { host.song == "3" && host.status == PlaybackStatus.PLAYING }
    }

    // endregion
}
