package moe.ouom.neriplayer.mod.authoring.script

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 竖线表示光标 */
class ScriptCompletionTest {
    private val completion = ScriptCompletion(api, chinese = true)

    private fun suggest(code: String, explicit: Boolean = false): List<ScriptSuggestion> {
        val caret = code.indexOf('|')
        val text = code.removeRange(caret, caret + 1)
        return completion.suggest(text, read(text, caret), caret, explicit)
    }

    private fun labels(code: String, explicit: Boolean = false) = suggest(code, explicit).map(ScriptSuggestion::label)

    /** 接受名字是 [label] 的一条，返回改好的代码，光标仍用竖线表示 */
    private fun accept(code: String, label: String): String {
        val caret = code.indexOf('|')
        val text = code.removeRange(caret, caret + 1)
        val chosen = completion.suggest(text, read(text, caret), caret, explicit = true).first { it.label == label }
        return StringBuilder(text).replace(chosen.from, chosen.to, chosen.text).insert(chosen.caret, "|").toString()
    }

    @Test
    fun listsWhatFollowsADot() {
        assertEquals(listOf("source", "menu", "hook", "on", "ui", "http"), labels("neri.|").take(6))
        assertEquals(listOf("toast", "text", "theme", "tab"), labels("neri.ui.t|"))
        assertEquals(listOf("get", "set", "remove", "keys"), labels("await neri.storage.|"))
        assertEquals(listOf("request"), labels("globalThis.lx.req|"))
    }

    @Test
    fun writesTheWholeCall() {
        assertEquals("neri.ui.toast('|')", accept("neri.ui.to|", "toast"))
        assertEquals("  neri.menu({\n    id: '|',\n    title: '',\n    onClick: async (song) => {\n      \n    },\n  })", accept("  neri.me|", "menu"))
        assertEquals("the brackets are already there", "neri.has|('x')", accept("neri.ha|('x')", "has"))
    }

    @Test
    fun aNameIsReplacedAsAWhole() {
        assertEquals("neri.ui.toast|('x')", accept("neri.ui.to|ast('x')", "toast"))
        assertEquals("neri.ui.theme|()", accept("neri.ui.th|eme()", "theme"))
        assertEquals("neri.on('player.state|', f)", accept("neri.on('player.s|rack', f)", "player.state"))
        assertEquals("only the name of a key changes", "neri.menu({ title|: 'x' })", accept("neri.menu({ ti|: 'x' })", "title"))
        assertEquals("nothing typed yet, so what follows stays", "neri.has('|')foo", accept("neri.|foo", "has"))
    }

    @Test
    fun theFrameOfTheLiveSoundIsKnown() {
        assertEquals(listOf("bands", "beat"), labels("neri.audio.listen({ fps: 10 }, (frame) => { frame.b|").sorted())
        assertEquals(listOf("background", "bands"), labels("neri.audio.listen({ b|").sorted())
    }

    /** 一个参数既能写名字，也能写成对象或者一串 */
    @Test
    fun aVibrationIsCompletedInEveryForm() {
        assertEquals("neri.ui.vibrate('heartbeat|')", accept("neri.ui.vibrate('hear|')", "heartbeat"))
        assertEquals(listOf("after", "curve", "feel", "strength"), labels("neri.ui.vibrate({ |", explicit = true).sorted())
        assertEquals(listOf("heartbeat", "heavy"), labels("neri.ui.vibrate([{ feel: 'he|").sorted())
        assertEquals(listOf("sharpness", "strength"), labels("neri.ui.vibrate({ curve: [{ s|").sorted())
        assertEquals(listOf("on"), labels("const phone = await neri.ui.haptics()\nphone.o|"))
    }

    @Test
    fun constructorsComeWithNew() {
        assertEquals("const u = new URL('|')", accept("const u = UR|", "URL"))
        assertEquals("const u = new URL('|')", accept("const u = new UR|", "URL"))
        assertEquals("new TextEncoder()|", accept("TextEn|", "TextEncoder"))
    }

    @Test
    fun findsACallByItsLastPart() {
        assertEquals("const r = await neri.http.fetch(|)", accept("const r = await fet|", "neri.http.fetch"))
        assertEquals("neri", labels("ne|").first())
        assertTrue("neri.ui.background" in labels("back|"))
    }

    @Test
    fun offersOnlyValidWordsInsideQuotes() {
        assertEquals(listOf("lyrics.load"), labels("neri.hook('ly|')"))
        assertEquals("neri.hook('lyrics.load|', () => {})", accept("neri.hook('|', () => {})", "lyrics.load"))
        assertEquals(
            listOf("player.track", "player.state", "player.finished", "player.completed", "player.error", "player.seeked", "player.mode", "player.quality"),
            labels("neri.on('player|")
        )
        assertEquals(listOf("cover", "lyrics", "player"), labels("neri.gesture({ area: '|' })"))
        assertEquals(listOf("player", "cover", "lyrics", "queue"), labels("neri.ui.show('|')"))
        assertEquals(listOf("off", "all", "one"), labels("neri.player.setRepeat('|')"))
        assertEquals(listOf("nav.home", "nav.explore", "nav.library", "nav.settings", "home.title"), labels("neri.ui.icon('|', x)"))
        assertEquals(listOf("player.overlay", "player.backdrop", "player.cover"), labels("neri.ui.effect('a', { slot: '|' })"))
        assertEquals(listOf("lossless"), labels("neri.source({ qualities: ['high', 'lo|'] })"))
        assertEquals(emptyList<String>(), labels("const a = 'neri.|'"))
    }

    @Test
    fun offersTheSettingsOfThisMod() {
        val header = "/**\n * @neri 1\n * @setting {\"key\":\"speed\",\"type\":\"slider\"}\n * @setting {\"type\":\"text\", \"key\": \"name\"}\n */\n"
        assertEquals(listOf("speed", "name"), labels(header + "neri.settings.get('|')"))
    }

    @Test
    fun knowsWhatAnObjectMayContain() {
        assertEquals(listOf("id", "title", "icon", "sources", "targets", "onClick"), labels("neri.menu({|"))
        assertEquals("used keys are gone", listOf("title", "icon", "sources", "targets", "onClick"), labels("neri.menu({ id: 'a', |})"))
        assertEquals(
            listOf("title", "message", "style", "icon", "image", "items", "fields", "blocks", "buttons", "confirm", "cancel"),
            labels("await neri.ui.dialog({|")
        )
        assertEquals(listOf("title", "detail", "value", "icon", "type"), labels("neri.ui.dialog({ items: [{|"))
        assertEquals(listOf("title", "detail", "value", "icon", "type"), labels("neri.ui.dialog({ fields: [{ options: [{|"))
        assertEquals(listOf("dialog", "sheet"), labels("neri.ui.dialog({ style: '|' })"))
        assertEquals(listOf("QueueMusic"), labels("neri.ui.dialog({ icon: 'Queue|' })"))
        assertEquals(listOf("update", "close", "cancelled"), labels("const progress = neri.ui.progress('x')\nprogress.|"))
        assertEquals(listOf("items", "index"), labels("const queue = await neri.player.queue()\nqueue.|"))
        assertEquals(listOf("id", "title", "songCount", "favorites"), labels("const [first] = await neri.library.playlists()\nfor (const playlist of []) playlist.|"))
        assertEquals(listOf("search", "searchKinds"), labels("neri.source({\n  name: 'x',\n  se|\n})"))
        assertEquals("neri.http.fetch(url, { method: '|', })", accept("neri.http.fetch(url, { me| })", "method"))
        assertEquals(listOf("GET", "POST"), labels("neri.http.fetch(url, { method: '|' })").take(2))
        assertEquals(listOf("key", "title", "type", "placeholder"), labels("neri.source({ login: { fields: [{ | }] } })"))
        assertEquals(listOf("text", "password", "server"), labels("neri.source({ login: { fields: [{ type: '|' }] } })"))
    }

    @Test
    fun knowsWhatACallbackReturns() {
        assertEquals(listOf("url", "urls"), labels("neri.source({ async url(song, quality) {\n  if (a) { b() }\n  return { u|"))
        assertEquals(listOf("url", "urls"), labels("neri.source({ url: async (song) => ({ u|"))
        assertEquals("id", labels("neri.source({ search: async (q) => {\n  return data.map((x) => ({ |").first())
        assertEquals("id", labels("neri.source({ async search(q) { return { items: data.songs.map((x) => ({ |").first())
        assertEquals(listOf("lyric"), labels("neri.hook('lyrics.load', async ({ lyric }) => {\n  return { l|"))
        assertEquals("a helper inside does not know", emptyList<String>(), labels("neri.source({ url: () => {\n  const f = () => {\n    return { |"))
    }

    @Test
    fun knowsWhatACallbackReceives() {
        assertEquals(listOf("song", "quality", "reason"), labels("neri.hook('playback.resolve', async ({ | }) => {})"))
        assertEquals("neri.hook('lyrics.load', ({ lyric| }) => {})", accept("neri.hook('lyrics.load', ({ ly| }) => {})", "lyric"))
        assertEquals(listOf("title"), labels("neri.menu({ onClick: (song) => { console.log(song.ti|"))
        assertEquals(listOf("artist", "album"), labels("neri.on('player.track', (state) => { state.song.a|").sortedByDescending { it })
        assertEquals(listOf("source"), labels("lx.on(lx.EVENT_NAMES.request, ({ so|"))
    }

    @Test
    fun followsAVariableToItsKind() {
        val code = "async function a() {\n  const answer = await neri.http.fetch(url)\n  answer.|"
        assertEquals(listOf("ok", "status", "headers", "url", "text", "json", "bytes"), labels(code))
        assertTrue("map" in labels("list.|"))
        val fields = "const toSong = (item) => ({ id: item.id, title: item.title, size: other.size })\nneri.http.fetch(a)\nitem.|"
        assertEquals("fields of the same variable come first", listOf("id", "title"), labels(fields).take(2))
        assertTrue("calls of the app are not fields", "fetch" !in labels(fields))
        assertTrue("the names already used in this file are known", "lastSeen" in labels("item.lastSeen = 1\nitem.la|"))
    }

    @Test
    fun completesTheHeader() {
        assertTrue("permission" in labels("/**\n * @|\n */"))
        assertEquals("/**\n * @permission |\n */", accept("/**\n * @per|\n */", "permission"))
        assertEquals(listOf("ui.menu"), labels("/**\n * @permission ui.m|\n */"))
        assertEquals("/**\n * @permission network |\n */", accept("/**\n * @permission net|\n */", "network"))
        assertEquals(
            "hosts come from the code", listOf("a.example.com"),
            labels("/**\n * @permission network b.example.com |\n */\nf('https://a.example.com/x'); f('https://b.example.com')")
        )
        assertEquals("{\"key\":\"\",\"type\":\"switch\",\"title\":\"\",\"default\":true}", suggest("/**\n * @setting |\n */").first().text)
        assertEquals("ordinary text is left alone", emptyList<String>(), labels("/**\n * @name My m|\n */"))
    }

    @Test
    fun staysQuietWhenThereIsNothingToSay() {
        assertEquals(emptyList<String>(), labels("neri.source({ name: 'x' })\n|"))
        assertEquals(emptyList<String>(), labels("// neri.|"))
        assertEquals(emptyList<String>(), labels("const a = 12|"))
        assertEquals(emptyList<String>(), labels("const ner|"))
        assertEquals("the word is already complete", emptyList<String>(), labels("let abc = 1; f(abcd|)").filter { it == "abcd" })
        assertTrue("asking for it lists everything", labels("neri.source({ name: 'x' })\n|", explicit = true).isNotEmpty())
    }

    @Test
    fun offersOwnNamesBeforeKeywords() {
        assertEquals(listOf("fetchAll"), labels("function fetchAll() {}\nfetchA|"))
        assertTrue(labels("const returned = 1\nretur|").let { it.indexOf("returned") < it.indexOf("return") })
        assertEquals("initials", "neri.crypto.randomBytes", labels("rB|").first())
    }

    @Test
    fun everythingItNamesExists() {
        val published = checkNotNull(javaClass.getResource("/api-level-1.txt")).readText().lines()
        assertEquals(published.filter { it.startsWith("neri.") }.sorted(), api.calls.map(ApiEntry::name).filter { it.startsWith("neri.") }.sorted())
        assertEquals(published.filter { it.startsWith("permission ") }.map { it.removePrefix("permission ") }, api.permissions().map(ApiEntry::name))
        assertEquals(published.filter { it.startsWith("feature ") }.map { it.removePrefix("feature ") }, api.words("#features").map(ApiEntry::name))
        val entries = api.calls + api.shapeNames().flatMap { checkNotNull(api.shape(it)).members } + api.wordLists().flatMap(api::words)
        val permissions = api.permissions().map(ApiEntry::name)
        for (entry in entries) {
            entry.needs?.let { assertTrue("${entry.name} needs $it", it in permissions) }
            (entry.args + listOfNotNull(entry.shape, entry.returns, entry.input, entry.words)).filterNot { it.isEmpty() || it.startsWith("@") }.forEach {
                if (it == ApiShapeNames.LOCAL) return@forEach
                if (it.startsWith("#")) assertTrue("${entry.name}: $it", it in api.wordLists()) else assertNotNull("${entry.name}: $it", api.shape(it))
            }
        }
    }

    @Test
    fun objectsMatchTheTypeDeclarations() {
        val types = File(System.getProperty("neri.mod.assets"), "neri-mod.d.ts").readText()
        val names = listOf(
            "Song", "SongInput", "PlaylistInput", "Stream", "Lyrics", "LoginField", "Source", "PlayerState", "RequestOptions", "Response",
            "Background", "Effect", "ScheduledLook", "MenuItem", "Dialog", "DialogItem", "Theme", "Queue", "CurrentLyrics", "LibraryPlaylist", "Finished",
            "Login", "LoginResult", "QrLogin", "QrCode", "WebLogin", "WebPage", "Account", "Platform", "PlatformPlaylist", "Match", "Task",
            "AlbumInput", "ArtistInput", "SourceTarget", "CommentInput", "AccountCard"
        )
        for (name in names) {
            val body = types.substringAfter("  interface $name {\n").substringBefore("\n  }")
            val declared = Regex("""^ {4}(\w+)\??[(:]""", RegexOption.MULTILINE).findAll(body).map { it.groupValues[1] }.toSet()
            assertEquals(name, declared, checkNotNull(api.shape(name)).members.map(ApiEntry::name).toSet())
        }
    }

    @Test
    fun bothLanguagesAreWritten() {
        val described = api.calls.filter { it.name.startsWith("neri.") || it.name.startsWith("lx.") } + api.tags + api.settings + api.snippets +
            api.permissions() + api.shapeNames().flatMap { checkNotNull(api.shape(it)).members }
        described.forEach {
            assertFalse(it.name, it.about(true).isBlank())
            assertFalse(it.name, it.about(false).isBlank() || Regex("\\p{IsHan}").containsMatchIn(it.about(false)))
        }
    }

    @Test
    fun longScriptsStayFast() {
        val block = "async function work(song) {\n  const response = await neri.http.fetch(`https://a.example.com/\${song.id}`)\n  return { id: song.id, title: 'x' }\n}\n"
        val text = block.repeat(3_000) + "neri.ui.t"
        val started = System.nanoTime()
        repeat(5) { completion.suggest(text, read(text, text.length), text.length) }
        val millis = (System.nanoTime() - started) / 5_000_000
        println("${text.length} characters: $millis ms")
        assertTrue("took $millis ms", millis < 1_000)
    }

    private object ApiShapeNames {
        const val LOCAL = ScriptApi.SETTINGS
    }

    companion object {
        val api: ScriptApi = ScriptApi.parse(File(System.getProperty("neri.mod.assets"), "api.json").readText())

        fun read(text: String, caret: Int = -1): ScriptReading = ScriptReader(text, api).read(ScriptScanner(text).scan(), caret)
    }
}
