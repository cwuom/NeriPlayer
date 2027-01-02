package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.library.Dislike
import moe.ouom.neriplayer.kmp.library.DislikeRule
import moe.ouom.neriplayer.kmp.mod.ModNeeds
import moe.ouom.neriplayer.kmp.mod.ModShownText
import moe.ouom.neriplayer.kmp.playback.RepeatMode

/** 模组收得到播放器和手机上的哪些变化，以及播放时要问它的几件事 */
internal class ModSignalsTest : ModPlayerCase() {
    private val queue: List<String> get() = core.player.current.queue.songs.map { it.title }

    @Test
    fun aModHearsWhatHappensToThePlayerAndThePhone() = withPlayer {
        var needs = ModNeeds()
        val watching = core.mods.device.observeNeeds {
            needs = it
            if (it.volume) core.mods.device.volumeChanged(0.4)
            if (it.power) core.mods.device.powerChanged(isCharging = false, savesPower = true)
        }
        assertEquals(ModNeeds(), needs)
        val id = install(
            script(
                "ears", listOf("player.read", "device.state"),
                """
                neri.on('player.mode', ({ repeat, shuffle, speed }) => console.log('mode ' + repeat + ' ' + shuffle + ' ' + speed))
                neri.on('player.seeked', ({ song, positionMs }) => console.log('seeked ' + song.title + ' ' + positionMs))
                neri.on('player.error', ({ song, reason }) => console.log('error ' + song.title + ' ' + reason))
                neri.on('timer.changed', ({ mode, totalMs }) => console.log('timer ' + mode + ' ' + totalMs))
                neri.on('output.changed', (event) => console.log('output ' + JSON.stringify(event)))
                neri.on('volume.changed', ({ volume }) => console.log('volume ' + volume))
                neri.on('network.changed', (event) => console.log('network ' + JSON.stringify(event)))
                neri.on('power.changed', (event) => console.log('power ' + JSON.stringify(event)))
                neri.on('app.theme', (event) => console.log('theme ' + JSON.stringify(event)))
                """
            ), "player.read", "device.state"
        )
        until("the volume and the battery are watched") { needs == ModNeeds(volume = true, power = true) }
        withContext(main) {
            core.mods.device.outputChanged("wired")
            core.mods.device.networkChanged(isOnline = true, isCellular = true, isMetered = true)
            core.mods.device.themeChanged(true)
        }
        play("甲", "乙")
        playing("甲")
        withContext(main) {
            core.player.setRepeat(RepeatMode.ONE)
            core.player.seekTo(30_000)
            core.player.sleepAfter(1, finishesSong = false)
        }
        until("everything was heard") { listOf("mode one", "seeked", "timer countdown 60000", "output", "volume", "network", "power", "theme").all { wanted -> said(id).any { it.startsWith(wanted) } } }
        assertTrue("seeked 甲 30000" in said(id))
        assertTrue(said(id).last { it.startsWith("output") }.contains("wired"))
        assertTrue(said(id).last { it.startsWith("network") }.contains("cellular"))
        assertTrue(said(id).last { it.startsWith("power") }.contains("true"))
        withContext(main) { core.mods.device.volumeChanged(0.75) }
        until("the new volume is told") { said(id).count { it.startsWith("volume") } == 2 }
        core.mods.setOn(id, false)
        until("nothing is watched any more") { needs == ModNeeds() }
        watching.cancel()
    }

    /** 装上时应用早就开着，不算赶上了这次启动 */
    @Test
    fun aModHearsThatTheAppWasOpenedAnew() {
        var id = ""
        withMods {
            id = install(
                script(
                    "opened", listOf("device.state"),
                    """
                    neri.on('app.started', ({ startedAt }) => console.log('started ' + (startedAt === neri.app.startedAt)))
                    neri.on('app.visible', ({ visible }) => console.log('visible ' + visible))
                    """
                ), "device.state"
            )
            until("the current state was told") { "visible true" in said(id) }
            assertFalse(said(id).any { it.startsWith("started") })
        }
        withMods {
            until("the start was told") { "started true" in said(id) }
            assertEquals(1, said(id).count { it.startsWith("started") })
        }
    }

    @Test
    fun aModKeepsAnEndingQueueGoing() = withPlayer {
        install(
            script(
                "endless", listOf("playback.modify", "player.read"),
                """
                let asked = 0
                neri.hook('queue.ending', async ({ song }) => {
                  asked++
                  const items = (await neri.player.queue()).items
                  return asked === 1 ? [items[0], { ...items[0], title: '丙' }] : null
                })
                """
            ), "playback.modify", "player.read"
        )
        play("甲", "乙")
        playing("甲")
        delay(2_600)
        // 不是最后一首，不问
        assertEquals(listOf("甲", "乙"), queue)
        withContext(main) { core.player.next() }
        playing("乙")
        delay(2_800)
        // 给的都是队列里已经有的，不重复接上
        assertEquals(listOf("甲", "乙"), queue)
    }

    @Test
    fun dislikedSongsAModGivesAreLeftOut() = withPlayer {
        val id = install(
            script(
                "endless", listOf("playback.modify", "player.read"),
                """
                let known = []
                neri.hook('queue.ending', async ({ song }) => {
                  const { items } = await neri.player.queue()
                  if (items.length > 2) known = items
                  console.log('asked at ' + song.title)
                  return known.filter((it) => it.title !== song.title)
                })
                """
            ), "playback.modify", "player.read"
        )
        suspend fun asked(title: String, times: Int) = until("the mod is asked at $title $times times") { said(id).count { it == "asked at $title" } == times }
        delay(300)
        play("丙", "丁", "戊", index = 2)
        asked("戊", 1)
        core.dislikes.toggle(file("丙"))
        play("甲")
        until("only the others are added") { queue == listOf("甲", "丁", "戊") }

        // 一首都不剩时等着，有放出来的再问
        core.dislikes.toggle(file("丁"))
        core.dislikes.toggle(file("戊"))
        play("乙")
        asked("乙", 1)
        delay(500)
        assertEquals(listOf("乙"), queue)
        core.dislikes.toggle(file("丁"))
        until("the freed song is added") { queue == listOf("乙", "丁") }
        assertEquals(2, said(id).count { it == "asked at 乙" })
    }

    /** 放出一首后再问，模组正好没答上来，剩下的放出来时还要再问 */
    @Test
    fun anEmptyAnswerKeepsWaitingForTheOtherSongs() = freesOneByOne(whileAsking = false)

    /** 第二首在模组还没答的时候就放出来了，也不能漏掉 */
    @Test
    fun aSongFreedWhileTheModIsAskedCounts() = freesOneByOne(whileAsking = true)

    /** 第二次答的是另一首，也拦着。第一次拦下的放出来时还要再问 */
    @Test
    fun aSecondAnswerKeepsWaitingForTheFirstSongs() = freesOneByOne(whileAsking = false, second = "丙")

    /** 第二次问时模组只答 [second]，没有就是什么也没答 */
    private fun freesOneByOne(whileAsking: Boolean, second: String? = null) = withPlayer {
        val id = install(
            script(
                "forgetful", listOf("playback.modify", "player.read"),
                """
                let known = []
                let asked = 0
                neri.hook('queue.ending', async ({ song }) => {
                  const { items } = await neri.player.queue()
                  if (items.length > 1) known = items
                  if (song.title !== '乙') return null
                  asked += 1
                  console.log('asked ' + asked)
                  if (asked !== 2) return known.filter((it) => it.title !== '丙')
                  await new Promise((resolve) => setTimeout(resolve, 600))
                  return known.filter((it) => it.title === '丙')
                })
                """
            ), "playback.modify", "player.read"
        )
        suspend fun asked(times: Int) = until("the mod is asked $times times") { "asked $times" in said(id) }
        delay(300)
        val all = listOfNotNull(second, "丁", "戊")
        play(*all.toTypedArray(), index = all.lastIndex)
        delay(3_000)
        for (title in all) core.dislikes.toggle(file(title))
        play("乙")
        asked(1)
        delay(500)
        core.dislikes.toggle(file("丁"))
        asked(2)
        if (!whileAsking) delay(1_200)
        assertEquals(listOf("乙"), queue)
        core.dislikes.toggle(file("戊"))
        until("the other song is added") { queue == listOf("乙", "丁", "戊") }
    }

    /** 同一首歌后面问第二次才出现的歌，它的条目也要算一次；前面算过的不再算 */
    @Test
    fun everyEntryCountsOnceAfterTheSameSong() = withPlayer {
        val id = install(
            script(
                "late", listOf("playback.modify", "player.read"),
                """
                let known = []
                let asked = 0
                neri.hook('queue.ending', async ({ song }) => {
                  const { items } = await neri.player.queue()
                  if (items.length > 2) known = items
                  console.log('asked at ' + song.title)
                  if (song.title !== '乙') return null
                  asked += 1
                  return known.filter((it) => it.title !== (asked === 1 ? '戊' : '丙'))
                })
                """
            ), "playback.modify", "player.read"
        )
        var list = emptyList<Dislike>()
        val watching = core.dislikes.observe { list = it }
        fun skipped(title: String) = list.firstOrNull { it.key == file(title).key }?.skipped
        delay(300)
        play("丙", "丁", "戊", index = 2)
        until("the mod is asked") { "asked at 戊" in said(id) }
        for (title in listOf("丙", "丁", "戊")) core.dislikes.toggle(file(title))
        until("all are on the list") { list.size == 3 }
        core.dislikes.apply(DislikeRule(isPermanent = false, skips = 3, days = 0), list.filter { it.key != file("丙").key }.map { it.id })
        play("乙")
        until("the first answer is counted") { skipped("丁") == 1 }
        core.dislikes.toggle(file("丙"))
        until("the song that came later is counted") { skipped("戊") == 1 }
        assertEquals(1, skipped("丁"))
        watching.cancel()
    }

    /** 后面的歌都标成不喜欢，就是放到结尾了 */
    @Test
    fun aQueueWithOnlyDislikedSongsLeftIsEnding() = withPlayer {
        val id = install(script("ear", listOf("playback.modify"), "neri.hook('queue.ending', ({ song }) => { console.log('asked at ' + song.title); return null })"), "playback.modify")
        delay(300)
        play("甲", "乙")
        playing("甲")
        delay(2_600)
        assertFalse("asked at 甲" in said(id))
        core.dislikes.toggle(file("乙"))
        until("the mod is asked") { "asked at 甲" in said(id) }
    }

    @Test
    fun aModDecidesWhatIsRememberedAndWhatIsWrittenOutside() = withPlayer {
        install(
            script(
                "words", listOf("history.modify", "metadata.modify", "ui.share", "downloads"),
                """
                neri.hook('history.record', ({ song }) => song.title !== '白噪音')
                neri.hook('notification.text', ({ song, output }) => ({ title: song.title + '!', subtitle: output }))
                neri.hook('share.text', ({ song, text, url }) => song.title + ' / ' + song.artist + ' / ' + url)
                neri.hook('download.tags', ({ song }) => ({ title: song.title.replace(' (Live)', '') }))
                """
            ), "history.modify", "metadata.modify", "ui.share", "downloads"
        )
        var shownText: ModShownText? = null
        val watching = core.mods.observeShownText { shownText = it }
        withContext(main) { core.mods.device.outputChanged("bluetooth") }
        play("白噪音", "乙")
        playing("白噪音")
        until("the text is written") { shownText?.title == "白噪音!" }
        assertEquals("bluetooth", shownText?.subtitle)
        listen(1..12)
        withContext(main) { core.player.next() }
        playing("乙")
        listen(1..12)
        until("the second song is remembered") { core.recentlyPlayed(9).any { it.song.title == "乙" } }
        assertFalse(core.recentlyPlayed(9).any { it.song.title == "白噪音" })

        assertTrue(core.mods.changesSharedText)
        assertEquals("甲 / 歌手 / https://example.com/1", core.mods.sharedText(file("甲"), "原来的文字", "https://example.com/1"))
        assertEquals("夜曲", core.mods.downloads.tagged(file("夜曲 (Live)")).title)

        core.mods.setOn("com.example.words", false)
        until("the text is the app's again") { shownText == null }
        assertFalse(core.mods.changesSharedText)
        assertEquals("夜曲 (Live)", core.mods.downloads.tagged(file("夜曲 (Live)")).title)
        assertNull(surface.question)
        watching.cancel()
    }

    @Test
    fun aFeelBecomesBeatsThatNeverLastLongerThanASecond() = withPlayer {
        val id = install(
            script("buzz", listOf("ui.menu", "ui.vibrate"), "neri.menu({ id: 'go', title: '震', onClick: async () => { neri.ui.vibrate('heartbeat'); console.log('done') } })"),
            "ui.vibrate"
        )
        runOnlyMenu(file("甲"))
        until("the phone was asked") { surface.beats.isNotEmpty() }
        assertTrue(surface.beats.all { it.atMs + it.millis <= 1_000 && it.strength in 0.0..1.0 && it.sharpness in 0.0..1.0 }, surface.beats.toString())
        assertEquals(surface.beats.sortedBy { it.atMs }, surface.beats)
        until("the mod went on") { "done" in said(id) }
    }
}
