package moe.ouom.neriplayer.mod.consent

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.audio.FakeLxPlatforms
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.broker.ModTrigger
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer.Allow
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer.Never
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.runtime.ModTimeoutException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 真的脚本从点击开始走完整条路：什么时候问、问几次、答了以后怎样 */
class ModQuestionsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val manager get() = harness.manager
    private val host get() = harness.services
    private val asked get() = host.consents.map { it.wish.key }

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    /** 每个菜单项是一个动作，写进日志的就是它得到的结果 */
    private fun script(version: String = "1") = neri(
        """
        const note = (name, action) => async () => {
          try { console.log(name + ' ' + await action()) } catch (error) { console.log(name + ' ' + (error.code ?? error.message)) }
        }
        const item = (id, action) => neri.menu({ id, title: id, onClick: note(id, action) })
        item('pause', () => neri.player.pause())
        item('both', async () => {
          await neri.player.pause().catch(() => {})
          return neri.permissions.request('player.volume')
        })
        item('denied then dialog', async () => {
          await neri.player.pause().catch(() => {})
          return neri.ui.dialog('再问一次')
        })
        item('dialog then denied', async () => {
          await neri.ui.dialog('先问一句')
          return neri.player.pause()
        })
        item('volume', () => neri.permissions.request('player.volume', ' 变小\n  声\u202e一点 ' + 'x'.repeat(200)))
        item('state', () => neri.permissions.state('player.volume'))
        item('bell', () => neri.settings.request('bell', 'ring'))
        item('unknown', () => neri.permissions.request('storage'))
        item('slider', () => neri.settings.request('size'))
        neri.on('player.track', note('event', () => neri.player.pause()))
        neri.hook('player.beforePlay', note('hook', () => neri.permissions.request('player.control')))
        neri.every({ id: 'daily', hours: 1, run: note('task', () => neri.player.pause()) })
        neri.source({ name: 'S', search: async () => { await note('search', () => neri.player.pause())(); return [] } })
        """,
        "version $version", "permission player.control", "permission player.volume", "permission player.read", "permission playback.modify",
        "permission ui.menu", "permission ui.dialog", "permission source",
        """setting {"key":"bell","type":"switch","title":"铃声","default":false}""",
        """setting {"key":"size","type":"slider","title":"大小","min":0,"max":3,"step":1,"default":1}"""
    )

    private val basic = setOf(ModPermission.PlayerRead, ModPermission.PlaybackModify, ModPermission.Menu, ModPermission.Source)

    private suspend fun click(item: String) = manager.runMenuItem(ID, item, host.song)

    private fun lastLine() = manager.logs.of(ID).last { !it.message.startsWith("asked for") }.message

    @Test
    fun agreeingTurnsItOnAndTheSameCallGoesOn() = runBlocking {
        harness.install(script(), basic)
        host.consent = { Allow }
        click("pause")
        assertEquals(listOf("pause"), host.calls.toList())
        assertEquals("pause null", lastLine())
        assertTrue(manager.find(ID)!!.isGranted(ModPermission.PlayerControl))
        click("pause")
        assertEquals("asked only once", listOf("player.control"), asked)
    }

    @Test
    fun neverAgainIsOfferedFromTheThirdTimeOn() = runBlocking {
        harness.install(script(), basic)
        repeat(3) { click("pause") }
        assertEquals("pause denied:player.control", lastLine())
        assertEquals(listOf(false, false, true), host.consents.map { it.canMute })
        host.consent = { Never }
        click("pause")
        assertEquals(setOf("player.control"), manager.find(ID)!!.muted)
        click("pause")
        assertEquals("nobody is asked any more", 4, asked.size)
        assertEquals("another item starts from one", false, host.consents.also { click("volume") }.last().canMute)

        harness.install(script("2"), basic)
        assertEquals("an update keeps it", setOf("player.control"), manager.find(ID)!!.muted)
        val reopened = harness.create()
        assertEquals("and so does a restart", 4, reopened.find(ID)!!.asked["player.control"])

        manager.askAgain(ID, ModWish.Permission(ModPermission.PlayerControl))
        click("pause")
        assertEquals("back to the start", false, host.consents.last().canMute)
        manager.uninstall(ID)
        harness.install(script(), basic)
        assertEquals("nothing is left after uninstalling", emptyMap<String, Int>(), manager.find(ID)!!.asked)
    }

    @Test
    fun neverIsOnlyARefusalWhileItIsNotOffered() = runBlocking {
        harness.install(script(), basic)
        host.consent = { Never }
        click("pause")
        assertEquals(emptySet<String>(), manager.find(ID)!!.muted)
    }

    @Test
    fun turningItOnByHandForgetsTheRefusals() = runBlocking {
        harness.install(script(), basic)
        repeat(2) { click("volume") }
        host.consent = { Never }
        click("volume")
        click("state")
        assertEquals("state blocked", lastLine())
        manager.setGranted(ID, ModPermission.Volume, true)
        assertEquals(emptySet<String>() to emptyMap<String, Int>(), manager.find(ID)!!.let { it.muted to it.asked })
        click("state")
        assertEquals("state granted", lastLine())
        manager.setGranted(ID, ModPermission.Volume, false)
        click("state")
        assertEquals("state denied", lastLine())
    }

    @Test
    fun oneRefusalIsEnoughForOneTap() = runBlocking {
        harness.install(script(), basic)
        click("both")
        assertEquals(listOf("player.control"), asked)
        assertEquals("both false", lastLine())
    }

    /** 弹窗和权限询问是两回事，对用户来说都是又跳出来一个 */
    @Test
    fun sayingNoToOneKindOfQuestionStopsTheOther() = runBlocking {
        harness.install(script(), basic + ModPermission.Dialog)
        click("denied then dialog")
        assertEquals(listOf("player.control"), asked)
        assertTrue(host.dialogs.isEmpty())
        assertEquals("denied then dialog the user already said no during this tap, so nothing else can be asked", lastLine())

        host.answer = null
        click("dialog then denied")
        assertEquals(listOf("先问一句"), host.dialogs.map { it.title })
        assertEquals("nothing more after the dialog", listOf("player.control"), asked)
        assertEquals("dialog then denied denied:player.control", lastLine())

        host.answer = JsonPrimitive(true)
        click("dialog then denied")
        assertEquals("the next tap starts over", listOf("player.control", "player.control"), asked)
    }

    @Test
    fun theReasonStaysOneShortLine() = runBlocking {
        harness.install(script(), basic)
        click("volume")
        val reason = host.consents.single().reason
        assertTrue(reason, reason.startsWith("变小   声一点 xxx") && reason.length == 120)
    }

    @Test
    fun aSwitchCanBeAskedForToo() = runBlocking {
        harness.install(script(), basic)
        repeat(2) { click("bell") }
        host.consent = { Never }
        click("bell")
        assertEquals(listOf("setting:bell"), manager.find(ID)!!.muted.toList())
        manager.setSetting(ID, "bell", JsonPrimitive(true))
        assertEquals("turned on by hand", emptySet<String>(), manager.find(ID)!!.muted)
        click("bell")
        assertEquals("bell true" to 3, lastLine() to asked.size)
        manager.setSetting(ID, "bell", JsonPrimitive(false))
        host.consent = { Allow }
        click("bell")
        assertEquals("bell true", lastLine())
        assertEquals(JsonPrimitive(true), manager.settings(ID)["bell"])
    }

    @Test
    fun onlyWhatTheHeaderListsCanBeAskedFor() = runBlocking {
        harness.install(script(), basic)
        click("unknown")
        assertEquals("unknown add @permission storage to the header first", lastLine())
        click("slider")
        assertEquals("slider there is no switch size in the header", lastLine())
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun nobodyIsAskedWhenNobodyWaits() = runBlocking {
        harness.install(script(), basic)
        host.consent = { Allow }
        manager.hooks.emit(ModHook.TrackChanged) { JsonNull }
        harness.waitFor("the event") { "event denied:player.control" in harness.log(ID) }
        manager.call(ID, "player.beforePlay", JsonNull, ModPermission.PlaybackModify)
        assertEquals("hook false", lastLine())
        manager.runTask(ID, "daily")
        assertEquals("task denied:player.control", lastLine())
        manager.runMenuItem(ID, "pause", ModSubject.Song(host.song), ModTrigger.Trial)
        assertEquals("an AI tool is not the user", "pause denied:player.control", lastLine())
        host.onScreen = false
        click("pause")
        assertEquals("the app is in the background", "pause denied:player.control", lastLine())
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun aPageOfTheSourceAsksOnceUntilTheAppIsClosed() = runBlocking {
        harness.install(script(), basic)
        val catalog = ModCatalog(manager, FakeLxPlatforms())
        repeat(2) { catalog.search(ID, "a", 1) }
        assertEquals("search denied:player.control", lastLine())
        assertEquals(listOf("player.control"), asked)
        click("pause")
        assertEquals("a tap may ask again", 2, asked.size)
        manager.askAgain(ID, ModWish.Permission(ModPermission.PlayerControl))
        catalog.search(ID, "b", 1)
        assertEquals("the user wants to be asked again, so the page may as well", 3, asked.size)
    }

    /** 搜索早就不等了，用户这时才点同意：以后可以用，但不能突然把歌停掉 */
    @Test
    fun agreeingTooLateOnlyTurnsItOn() = runBlocking {
        harness.install(script(), basic)
        val given = CompletableDeferred<Unit>()
        host.consent = { runBlocking { given.await() }; Allow }
        val search = async(Dispatchers.Default) {
            runCatching { manager.call(ID, "source.search", buildJsonObject { put("query", "a"); put("page", 1) }, ModPermission.Source, 2_000L, ModCaller(tapped = false)) }
        }
        assertTrue("${search.await()}", search.await().exceptionOrNull() is ModTimeoutException)
        given.complete(Unit)
        harness.waitFor("the late answer") { "search nobody is waiting for this any more" in harness.log(ID) }
        assertTrue(manager.find(ID)!!.isGranted(ModPermission.PlayerControl))
        assertEquals("nothing was paused", emptyList<String>(), host.calls.toList())
        click("pause")
        assertEquals(listOf("pause"), host.calls.toList())
    }

    /** 前面还开着别的问题，轮到这一个时发起它的搜索早就不等了 */
    @Test
    fun aQueuedQuestionIsDroppedWhenItsCallerHasLeft() = runBlocking {
        harness.install(script(), basic)
        val given = CompletableDeferred<Unit>()
        host.consent = { runBlocking { given.await() }; Allow }
        val volume = async(Dispatchers.Default) { click("volume") }
        harness.waitFor("the first question") { asked == listOf("player.volume") }
        val search = async(Dispatchers.Default) {
            runCatching { manager.call(ID, "source.search", buildJsonObject { put("query", "a"); put("page", 1) }, ModPermission.Source, 1_000L, ModCaller(tapped = false)) }
        }
        assertTrue("${search.await()}", search.await().exceptionOrNull() is ModTimeoutException)
        given.complete(Unit)
        volume.await()
        harness.waitFor("the queued question") { "search denied:player.control" in harness.log(ID) }
        assertEquals("no second question", listOf("player.volume"), asked)
        assertTrue(manager.find(ID)!!.isGranted(ModPermission.Volume))
        assertFalse(manager.find(ID)!!.isGranted(ModPermission.PlayerControl))
    }

    @Test
    fun questionsQueueUpAndOneAnswerIsEnough() = runBlocking {
        harness.install(script(), basic)
        host.consent = { Allow }
        listOf(async { click("pause") }, async { click("pause") }, async { click("pause") }).awaitAll()
        assertEquals(listOf("player.control"), asked)
        assertEquals(3, host.calls.size)
    }

    @Test
    fun aModThatWasTurnedOffMeanwhileGetsNothing() = runBlocking {
        harness.install(script(), basic)
        host.consent = { runBlocking { manager.setEnabled(ID, false) }; Allow }
        assertThrows(IOException::class.java) { runBlocking { click("pause") } }
        assertEquals(emptyList<String>(), host.calls.toList())
    }
}
