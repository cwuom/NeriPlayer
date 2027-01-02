package moe.ouom.neriplayer.mod.hook

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.ModLimitAnswer
import moe.ouom.neriplayer.data.model.extension.ModPreview
import moe.ouom.neriplayer.data.model.extension.ModRecovery
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.audio.ModQuality
import moe.ouom.neriplayer.mod.broker.ModRepeat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 队列放完、放不了、音质、最近播放，以及通知、分享和下载文件里的文字 */
class ModPlaybackAnswersTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val manager get() = harness.manager
    private val refused = ArrayList<ModRefusal>()
    private val playback by lazy { ModPlayback(manager, refused::add) }
    private val song get() = harness.services.song

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.newFolder("mods"))
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private fun install(body: String, vararg permissions: String) = runBlocking {
        harness.install(ModTestHarness.neri(body.trimIndent(), *permissions.map { "permission $it" }.toTypedArray()))
    }

    private fun named(name: String): SongItem = song.copy(name = name)

    @Test
    fun nothingChangesWhenNobodyAsked() = runBlocking {
        assertFalse(playback.choosesQuality || playback.asksAfterFailure || playback.changesTags || playback.asksWhenLimited)
        assertNull(playback.limited(song, PlaybackLimit(PlaybackLimit.Kind.Preview)))
        assertTrue(playback.mayRemember(song))
        assertEquals(emptyList<SongItem>(), playback.more(song, 3))
        assertNull(playback.quality(song, "lossless", TrafficNetworkType.WIFI))
        assertNull(playback.recover(song, ModFailure.Login, 1))
        assertNull(playback.shownText(song, null, ModOutput.Speaker))
        assertEquals("text", playback.sharedText(song, "text", null))
        assertSame(song, playback.tagged(song))
    }

    @Test
    fun moreSongsAreCountedAndKnown() = runBlocking {
        install(
            """
            neri.hook('queue.ending', ({ song, size }) => {
              if (song.title === 'none') return []
              if (song.title === 'wrong') return 'more'
              const more = Array.from({ length: 300 }, (_, index) => ({ source: 'netease', id: String(index + 1), title: `${'$'}{size}-${'$'}{index}`, artist: 'A' }))
              return song.title === 'object' ? { songs: more } : more
            })
            """,
            "playback.modify"
        )
        val more = playback.more(song, 4)
        assertEquals(200, more.size)
        assertEquals("4-0", more.first().name)
        assertEquals(200, playback.more(named("object"), 4).size)
        assertTrue(playback.more(named("none"), 4).isEmpty() && playback.more(named("wrong"), 4).isEmpty())
    }

    @Test
    fun failuresAreAnsweredWithOneOfThreeWords() = runBlocking {
        install(
            """
            neri.hook('player.recover', ({ song, reason, attempt }) => {
              console.log(reason, attempt)
              return { retry: 'retry', skip: { action: 'skip' }, stop: 'stop', odd: 'explode' }[song.title]
            })
            """,
            "playback.modify"
        )
        assertTrue(playback.asksAfterFailure)
        suspend fun answer(title: String) = playback.recover(named(title), ModFailure.Playback, 2)
        assertEquals(listOf(ModRecovery.Retry, ModRecovery.Skip, ModRecovery.Stop), listOf("retry", "skip", "stop").map { answer(it) })
        assertNull(answer("odd"))
        assertNull(answer("nothing"))
        assertTrue("playback 2" in harness.log(ModTestHarness.ID))
    }

    @Test
    fun aLimitedSongIsPlayedSkippedOrStopped() = runBlocking {
        install(
            """
            neri.hook('playback.limited', ({ song, kind, reason, message, preview }) => {
              console.log(JSON.stringify({ kind, reason, message, preview }))
              return { play: 'play', skip: { action: 'skip' }, stop: 'stop', odd: 'explode' }[song.title]
            })
            """,
            "playback.modify"
        )
        assertTrue(playback.asksWhenLimited)
        suspend fun answer(title: String, limit: PlaybackLimit = PlaybackLimit(PlaybackLimit.Kind.Refused, "member", "m")) =
            playback.limited(named(title), limit)
        assertEquals(listOf(ModLimitAnswer.Play, ModLimitAnswer.Skip, ModLimitAnswer.Stop), listOf("play", "skip", "stop").map { answer(it) })
        assertNull(answer("nothing"))
        assertNull(answer("odd", PlaybackLimit(PlaybackLimit.Kind.Preview, preview = ModPreview(1_000, null))))
        answer("nothing", PlaybackLimit(PlaybackLimit.Kind.Preview))
        val log = harness.log(ModTestHarness.ID)
        assertTrue("a clip of a platform that does not say which part", """"preview":{"startMs":null,"endMs":null}}""" in log)
        assertTrue(log, """{"kind":"refused","reason":"member","message":"m","preview":null}""" in log)
        assertTrue(log, """{"kind":"preview","reason":null,"message":null,"preview":{"startMs":1000,"endMs":null}}""" in log)
    }

    @Test
    fun theChosenQualityIsKeptOnlyWhenItDiffers() = runBlocking {
        install(
            """
            neri.hook('playback.quality', ({ song, quality, network }) => {
              if (song.title === 'object') return { quality: 'hires' }
              if (song.title === 'odd') return 'ultra'
              return network === 'cellular' ? 'standard' : quality
            })
            """,
            "playback.modify"
        )
        assertEquals("standard", playback.quality(song, "lossless", TrafficNetworkType.MOBILE))
        assertNull("the same level is no change", playback.quality(song, "jymaster", TrafficNetworkType.WIFI))
        assertEquals("hires", playback.quality(named("object"), "exhigh", TrafficNetworkType.WIFI))
        assertNull(playback.quality(named("odd"), "exhigh", TrafficNetworkType.WIFI))
    }

    @Test
    fun aSongLeftOutOfRecentIsOnlyWrittenDown() = runBlocking {
        install("neri.hook('history.record', ({ song }) => song.title !== 'noise')", "history.modify")
        assertTrue(playback.mayRemember(song))
        assertFalse(playback.mayRemember(named("noise")))
        assertTrue("the user is not interrupted", refused.isEmpty())
        assertTrue("history.record refused: noise" in harness.log(ModTestHarness.ID))
    }

    @Test
    fun shownTextStaysOnOneLineAndMayBePartial() = runBlocking {
        install(
            """
            neri.hook('notification.text', ({ song, line, translation, output }) => {
              if (output === 'speaker') return undefined
              if (output === 'usb') return { title: '  ', subtitle: '' }
              if (!line) return 'between'
              return { title: line + '\n' + translation, subtitle: song.artist.repeat(100) }
            })
            """,
            "metadata.modify"
        )
        val line = SungLine(0, "one", "two", 0L, 1_000L, emptyList())
        assertNull(playback.shownText(song, line, ModOutput.Speaker))
        assertNull("blank text is no text", playback.shownText(song, line, ModOutput.Usb))
        val shown = checkNotNull(playback.shownText(song, line, ModOutput.Bluetooth))
        assertEquals("one two", shown.title)
        assertEquals(200, shown.subtitle?.length)
        val plain = checkNotNull(playback.shownText(song, null, ModOutput.Wired))
        assertEquals("between" to null, plain.title to plain.subtitle)
    }

    @Test
    fun sharedTextAndTagsAreImproved() = runBlocking {
        install(
            """
            neri.hook('share.text', ({ song, text, url }) => song.title === 'empty' ? ' ' : { text: `${'$'}{text}|${'$'}{url}` })
            neri.hook('download.tags', ({ song }) => ({ title: song.title + '!', artist: 'B', coverUrl: 'https://example.com/a.png' }))
            """,
            "ui.share", "downloads"
        )
        assertEquals("a|https://example.com/1", playback.sharedText(song, "a", "https://example.com/1"))
        assertEquals("a|null", playback.sharedText(song, "a", " "))
        assertEquals("a", playback.sharedText(named("empty"), "a", null))
        assertTrue(playback.changesTags)
        val tagged = playback.tagged(song)
        assertEquals(listOf("${song.name}!", "B", song.coverUrl), listOf(tagged.name, tagged.artist, tagged.coverUrl))
        assertEquals("the song itself stays as it is", song.id, tagged.id)
    }

    @Test
    fun signalsReachTheirListeners() = runBlocking {
        install(
            """
            const events = ['player.error', 'player.seeked', 'player.mode', 'player.quality', 'output.changed', 'volume.changed',
              'timer.changed', 'network.changed', 'power.changed', 'app.visible', 'app.theme', 'app.started']
            for (const name of events) {
              neri.on(name, (input) => {
                delete input.song
                console.log(name + ' ' + JSON.stringify(input))
              })
            }
            """,
            "player.read", "device.state"
        )
        val signals = listOf(
            ModSignal.Failed(song, ModFailure.Login) to """player.error {"preview":null,"reason":"login","message":null}""",
            ModSignal.Failed(song, ModFailure.Unavailable, PlaybackLimit(PlaybackLimit.Kind.Refused, "concert", "Only there")) to
                """player.error {"preview":null,"reason":"concert","message":"Only there"}""",
            ModSignal.Seeked(song, 1_500) to """player.seeked {"positionMs":1500}""",
            ModSignal.Mode(ModRepeat.One, shuffle = false, speed = 1.1f) to """player.mode {"repeat":"one","shuffle":false,"speed":1.1}""",
            ModSignal.Quality(song, ModQuality.Lossless, "FLAC", 900, null, 16) to
                """player.quality {"quality":"lossless","codec":"FLAC","bitrateKbps":900,"sampleRateHz":null,"bitDepth":16,"level":null,"preview":null,"reason":null,"message":null}""",
            ModSignal.Output(ModOutput.Usb) to """output.changed {"output":"usb"}""",
            ModSignal.Volume(40) to """volume.changed {"volume":40}""",
            ModSignal.Timer(ModTimer.CountdownThenSong, 60_000) to """timer.changed {"mode":"countdownThenSong","totalMs":60000}""",
            ModSignal.Timer(null, 0) to """timer.changed {"mode":null,"totalMs":0}""",
            ModSignal.Network(ModNetwork.Offline, metered = false) to """network.changed {"network":"offline","metered":false}""",
            ModSignal.Power(charging = true, saver = false) to """power.changed {"charging":true,"saver":false}""",
            ModSignal.Visible(false) to """app.visible {"visible":false}""",
            ModSignal.Theme(dark = true) to """app.theme {"dark":true}""",
            ModSignal.Started(1_000) to """app.started {"startedAt":1000}"""
        )
        for ((signal, _) in signals) manager.report(signal)
        for ((_, line) in signals) harness.waitFor(line) { line in harness.log(ModTestHarness.ID) }
    }
}
