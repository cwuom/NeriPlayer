package moe.ouom.neriplayer.mod

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.ModPlayerState
import moe.ouom.neriplayer.mod.dialog.ModDialogIcon
import moe.ouom.neriplayer.mod.dialog.ModDialogStyle
import moe.ouom.neriplayer.mod.dialog.ModProgressStep
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.manifest.ModCoverPose
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModCallException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 从脚本里调用接口，一直走到应用这一侧 */
class ModApiTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val manager get() = harness.manager
    private val host get() = harness.services

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private val permissions = listOf(
        "ui.menu", "ui.dialog", "ui.share", "player.read", "player.control", "library.read", "library.write"
    ).map { "permission $it" }.toTypedArray()

    private suspend fun install(onClick: String, vararg tags: String) =
        harness.install(neri("neri.menu({ id: 'go', title: 'Go', onClick: async (song) => { $onClick } })", *permissions, *tags))

    private suspend fun click() = manager.runMenuItem(ID, "go", host.song)

    @Test
    fun aMenuItemWorksWithTheQueueAndPlaylists() = runBlocking {
        install(
            """
            const queue = await neri.player.queue()
            await neri.player.playSongs(queue, 1)
            await neri.player.enqueue(song, { next: true })
            await neri.player.enqueue(queue.items)
            await neri.player.setRepeat('all')
            await neri.player.setShuffle(true)
            await neri.player.setSpeed(1.25)
            await neri.player.toggle()
            await neri.player.skipTo(1)
            const [favorites] = await neri.library.playlists()
            const id = await neri.library.create('新歌单', await neri.library.songs(favorites.id))
            const added = await neri.library.add(id, song)
            await neri.library.remove(id, song)
            await neri.library.setFavorite(song, true)
            const { lyric } = await neri.player.lyrics()
            return [id, added, await neri.library.isFavorite(song), lyric]
            """
        )
        assertEquals("""["9",1,true,"[00:01.00]故事的小黄花"]""", click().toString())
        assertEquals(
            listOf(
                "playSongs:晴天,我的录音:1", "enqueue:晴天:true", "enqueue:晴天,我的录音:false", "repeat:all", "shuffle:true",
                "speed:1.25", "toggle", "skipTo:1", "create:新歌单:晴天", "add:9:晴天", "remove:9:晴天", "favorite:晴天:true"
            ),
            host.calls.toList()
        )
    }

    /** 用户在音源页里点的“开始漫游”，模组自己的页面里也要能有 */
    @Test
    fun aSourceStartsItsOwnRadio() = runBlocking {
        install(
            """
            const before = await neri.player.radio()
            await neri.player.startRadio()
            await neri.player.startRadio(song)
            const now = await neri.player.radio()
            await neri.player.stopRadio()
            const wrong = await neri.player.startRadio({ nothing: true }).catch((error) => error.message)
            return [before, now, wrong]
            """
        )
        val answer = "${click()}"
        assertTrue(answer, answer.startsWith("""["off","starting",""") && !answer.endsWith("null]"))
        assertEquals(listOf("radio:$ID:null", "radio:$ID:晴天", "radioStop:$ID"), host.calls.toList())
        manager.setGranted(ID, ModPermission.PlayerControl, false)
        assertThrows(IOException::class.java) { runBlocking { click() } }
        assertEquals(3, host.calls.size)
    }

    /** 种子会交给模组自己的音源，没有读取媒体库的权限时不能靠猜编号知道歌单里有什么，也不能知道别的模组看到了什么 */
    @Test
    fun aGuessedSongIsNotTakenForARadio() = runBlocking {
        val guess = ModSongs.describe(host.localSong).let { "{ id: ${it["id"]}, source: ${it["source"]} }" }
        install(
            """
            const start = (song) => neri.player.startRadio(song).then(() => 'started', (error) => error.message)
            const queue = await neri.player.queue()
            return [await start($guess), await start(queue.items[1])]
            """
        )
        manager.setGranted(ID, ModPermission.LibraryRead, false)
        val answers = "${click()}"
        assertTrue(answers, "unknown song" in answers && answers.endsWith("\"started\"]"))
        assertEquals(listOf("radio:$ID:我的录音"), host.calls.toList())
        manager.setGranted(ID, ModPermission.LibraryRead, true)
        assertEquals("""["started","started"]""", "${click()}")
    }

    @Test
    fun dialogsAskTheUserAndHandBackTheAnswer() = runBlocking {
        install(
            """
            const sure = await neri.ui.dialog('确定吗')
            const picked = await neri.ui.dialog({ title: '选一个', items: ['甲', 2, { title: '丙', value: { id: 3 } }] })
            await neri.ui.copy('文字')
            await neri.ui.share('文字')
            return [sure, picked, await neri.ui.open('https://example.org')]
            """
        )
        assertEquals("[true,true,true]", click().toString())
        assertEquals("确定吗", host.dialogs.first().title)
        assertEquals(listOf("\"甲\"", "2", """{"id":3}"""), host.dialogs.last().items.map { it.answer.toString() })
        assertEquals(listOf("copy:Test:文字", "share:文字", "open:https://example.org/"), host.calls.toList())
    }

    @Test
    fun plainTextsBecomeRowsAndButtons() = runBlocking {
        install(
            """
            return neri.ui.dialog({
              title: '挑几样', style: 'sheet', icon: { path: 'M1 1H2Z', stroke: 2 },
              fields: [{ key: 'some', type: 'choice', title: '选', multiple: true, options: ['甲', 2], default: [2] }],
              buttons: ['好', { title: '删掉', value: 0, tone: 'danger' }],
            })
            """
        )
        click()
        val dialog = host.dialogs.single()
        assertEquals(ModDialogStyle.Sheet, dialog.style)
        assertEquals(2f, (dialog.icon as ModDialogIcon.Drawn).icon.layers.single().stroke)
        assertEquals(listOf("\"甲\"", "2"), dialog.choices.single().options.map { it.answer.toString() })
        assertEquals(setOf(1), dialog.choices.single().picked)
        assertEquals(listOf("\"好\"" to false, "0" to true), dialog.buttons.map { it.answer.toString() to it.danger })
    }

    @Test
    fun progressMovesAndClosesWithTheScript() = runBlocking {
        install(
            """
            const progress = neri.ui.progress('搬家')
            for (let i = 0; i <= 200; i++) if (!progress.update(i / 200, i + ' 首')) throw new Error('closed')
            while (await neri.storage.get('seen') == null) await new Promise((done) => setTimeout(done, 5))
            progress.close()
            return [progress.cancelled, progress.update(1)]
            """, "permission storage"
        )
        val clicked = async(Dispatchers.Default) { click() }
        harness.waitFor("the last step") { host.progress.value?.step?.value == ModProgressStep(1f, "200 首") }
        assertEquals("搬家", host.progress.value?.title)
        manager.changeStorage(ID) { JsonObject(mapOf("seen" to JsonPrimitive(true))) }
        assertEquals("[false,false]", clicked.await().toString())
        harness.waitFor("the end") { host.progress.value == null }
    }

    @Test
    fun cancellingTellsTheScript() = runBlocking {
        install(
            """
            const told = []
            const progress = neri.ui.progress({ title: '搬家', onCancel: () => told.push('stop') })
            while (progress.update(null, '搬')) await new Promise((done) => setTimeout(done, 5))
            return [progress.cancelled, told]
            """
        )
        val clicked = async(Dispatchers.Default) { click() }
        harness.waitFor("the dialog") { host.progress.value != null }
        host.cancel()
        assertEquals("""[true,["stop"]]""", clicked.await().toString())
    }

    @Test
    fun aMistakeInTheProgressReachesTheScript() = runBlocking {
        install(
            """
            const progress = neri.ui.progress({ title: '搬家', icon: 'Nowhere' })
            for (;;) {
              try { progress.update(0.5) } catch (error) { return error.message }
              await new Promise((done) => setTimeout(done, 5))
            }
            """
        )
        assertEquals("\"unknown icon: Nowhere. The names are in the guide\"", click().toString())
    }

    @Test
    fun aModCannotPopUpByItself() = runBlocking {
        harness.install(neri("neri.ui.dialog('打扰一下').catch((error) => console.log(error.message))", *permissions))
        harness.waitFor("the refusal") { "right after the user tapped" in harness.log(ID) }
        assertTrue(host.dialogs.isEmpty())
    }

    @Test
    fun theLogSaysWhyATapDidNothing() = runBlocking {
        val code = "neri.menu({ id: 'go', title: '看', onClick: () => { throw new Error('nothing here') } })\n" +
            "neri.settings.onClick('open', () => missing.name)\nneri.settings.onClick('stop', () => { throw Object.assign(new Error('no'), { code: 'declined' }) })"
        val buttons = listOf("open", "stop").map { """setting {"key":"$it","type":"button","title":"做"}""" }
        harness.install(neri(code, "permission ui.menu", *buttons.toTypedArray()))
        assertThrows(ModCallException::class.java) { runBlocking { manager.runMenuItem(ID, "go", host.song) } }
        for (key in listOf("open", "stop")) assertThrows(ModCallException::class.java) { runBlocking { manager.pressSetting(ID, key) } }
        val log = harness.log(ID).lines()
        assertEquals(listOf("menu.go failed: nothing here", "    at mod.js:9"), log.take(2))
        assertTrue(log.toString(), log[2].startsWith("button.open failed: ") && "missing" in log[2] && log[3] == "    at mod.js:10")
        assertEquals("the user knows that they said no", 4, log.size)
    }

    @Test
    fun aButtonInTheSettingsRunsTheMod() = runBlocking {
        harness.install(
            neri(
                "neri.settings.onClick('clear', async () => { if (await neri.ui.dialog('清空？')) await neri.player.pause() })",
                """setting {"key":"clear","type":"button","title":"清空"}""", """setting {"key":"on","type":"switch","title":"开关"}""", *permissions
            )
        )
        manager.pressSetting(ID, "clear")
        assertEquals(listOf("pause"), host.calls.toList())
        for (key in listOf("on", "nothing")) assertEquals(
            "there is no button $key", assertThrows(IOException::class.java) { runBlocking { manager.pressSetting(ID, key) } }.message
        )
        manager.setEnabled(ID, false)
        assertThrows(IOException::class.java) { runBlocking { manager.pressSetting(ID, "clear") } }
        Unit
    }

    @Test
    fun playerEventsCarryTheWholeState() = runBlocking {
        harness.install(
            neri(
                """
                neri.on('player.state', (state) => console.log('state ' + JSON.stringify([state.song.title, state.repeat, state.speed])))
                neri.on('player.finished', ({ song, playedMs, completed }) => console.log('finished ' + [song.title, playedMs, completed]))
                """.trimIndent(),
                "permission player.read"
            )
        )
        manager.report(ModHook.StateChanged) { ModPlayerState(host.song, playing = true, positionMs = 5L, speed = 1.1f) }
        manager.reportFinished(host.song, 200_000L, completed = true)
        harness.waitFor("both events") { "finished 晴天,200000,true" in harness.log(ID) && "state [\"晴天\",\"off\",1.1]" in harness.log(ID) }
        manager.setGranted(ID, ModPermission.PlayerRead, false)
        manager.report(ModHook.StateChanged) { error("nobody is listening") }
    }

    @Test
    fun menuItemsAndTheThemeAreDeclared() = runBlocking {
        val mod = harness.install(
            neri(
                """
                neri.menu({ id: 'a', title: '给本地歌', icon: 'M0 0h24v24H0z', sources: 'local', onClick() {} })
                neri.menu({ id: 'b', title: '给所有歌', onClick() {} })
                neri.ui.theme({ color: '#4F6BED', followCover: true })
                neri.ui.schedule([{ dates: ['12-25'], theme: '#c62828' }])
                for (const color of ['red', { color: '#12' }]) {
                  try { neri.ui.theme(color) } catch (error) { console.log(error.message) }
                }
                """.trimIndent(),
                "permission ui.menu", "permission ui.theme"
            )
        )
        val (local, all) = mod.contributions.menu
        assertEquals(listOf(true, false), listOf("local", "netease").map(local::appliesTo))
        assertEquals("M0 0h24v24H0z", local.icon?.layers?.single()?.path)
        assertTrue(all.appliesTo("netease") && all.icon == null)
        assertEquals("4F6BED" to true, mod.contributions.ui.theme?.let { it.seedHex to it.followCover })
        assertEquals("C62828", mod.contributions.ui.schedule.single().theme?.seedHex)
        assertTrue(harness.log(ID), "theme color must look like '#4F6BED': #12" in harness.log(ID))
    }

    @Test
    fun aCoverMotionIsOnlyATable() = runBlocking {
        val mod = harness.install(
            neri(
                """
                for (const bad of [
                  'spin', { style: 'cube', top: 'middle' }, { poses: { 0: { scale: 2 } } }, { poses: { 3: {} } }, { poses: { 1: { opacity: 0 } } },
                  { poses: { 1: { x: 'far' } } }, { stiffness: 5 }, { poses: Object.fromEntries(Array.from({ length: 17 }, (_, index) => [(index + 1) / 10, {}])) },
                ]) {
                  try { neri.ui.coverMotion(bad) } catch (error) { console.log(error.message) }
                }
                neri.ui.coverMotion({ style: 'cube', always: true, top: 'next', stiffness: 300, damping: 0.8, poses: { 1: { x: 1.1, alpha: 0 }, '-0.5': { rotateY: '-30' } } })
                neri.ui.schedule([{ dates: ['12-25'], coverMotion: 'flip' }])
                """.trimIndent(),
                "permission ui.effect"
            )
        )
        val motion = requireNotNull(mod.contributions.ui.coverMotion)
        assertEquals(listOf("cube", "next", 300f, 0.8f, true), with(motion) { listOf(style, top, stiffness, damping, always) })
        assertEquals(setOf(ModCoverPose(1f, x = 1.1f, alpha = 0f), ModCoverPose(-0.5f, rotateY = -30f)), motion.poses.toSet())
        assertEquals(ModCoverMotion("flip"), mod.contributions.ui.schedule.single().coverMotion)
        val log = harness.log(ID)
        for (reason in listOf(
            "cover style must be one of slide, cards, stack, cube, flip, flow, zoom, fade: spin", "top must be one of near, previous, next: middle",
            "0 is where the cover rests", "the place of a cover pose must be between -2 and 2", "a cover pose takes x, y, scale",
            "cover pose x must be between -4 and 4", "stiffness must be between 40 and 2000",
            "a cover motion takes at most 16 poses"
        )) assertTrue("$reason is missing in $log", reason in log)
    }

    @Test
    fun webAndCryptoHelpersAreThere() = runBlocking {
        install(
            """
            const url = new URL('/a?b=1', 'https://example.org')
            url.searchParams.set('c', '二')
            const key = neri.bytes.from('0123456789abcdef'), iv = neri.bytes.from('abcdef012345')
            const sealed = neri.crypto.aesEncrypt('aes-128-gcm', '秘密', key, iv)
            return [
              url.href, atob(btoa('neri')), neri.crypto.sha512('').slice(0, 8), neri.crypto.hmac('sha1', 'k', 'v').length,
              neri.bytes.toString(neri.crypto.aesDecrypt('aes-128-gcm', sealed, key, iv)),
            ]
            """
        )
        assertEquals("""["https://example.org/a?b=1&c=%E4%BA%8C","neri","cf83e135",40,"秘密"]""", click().toString())
    }

    @Test
    fun songsFoundByTheModItselfCanBePlayed() = runBlocking {
        install(
            """
            neri.source({ name: '我的音源', search: () => [] })
            await neri.player.playSongs([{ id: '1', title: '自己的歌' }, { source: 'netease', id: '5', title: '平台的歌' }])
            """,
            "permission source"
        )
        click()
        assertEquals(listOf("playSongs:自己的歌,平台的歌:0"), host.calls.toList())
        assertNull(manager.find(ID)?.halt)
        assertEquals(JsonPrimitive("晴天"), manager.book.describe(host.song)["title"])
        assertEquals(2, manager.book.describe(host.queue.songs).jsonArray.map { it.jsonObject["id"] }.toSet().size)
    }
}
