package moe.ouom.neriplayer.kmp

import fi.iki.elonen.NanoHTTPD
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.mod.ModNoticeKind
import moe.ouom.neriplayer.kmp.mod.ModPort
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.AudioEngine
import moe.ouom.neriplayer.kmp.playback.EngineItem
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import okhttp3.OkHttpClient
import okhttp3.Request

/** 模组管放什么、改歌词、管下载、开端口，以及收得到哪些通知。脚本、曲库和播放器都是真的，只有出声的那一层是假的 */
internal class ModHooksTest : ModPlayerCase() {
    private val queue: List<String> get() = core.player.current.queue.songs.map { it.title }

    @Test
    fun aRefusedSongIsSkippedAndTheUserIsTold() = withPlayer {
        install(script("gate", listOf("playback.modify"), "neri.hook('player.beforePlay', ({ song }) => !/伴奏/.test(song.title))"), "playback.modify")
        play("甲 伴奏", "乙", "丙 伴奏")
        playing("乙")
        assertEquals(1, speaker.loaded.size)
        until("the refusal is shown") { surface.notices.isNotEmpty() }
        assertEquals(Triple(ModNoticeKind.REFUSED_PLAY, "gate", "甲 伴奏"), surface.notices.first().let { Triple(it.kind, it.modName, it.text) })
        play("一 伴奏", "二 伴奏")
        until("the user hears that nothing may play") { surface.notices.any { it.kind == ModNoticeKind.REFUSED_QUEUE } }
        assertEquals(PlaybackStatus.PAUSED, core.player.current.status)
    }

    @Test
    fun aModArrangesTheQueueAndChoosesWhatComesNext() = withPlayer {
        install(
            script("order", listOf("playback.modify"), "neri.hook('queue.transform', ({ songs, index }) => songs.filter((it, at) => at !== index).reverse())"),
            "playback.modify"
        )
        // 装好以后监听还要一会儿才接上，抢在前面放的那一次没有人听到
        delay(300)
        play("甲", "乙", "丙", "丁", index = 1)
        until("the queue is arranged") { queue == listOf("乙", "丁", "丙", "甲") }
        assertEquals("乙", core.player.current.song?.title)
        assertEquals(1, speaker.loaded.size)

        install(
            script("next", listOf("playback.modify"), "neri.hook('player.beforeNext', ({ song, next }) => song.title === '乙' && next?.title === '丁' ? { ...song, title: '不认得', id: 'x' } : undefined)"),
            "playback.modify"
        )
        delay(300)
        assertEquals(listOf("乙", "丁", "丙", "甲"), queue)
    }

    @Test
    fun theSongAModChoosesIsPutRightBehind() = withPlayer {
        install(
            script(
                "next", listOf("playback.modify", "player.read"),
                "neri.hook('player.beforeNext', async ({ song }) => song.title === '甲' ? (await neri.player.queue()).items[2] : undefined)"
            ), "playback.modify", "player.read"
        )
        play("甲", "乙", "丙")
        playing("甲")
        until("the chosen song is next") { queue == listOf("甲", "丙", "乙") }
    }

    /** 不喜欢的排进去也会被跳过，所以不插队。模组看到的下一首也是真的会放的那首 */
    @Test
    fun aDislikedSongAModChoosesStaysWhereItIs() = withPlayer {
        core.dislikes.toggle(file("乙"))
        val id = install(
            script(
                "next", listOf("playback.modify", "player.read"),
                "neri.hook('player.beforeNext', async ({ next }) => { console.log('next ' + next?.title); return (await neri.player.queue()).items[1] })"
            ), "playback.modify", "player.read"
        )
        delay(300)
        play("甲", "乙", "丙", "丁")
        until("the mod is asked") { "next 丙" in said(id) }
        delay(300)
        assertEquals(listOf("甲", "乙", "丙", "丁"), queue)
    }

    @Test
    fun aModHearsWhatThePlayerDoes() = withPlayer {
        val id = install(
            script(
                "ears", listOf("player.read"),
                """
                neri.on('player.track', ({ song }) => console.log('track ' + song.title))
                neri.on('player.state', ({ playing }) => console.log('state ' + playing))
                neri.on('player.finished', ({ song, playedMs, completed }) => console.log('finished ' + song.title + ' ' + playedMs + ' ' + completed))
                neri.on('player.completed', ({ song }) => console.log('completed ' + song.title))
                neri.on('queue.changed', ({ size, index }) => console.log('queue ' + size + ' ' + index))
                """
            ), "player.read"
        )
        delay(300)
        play("甲", "乙", "丙")
        playing("甲")
        listen(1..5)
        withContext(main) { core.player.next() }
        playing("乙")
        // 换得太快时中间那首会被并掉，等它说完再往下
        until("the second song is reported") { "track 乙" in said(id) }
        listen(1..4)
        withContext(main) { core.player.onEnded(speaker.loaded.last().token) }
        playing("丙")
        withContext(main) { core.player.pause() }
        // 队列换过以后隔一会儿才说一次，机器慢时那会儿还没放到最后一首
        until("everything was heard") { "state false" in said(id) && said(id).any { it.startsWith("queue 3 ") } }
        val heard = said(id)
        assertEquals(listOf("track 甲", "track 乙", "track 丙"), heard.filter { it.startsWith("track") })
        assertEquals(listOf("finished 甲 5000 false", "finished 乙 4000 true"), heard.filter { it.startsWith("finished") })
        assertEquals(listOf("completed 乙"), heard.filter { it.startsWith("completed") })
    }

    @Test
    fun aModHearsWhatChangesInTheLibrary() = withPlayer {
        val id = install(
            script(
                "shelf", listOf("library.read"),
                """
                neri.on('library.changed', () => console.log('changed'))
                neri.on('library.favorite', ({ song, favorite }) => console.log(song.title + ' ' + favorite))
                """
            ), "library.read"
        )
        delay(300)
        core.setFavorite(song("5"), true)
        until("the new favorite is reported") { said(id).containsAll(listOf("changed", "歌 5 true")) }
        // 播放也会让曲库的计数变，歌单没有变就不说
        play("甲")
        playing("甲")
        delay(1_500)
        assertEquals(1, said(id).count { it == "changed" })
        core.setFavorite(song("5"), false)
        until("the removed favorite is reported") { "歌 5 false" in said(id) }
    }

    @Test
    fun theLineBeingSungIsToldAlongWithItsWords() = withPlayer {
        val id = install(
            script(
                "sing", listOf("player.read"),
                "neri.on('lyrics.line', ({ index, text, translation, startMs, words, playing }) => console.log([index, text, translation, startMs, words.length, playing].join(' ')))"
            ), "player.read"
        )
        var wanted = false
        val watching = core.mods.lines.observeWanted { wanted = it }
        until("lyrics are wanted") { wanted }
        play("甲")
        playing("甲")
        val lyrics = core.lyrics.load(file("甲"), LyricTexts("[00:01.00]一行\n[00:05.00]二行"))
        core.mods.lines.show(file("甲"), lyrics, 500)
        until("nothing is sung yet") { said(id).any { it.startsWith("-1") } }
        withContext(main) { core.player.seekTo(700) }
        until("the first line is told") { said(id).any { it.startsWith("0 一行") } }
        assertTrue(said(id).last { it.startsWith("0 ") }.contains(" 500 "), "the time is where it is in the song: ${said(id)}")
        withContext(main) { core.player.seekTo(4_600) }
        until("the second line is told") { said(id).any { it.startsWith("1 二行") } }
        core.mods.setOn(id, false)
        until("nobody wants lyrics any more") { !wanted }
        watching.cancel()
    }

    @Test
    fun aModChangesTheLyricsThatAreShownButNotTheSavedOnes() = withPlayer {
        val song = file("甲")
        val text = LyricTexts("[00:01.00]作词 某人\n[00:02.00]第一行\n[00:03.00]第二行")
        val untouched = core.lyrics.load(song, text)
        val id = install(
            script(
                "clean", listOf("lyrics.modify"),
                "neri.hook('lyrics.load', ({ lyric, kind }) => kind === 'original' ? lyric.split('\\n').filter((line) => !/作词/.test(line)).join('\\n') : undefined)"
            ), "lyrics.modify"
        )
        val shown = core.lyrics.load(song, text)
        assertEquals(listOf("第一行", "第二行"), shown.lines.map { it.text })
        assertEquals(untouched.source to true, shown.source to shown.isSynced)
        assertTrue("作词" in core.lyrics.texts(song, text).lyric)
        core.lyrics.save(song, LyricTexts("[00:01.00]没有要改的", "", ""))
        assertEquals(core.lyrics.load(song, text), core.lyrics.load(song, text))
        core.mods.setOn(id, false)
        until("the mod is off") { !mod(id).isOn }
        core.lyrics.reset(song)
        assertEquals(untouched, core.lyrics.load(song, text))
    }

    /** 音译没有时间时，模组读到的也是带时间的；模组只改原文，音译还在自己那一行 */
    @Test
    fun romajiWithoutTimesReachesModsWithTheTimesOfItsLines() = withPlayer {
        val song = file("甲")
        core.lyrics.save(song, LyricTexts("[1000,8000](1000,8000,0)青い空を見上げて\n[5000,2000](5000,2000,0)君の声が聞こえる", "", "kimi no koe ga kikoeru"))
        val reader = install(
            script("reader", listOf("player.read"), "neri.on('player.track', async () => console.log('read ' + (await neri.player.lyrics()).romanized))"), "player.read"
        )
        install(
            script(
                "stars", listOf("lyrics.modify"),
                "neri.hook('lyrics.load', ({ lyric, kind }) => kind === 'original' ? lyric.replace('青い', '赤い') : undefined)"
            ), "lyrics.modify"
        )
        val shown = core.lyrics.load(song, null)
        assertEquals(listOf("赤い空を見上げて" to null, "君の声が聞こえる" to "kimi no koe ga kikoeru"), shown.lines.map { it.text to it.romanized })
        play("甲")
        until("the mod read the romaji") { said(reader).any { it.startsWith("read ") } }
        assertEquals("read [00:05.00]kimi no koe ga kikoeru", said(reader).single { it.startsWith("read ") })
        assertEquals("kimi no koe ga kikoeru", core.lyrics.texts(song, null).romanization)
    }

    /** 模组改音译的文字、改没有时间的原文、删掉一行，音译都还在自己那一行 */
    @Test
    fun aModThatRewritesLyricsKeepsRomajiOnItsLine() = withPlayer {
        install(
            script(
                "rewrite", listOf("lyrics.modify"),
                "neri.hook('lyrics.load', ({ lyric, kind }) => kind === 'romanization' ? lyric.replace('kimi', 'Kimi').replace('sora wo mite', '／／').replace(/sora$/, 'SORA') : kind === 'original' ? lyric.replace('きみ', 'キミ').replace(/.*削除.*\\n/, '').replace(/.*時間をつける/, '[00:07.00]時間あり').replace(/.*字をつける/, '[0,2000](0,1000,0)逐(1000,1000,0)字').replace(/(\\[.*\\])に\\n.*さん/, '$1に\\n$1さん') : undefined)"
            ), "lyrics.modify"
        )
        suspend fun shown(song: Song, lyric: String, romanized: String, translation: String = ""): List<Pair<String, String?>> {
            core.lyrics.save(song, LyricTexts(lyric, translation, romanized))
            return core.lyrics.load(song, null).lines.map { it.text to it.romanized }
        }
        assertEquals(
            listOf("青い空を見上げて" to null, "君の声が聞こえる" to "Kimi no koe ga kikoeru"),
            shown(file("甲"), "[1000,8000](1000,8000,0)青い空を見上げて\n[5000,2000](5000,2000,0)君の声が聞こえる", "kimi no koe ga kikoeru", "[00:01.00]//\n[00:05.00]听见你的声音")
        )
        assertEquals(listOf(null, "听见你的声音"), core.lyrics.load(file("甲"), null).lines.map { it.translation })
        assertEquals(
            listOf("キミのこえ" to "Kimi no koe", "你的声音" to null, "そらをみて" to null),
            shown(file("乙"), "[00:01.23]きみのこえ\n[00:01.23]你的声音\n[00:05.00]そらをみて", "kimi no koe\nsora wo mite")
        )
        assertEquals(listOf("キミのこえ" to "Kimi no koe", "そらをみて" to null), shown(file("丙"), "きみのこえ\nそらをみて", "kimi no koe\n//"))
        assertFalse(core.lyrics.load(file("丙"), null).isSynced, "没有时间的歌词改了文字还是没有时间")
        assertEquals(listOf("そらをみて" to "SORA"), shown(file("戊"), "削除\nそらをみて", "//\nsora"))
        assertFalse(core.lyrics.load(file("戊"), null).isSynced, "删掉一行也不会有时间")
        assertEquals(listOf("時間あり" to null), shown(file("己"), "時間をつける", ""))
        assertTrue(core.lyrics.load(file("己"), null).isSynced, "模组自己给了时间")
        assertEquals(listOf("逐字" to null), shown(file("庚"), "字をつける", ""))
        assertTrue(core.lyrics.load(file("庚"), null).isSynced, "行的时间没变，但给了逐字时间")
        assertEquals(listOf("いち" to null, "に" to null, "さん" to null), shown(file("辛"), "いち\nに\nさん", ""))
        assertTrue(core.lyrics.load(file("辛"), null).isSynced, "把一行挪到了另一行的时间")
        assertEquals(
            listOf("青い空を見上げて" to null, "君の声が聞こえる" to "Kimi no koe ga kikoeru"),
            shown(file("丁"), "[500,300](500,300,0)削除\n[1000,8000](1000,8000,0)青い空を見上げて\n[5000,2000](5000,2000,0)君の声が聞こえる", "kimi no koe ga kikoeru")
        )
    }

    @Test
    fun aModFindsTheAudioThePlatformRefuses() = withPlayer {
        val permissions = listOf("playback.modify", "network *.example.com")
        val granted = arrayOf("playback.modify", "network")
        install(
            script(
                "source", permissions,
                "neri.hook('playback.resolve', ({ song, reason }) => reason === 'unavailable' && song.id === '1' ? { url: 'https://cdn.example.com/1.mp3', quality: 'exhigh' } : undefined)"
            ), *granted
        )
        answer = """{"code":200,"data":[{"id":1,"url":null,"code":404,"fee":1}]}"""
        assertEquals("https://cdn.example.com/1.mp3", core.resolveForDownload(song("1"), AudioQuality.HIGH).url.substringBefore('#'))
        assertTrue(assertFailsWith<NeriException> { core.resolveForDownload(song("2"), AudioQuality.HIGH) }.kind in setOf(ErrorKind.PURCHASE_REQUIRED, ErrorKind.UNAVAILABLE))
        play("甲")
        withContext(main) { core.player.play(listOf(song("1")), 0, shuffle = false) }
        until("the song plays from the address of the mod") { speaker.loaded.lastOrNull()?.stream?.url.orEmpty().startsWith("https://cdn.example.com/1.mp3") }
        assertEquals(Platform.MOD, speaker.loaded.last().stream.replacement)
    }

    @Test
    fun aModDecidesWhatIsDownloaded() = withPlayer {
        assertFalse(core.mods.downloads.asks)
        val id = install(
            script(
                "fetch", listOf("downloads"),
                """
                neri.hook('download.before', ({ song }) => Number(song.id) % 2 === 0)
                neri.on('download.finished', ({ song }) => console.log('saved ' + song.title))
                """
            ), "downloads"
        )
        assertTrue(core.mods.downloads.asks)
        assertEquals((2..40 step 2).map { it.toString() }, core.mods.downloads.allowed(songs(40)).map { it.id })
        core.mods.downloads.finished(song("2"))
        until("the saved song is reported") { "saved 歌 2" in said(id) }
        assertTrue(surface.notices.count { it.kind == ModNoticeKind.REFUSED_DOWNLOAD } in 1..2)
    }

    @Test
    fun aPortAnswersTheOwnerOfTheKey() = withPlayer {
        val free = object : NanoHTTPD(0) { override fun serve(session: IHTTPSession): Response = error("nobody asks") }.run { start(1_000, true); listeningPort.also { stop() } }
        var ports = emptyMap<String, ModPort>()
        val watching = core.mods.ports.observe { ports = it }
        val id = install(
            script(
                "port", listOf("server", "player.read"),
                "neri.server.listen({ port: $free, routes: { 'GET /now': async () => ({ json: { title: (await neri.player.current()).song?.title ?? null } }) } })"
            ), "server", "player.read"
        )
        until("the port is open") { ports[id]?.isOpen == true }
        assertEquals(ModPort(free, isOpen = true, needsKey = true, wantsLan = false, isOnLan = false, problem = null), ports[id])
        play("甲")
        playing("甲")
        val address = assertNotNull(core.mods.ports.address(id))
        assertNull(address.lan)
        val key = address.local.substringAfter("key=")
        assertEquals(401, ask("http://127.0.0.1:$free/now", "wrong").first)
        assertEquals(200 to """{"title":"甲"}""", ask("http://127.0.0.1:$free/now", key))
        core.mods.ports.renewKey(id)
        assertEquals(401, ask("http://127.0.0.1:$free/now", key).first)
        // 应用自己的端口让不出来
        core.mods.ports.reserve(free)
        core.mods.ports.reopen()
        until("the reserved port is given back") { ports[id]?.problem == "reserved" }
        watching.cancel()
    }

    private fun ask(address: String, key: String): Pair<Int, String> =
        OkHttpClient.Builder().dns { okhttp3.Dns.SYSTEM.lookup(it) }.build().newCall(Request.Builder().url(address).header("Authorization", "Bearer $key").build())
            .execute().use { it.code to it.body.string() }
}
