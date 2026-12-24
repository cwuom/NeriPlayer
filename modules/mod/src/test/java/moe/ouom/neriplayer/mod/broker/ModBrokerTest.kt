package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.FakeServices
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.broker.data.ModConsent
import moe.ouom.neriplayer.mod.broker.data.ModConsentAction
import moe.ouom.neriplayer.mod.broker.data.ModConsentRequest
import moe.ouom.neriplayer.mod.broker.data.agree
import moe.ouom.neriplayer.mod.dialog.ModDialogReader
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 隔离进程发来的消息不可信，这里直接向入口发送脚本层不会发出的内容 */
class ModBrokerTest {
    private val services = FakeServices()
    private val data = object : ModPrivateData {
        var stored = JsonObject(emptyMap())
        override fun read(modId: String) = stored
        override fun update(modId: String, change: (JsonObject) -> JsonObject) { stored = change(stored) }
    }
    private val manifest = ModManifestParser.parse(
        neri(
            "", "permission player.control", "permission player.read", "permission library.read", "permission library.write",
            "permission ui.toast", "permission ui.dialog", "permission ui.share", "permission storage"
        )
    )
    private var mod: InstalledMod? = InstalledMod(manifest, "", enabled = true, grants = manifest.permissions.toSet())
    private val now = AtomicLong()
    private val attention = ModAttention(now::get)
    private val book = ModSongBook(services.library::rebuild)
    private val broker = ModBroker(
        { id -> mod?.takeIf { it.id == id } }, ModHttp(OkHttpClient(), LocalConnections { false }), data,
        listOf(
            SongOperations(services.all, book, attention).all, ScreenOperations(services.screen, attention, ModDialogReader { emptyList() }).all,
            PlatformOperations(services.all, book, attention, now::get) { _, message -> services.calls += "log:$message" }.all
        )
    )

    private fun send(operation: String, input: JsonElement = JsonNull): JsonElement =
        runBlocking { broker.handle(manifest.id, operation, input) }

    private fun refusal(operation: String, input: JsonElement = JsonNull): String? =
        assertThrows(IOException::class.java) { send(operation, input) }.message

    @Test
    fun onlyKnownOperationsOfARunningModAreAnswered() {
        send("player.pause")
        assertEquals(listOf("pause"), services.calls)
        assertEquals("unknown operation: files.read", refusal("files.read"))
        mod = mod?.copy(enabled = false)
        assertEquals("mod is not running", refusal("player.pause"))
        mod = null
        assertEquals("mod is not running", refusal("player.pause"))
        assertEquals(1, services.calls.size)
    }

    @Test
    fun aPermissionTurnedOffOrNeverRequestedIsRefused() {
        assertEquals(
            ModPermission.PlatformRead,
            assertThrows(ModDeniedException::class.java) { send("platform.list") }.permission
        )
        mod = mod?.copy(grants = mod?.grants.orEmpty() - ModPermission.PlayerControl.id)
        assertEquals(
            ModPermission.PlayerControl,
            assertThrows(ModDeniedException::class.java) { send("player.next") }.permission
        )
        assertEquals(emptyList<String>(), services.calls)
    }

    @Test
    fun malformedArgumentsAreRefused() {
        send("player.seek", buildJsonObject { put("positionMs", -5) })
        assertEquals(listOf("seek:0"), services.calls)
        for (input in listOf(JsonNull, buildJsonObject { put("other", 1) }, buildJsonObject { put("positionMs", "soon") })) {
            assertEquals("invalid position", refusal("player.seek", input))
        }
        assertEquals("missing argument: message", refusal("ui.toast"))
        assertEquals("missing argument: message", refusal("ui.toast", buildJsonObject { put("message", JsonNull) }))
        assertEquals("missing argument: message", refusal("ui.toast", buildJsonObject { put("message", JsonObject(emptyMap())) }))
    }

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    @Test
    fun thePlayerIsReadAsAWhole() {
        val state = send("player.current") as JsonObject
        assertEquals(
            setOf("song", "playing", "positionMs", "durationMs", "repeat", "shuffle", "speed", "preview", "reason", "message"), state.keys
        )
        assertEquals(json("1.1"), state["speed"])
        assertEquals(json("269000"), state["durationMs"])
        val queue = send("player.queue") as JsonObject
        assertEquals(json("0"), queue["index"])
        assertEquals(2, (queue["items"] as JsonArray).size)
        assertEquals("本地文件的路径不能给模组", false, "content://" in queue.toString())
        assertEquals(json("""{"lyric":"[00:01.00]故事的小黄花","translated":null,"romanized":null}"""), send("player.lyrics"))
        services.lyrics = null
        assertEquals(JsonNull, send("player.lyrics"))
        services.state = ModPlayerState(null, playing = false, positionMs = 0L)
        assertEquals(JsonNull, (send("player.current") as JsonObject)["song"])
    }

    @Test
    fun thePlayerIsControlled() {
        for (operation in listOf("play", "toggle", "next", "previous")) send("player.$operation")
        send("player.repeat", json("""{"mode":"one"}"""))
        send("player.shuffle", json("""{"enabled":true}"""))
        send("player.speed", json("""{"speed":1.5}"""))
        send("player.skipTo", json("""{"index":1}"""))
        assertEquals(listOf("play", "toggle", "next", "previous", "repeat:one", "shuffle:true", "speed:1.5", "skipTo:1"), services.calls)
        assertEquals("unknown repeat mode: twice", refusal("player.repeat", json("""{"mode":"twice"}""")))
        assertEquals("missing argument: enabled", refusal("player.shuffle", json("""{"enabled":"maybe"}""")))
        for (speed in listOf("9", "0")) assertEquals("speed must be between 0.25 and 4.0", refusal("player.speed", json("""{"speed":$speed}""")))
        assertEquals("missing argument: speed", refusal("player.speed", json("""{"speed":"fast"}""")))
        assertEquals("the queue has no song 2", refusal("player.skipTo", json("""{"index":2}""")))
        assertEquals("missing argument: index", refusal("player.skipTo", json("{}")))
    }

    @Test
    fun songsComeBackAsTheOnesTheAppKnows() {
        val items = (send("player.queue") as JsonObject)["items"]
        send("player.playSongs", json("""{"songs":$items,"index":7}"""))
        send("player.enqueue", json("""{"songs":[{"source":"netease","id":"5","title":"新歌"},{"source":"local","id":"nope"}],"next":true}"""))
        assertEquals(listOf("playSongs:晴天,我的录音:1", "enqueue:新歌:true"), services.calls)
        assertEquals("missing argument: songs", refusal("player.playSongs", json("""{"songs":"all"}""")))
        assertEquals("missing argument: next", refusal("player.enqueue", json("""{"songs":$items}""")))
        val unknown = "unknown song: pass a song the app gave you, or one of your own source"
        assertEquals(unknown, refusal("player.playSongs", json("""{"songs":[{"source":"local","id":"/data/secret"}]}""")))
        val many = List(5_001) { "{}" }.joinToString(",")
        assertEquals("up to 5000 songs at once", refusal("player.playSongs", json("""{"songs":[$many]}""")))
    }

    @Test
    fun playlistsAreReadAndChanged() {
        val playlists = send("library.playlists") as JsonArray
        assertEquals(json("""{"id":"1","title":"歌单 1","songCount":1,"favorites":true}"""), playlists.first())
        val song = (send("library.songs", json("""{"id":"1"}""")) as JsonArray).single()
        assertEquals(JsonPrimitive(true), send("library.isFavorite", json("""{"song":$song}""")))
        send("library.setFavorite", json("""{"song":$song,"favorite":false}"""))
        assertEquals(JsonPrimitive("9"), send("library.create", json("""{"title":" 新歌单 ","songs":[$song]}""")))
        assertEquals(JsonPrimitive("9"), send("library.create", json("""{"title":"空的","songs":[]}""")))
        assertEquals(JsonPrimitive(1), send("library.add", json("""{"id":"2","songs":[$song]}""")))
        send("library.remove", json("""{"id":"2","songs":[$song]}"""))
        assertEquals(listOf("favorite:晴天:false", "create:新歌单:晴天", "create:空的:", "add:2:晴天", "remove:2:晴天"), services.calls)
        for (id in listOf("77", "favorites")) assertEquals("there is no such playlist", refusal("library.songs", json("""{"id":"$id"}""")))
        assertEquals("a playlist needs a title", refusal("library.create", json("""{"title":" ","songs":[]}""")))
        assertEquals("missing argument: favorite", refusal("library.setFavorite", json("""{"song":$song}""")))
        assertThrows(IOException::class.java) { send("library.isFavorite", JsonNull) }
    }

    /** 双向同步时本地的收藏就是账号里的喜欢，只有本地歌单权限的模组不能借它改账号 */
    @Test
    fun leavingSyncedFavoritesAsksTheUser() = runBlocking {
        services.synced = true
        val song = (send("library.songs", json("""{"id":"1"}""")) as JsonArray).single()
        val unlike = "library.setFavorite" to json("""{"song":$song,"favorite":false}""")
        val remove = "library.remove" to json("""{"id":"1","songs":[$song]}""")
        for ((operation, input) in listOf(unlike, remove)) assertTrue("tapped" in refusal(operation, input).orEmpty())
        send("library.setFavorite", json("""{"song":$song,"favorite":true}"""))
        send("library.remove", json("""{"id":"2","songs":[$song]}"""))
        assertEquals("other changes stay as they were", listOf("favorite:晴天:true", "remove:2:晴天"), services.calls)
        services.calls.clear()
        attention.during(manifest.id, ModTrigger.Tap) {
            for ((operation, input) in listOf(unlike, remove)) broker.handle(manifest.id, operation, input)
            services.answer = null
            assertThrows(ModDeclinedException::class.java) { send(remove.first, remove.second) }
        }
        val question = "confirm:网易云音乐:null:晴天 - 周杰伦"
        assertEquals(listOf(question, "favorite:晴天:false", question, "remove:1:晴天", question), services.calls)
    }

    @Test
    fun aRemovalIsShownInOneLineEach() {
        val name = "晴天\n\n另外 \u202e还有\u2028一句${"长".repeat(200)}"
        val removal = ModRemoval("网易云音乐", "跑步\n用", listOf(services.song.copy(name = name)))
        assertEquals("跑步 用", removal.playlist)
        assertTrue(removal.songs.single(), removal.songs.single().startsWith("晴天 另外 还有 一句长"))
        assertEquals(120, removal.songs.single().length)
    }

    @Test
    fun aModMayOnlyInterruptRightAfterItWasUsed() {
        val late = "this only works right after the user tapped a menu item or a button of this mod, or made a gesture it took over"
        val question = json("""{"title":"确定吗"}""")
        assertEquals(late, refusal("ui.dialog", question))
        assertEquals(late, refusal("ui.copy", json("""{"text":"a"}""")))
        val slow = 1_000_000L
        runBlocking {
            attention.during(manifest.id, ModTrigger.Tap) {
                now.set(slow)
                assertEquals(JsonPrimitive(true), broker.handle(manifest.id, "ui.dialog", question))
            }
        }
        now.addAndGet(60_000L)
        send("ui.copy", json("""{"text":"歌词"}"""))
        send("ui.share", json("""{"text":"歌词"}"""))
        assertEquals(JsonPrimitive(true), send("ui.open", json("""{"url":"https://example.org/a?b=1"}""")))
        assertEquals(listOf("copy:Test:歌词", "share:歌词", "open:https://example.org/a?b=1"), services.calls)
        for (url in listOf("intent://x", "file:///data", "https://example.org/${"a".repeat(3_000)}")) {
            assertEquals("only http and https addresses can be opened", refusal("ui.open", json("""{"url":"$url"}""")))
        }
        now.addAndGet(1L)
        assertEquals(late, refusal("ui.share", json("""{"text":"歌词"}""")))
    }

    /** 弹窗要等用户回答，剪贴板和分享却是马上生效的，AI 工具试运行时没有人看着 */
    @Test
    fun aRunStartedByAnAiToolCanAskButNotCopy() = runBlocking {
        val question = json("""{"title":"确定吗"}""")
        attention.during(manifest.id, ModTrigger.Trial) {
            assertEquals(JsonPrimitive(true), broker.handle(manifest.id, "ui.dialog", question))
            for (call in listOf("ui.copy", "ui.share")) assertEquals(
                call, "a run started by an AI tool cannot copy or share, the user has to tap it on the phone", refusal(call, json("""{"text":"a"}"""))
            )
            attention.during(manifest.id, ModTrigger.Tap) {
                assertEquals(
                    "nobody can tell which of the two asked", "an AI tool is trying this mod right now, tap again when it is done",
                    refusal("ui.copy", json("""{"text":"b"}"""))
                )
                broker.handle(manifest.id, "ui.dialog", question)
            }
        }
        attention.during(manifest.id, ModTrigger.Tap) { broker.handle(manifest.id, "ui.copy", json("""{"text":"b"}""")) }
        assertEquals(listOf("copy:Test:b"), services.calls)
        val copy = json("""{"text":"c"}""")
        attention.end(manifest.id)
        attention.during(manifest.id, ModTrigger.Tap) { }
        attention.during(manifest.id, ModTrigger.Trial) {
            assertTrue("a tap from before is no answer to this run", "AI tool" in refusal("ui.copy", copy).orEmpty())
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { attention.during(manifest.id, ModTrigger.Trial) { throw CancellationException("nobody waits") } }
        }
        assertThrows("the script may still be at it", IOException::class.java) { send("ui.copy", copy) }
        attention.end(manifest.id)
        assertThrows(IOException::class.java) { send("ui.dialog", question) }
        Unit
    }

    /** 点过以后的那一分钟是留给用户的，AI 工具的试运行不能借来打开页面 */
    @Test
    fun aTrialDoesNotBorrowAnEarlierTap() = runBlocking {
        attention.during(manifest.id, ModTrigger.Tap) { assertTrue(attention.isTapped(manifest.id)) }
        assertTrue("the user may still be waiting for it", attention.isTapped(manifest.id))
        attention.during(manifest.id, ModTrigger.Trial) {
            assertFalse(attention.isTapped(manifest.id))
            attention.during(manifest.id, ModTrigger.Tap) { assertTrue(attention.isTapped(manifest.id)) }
        }
    }

    /** 关掉弹窗只是不想再被问，不等于有人替这次试运行点了头 */
    @Test
    fun closingADialogOfATrialDoesNotOpenTheAccount() = runBlocking {
        fun refused() = assertThrows(IOException::class.java) { attention.requirePerson(manifest.id) }
        services.answer = null
        attention.during(manifest.id, ModTrigger.Trial) {
            assertEquals(JsonNull, broker.handle(manifest.id, "ui.dialog", json("""{"title":"确定吗"}""")))
            refused()
            assertThrows(IOException::class.java) { send("ui.dialog", json("""{"title":"再问一次"}""")) }
            attention.during(manifest.id, ModTrigger.Tap) { refused() }
        }
        refused()
        attention.during(manifest.id, ModTrigger.Tap) { attention.requirePerson(manifest.id) }
        now.addAndGet(61_000)
        attention.requirePerson(manifest.id)
    }

    @Test
    fun closingADialogEndsTheTurn() = runBlocking {
        services.answer = null
        attention.during(manifest.id, ModTrigger.Tap) {
            val question = json("""{"title":"确定吗"}""")
            assertEquals(JsonNull, broker.handle(manifest.id, "ui.dialog", question))
            assertThrows(IOException::class.java) { runBlocking { broker.handle(manifest.id, "ui.dialog", question) } }
        }
        assertEquals("关掉以后，这一次动作结束也不再算用户刚用过", 1, services.dialogs.size)
        assertThrows(IOException::class.java) { send("ui.dialog", json("""{"title":"再来一次"}""")) }
        Unit
    }

    /** 一次点击里同时要做两件事，拒绝了第一件，排在后面的不能再跳出来 */
    @Test
    fun refusingOneQuestionEndsTheOnesThatAreWaiting() = runBlocking {
        val asked = mutableListOf<String>()
        val answer = CompletableDeferred<Boolean>()
        val consent = ModConsent { name, _ ->
            asked += name
            answer.await()
        }
        val request = ModConsentRequest(ModConsentAction.StartDownloads, listOf(services.song))
        attention.during(manifest.id, ModTrigger.Tap) {
            supervisorScope {
                val both = List(2) { async(start = CoroutineStart.UNDISPATCHED) { attention.agree(checkNotNull(mod), consent, request) } }
                answer.complete(false)
                val errors = both.map { runCatching { it.await() }.exceptionOrNull() }
                assertTrue("$errors", errors[0] is ModDeclinedException && errors[1] is ModRefusedException)
            }
        }
        assertEquals(listOf("Test"), asked)
    }

    @Test
    fun privateDataHasASizeLimit() {
        send("storage.set", buildJsonObject { put("key", "a"); put("value", 1) })
        assertEquals("storage is full", refusal("storage.set", buildJsonObject { put("key", "b"); put("value", "x".repeat(1024 * 1024)) }))
        send("storage.set", buildJsonObject { put("key", "c") })
        assertEquals(JsonNull, data.stored["c"])
        assertEquals(setOf("a", "c"), data.stored.keys)
    }
}
