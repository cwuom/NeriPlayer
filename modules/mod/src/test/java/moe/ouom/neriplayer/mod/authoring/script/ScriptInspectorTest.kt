package moe.ouom.neriplayer.mod.authoring.script

import java.io.File
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind.Manifest
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind.MissingHost
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind.MissingPermission
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind.UndeclaredSetting
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind.UnknownCall
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind.UnknownTag
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind.UnusedPermission
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ScriptInspectorTest {
    private val inspector = ScriptInspector(ScriptCompletionTest.api)

    private fun inspect(text: String) = inspector.inspect(text, ScriptCompletionTest.read(text))

    private fun mod(body: String, vararg tags: String) =
        "/**\n * @neri 1\n * @id com.example.a\n * @name A\n${tags.joinToString("") { " * $it\n" }} */\n$body"

    private fun kinds(text: String) = inspect(text).map { it.kind to it.detail }

    private fun fixed(text: String): String {
        var current = text
        while (true) {
            val edit = inspect(current).firstNotNullOfOrNull(ScriptProblem::fix) ?: return current
            current = current.replaceRange(edit.from, edit.to, edit.text)
        }
    }

    @Test
    fun pointsAtTheBrokenHeaderLine() {
        assertEquals(1, inspect("const a = 1").single().line)
        val problems = inspect("/**\n * @neri 1\n * @id com.example.a\n * @name A\n * @permission nothing\n */")
        assertEquals(listOf(Manifest), problems.map(ScriptProblem::kind))
        assertEquals(5, problems.single().line)
        assertNotNull(problems.single().manifest)
        assertEquals(3, inspect("/**\n * @neri 1\n * @id A\n * @name A\n */").single().line)
        assertEquals(6, inspect(mod("", "@name:en B", "@update http://a.example")).first().line)
    }

    @Test
    fun missingPermissionsAreAddedWithTheirHosts() {
        val text = mod("neri.hook('lyrics.load', () => neri.http.fetch('https://a.example.com/x'))\nneri.http.fetch(`https://b.example.com:81/\${id}`)")
        assertEquals(listOf(MissingPermission to "lyrics.modify", MissingPermission to "network"), kinds(text))
        val repaired = fixed(text)
        assertEquals(emptyList<Any>(), kinds(repaired))
        val manifest = ModManifestParser.parse(repaired)
        assertEquals(listOf("lyrics.modify", "network"), manifest.permissions)
        assertEquals(listOf("a.example.com", "b.example.com:81"), manifest.networkHosts)
    }

    @Test
    fun hostsOutsideTheListAreReported() {
        val text = mod("f('https://a.example.com', 'http://c.example.com/x', 'https://x.b.example.com')\nneri.http.fetch(u)", "@permission network *.b.example.com")
        assertEquals(listOf(MissingHost to "a.example.com", MissingHost to "c.example.com"), kinds(text))
        assertEquals(listOf("*.b.example.com", "a.example.com", "c.example.com"), ModManifestParser.parse(fixed(text)).networkHosts)
        assertEquals(emptyList<Any>(), kinds(mod("neri.http.fetch('https://a.example.com')", "@permission network *")))
    }

    /** 允许谁来访问这个端口，和模组自己要访问谁是两回事 */
    @Test
    fun websitesThatMayVisitAreNoHostsOfTheMod() {
        for (origins in listOf("'https://a.example.com'", "['https://a.example.com', 'https://b.example.com']")) {
            val text = mod("neri.server.listen({ port: 8790, origins: $origins, onRequest: () => neri.http.fetch('https://c.example.com') })", "@permission server", "@permission network d.example.com")
            assertEquals(listOf(MissingHost to "c.example.com"), kinds(text).filter { it.first == MissingHost })
        }
        val text = mod("neri.http.fetch({ urls: ['https://a.example.com'] })", "@permission network d.example.com")
        assertEquals("other lists count", listOf(MissingHost to "a.example.com"), kinds(text).filter { it.first == MissingHost })
    }

    @Test
    fun aSignInFormNeedsTheAccountPermission() {
        val text = mod("neri.source({ name: 'x', login: { fields: [] } })", "@permission source")
        assertEquals(listOf(MissingPermission to "account"), kinds(text))
    }

    @Test
    fun misspelledCallsAreRenamed() {
        val text = mod("neri.ui.tost('x')\nneri.storage.nothing()", "@permission ui.toast", "@permission storage")
        val problems = inspect(text)
        assertEquals(listOf(UnknownCall to "neri.ui.tost", UnknownCall to "neri.storage.nothing"), problems.take(2).map { it.kind to it.detail })
        assertEquals("toast", problems[0].fix?.text)
        assertNull(problems[1].fix)
        assertEquals(8, problems[0].line)
    }

    @Test
    fun settingsAndTagsAreChecked() {
        val text = mod("neri.settings.get('speed')\nneri.ui.toast('a')", "@permision ui.toast")
        assertEquals(setOf(UndeclaredSetting to "speed", UnknownTag to "permision", MissingPermission to "ui.toast"), kinds(text).toSet())
        assertEquals(listOf("speed"), ModManifestParser.parse(fixed(text)).settings.map { it.key })
        assertEquals("unrelated tags are allowed", emptyList<Any>(), kinds(mod("", "@license MIT")))
    }

    @Test
    fun permissionsNobodyUsesCanBeRemoved() {
        val text = mod("neri.menu({ id: 'a', title: 'a', onClick() {} })", "@permission ui.menu", "@permission storage")
        assertEquals(listOf(UnusedPermission to "storage"), kinds(text))
        assertEquals(listOf("ui.menu"), ModManifestParser.parse(fixed(text)).permissions)
        assertEquals("an alias counts as use", emptyList<Any>(), kinds(mod("const { fetch } = neri.http; fetch(u)", "@permission network a.example.com")))
    }

    @Test
    fun askingForAPermissionOrAnOptionNeedsItInTheHeader() {
        val text = mod("neri.permissions.request('storage')\nneri.settings.request('bell')")
        assertEquals(setOf(MissingPermission to "storage", UndeclaredSetting to "bell"), kinds(text).toSet())
        assertEquals("asking counts as use", emptyList<Any>(), kinds(fixed(text)))
    }

    @Test
    fun askingWhetherAFeatureExistsNeedsNothing() {
        assertEquals(emptyList<Any>(), kinds(mod("neri.has('player.track')")))
    }

    @Test
    fun publishedExamplesHaveNoProblems() {
        val scripts = checkNotNull(File(System.getProperty("neri.mod.docs"), "examples").listFiles()).filter { it.extension == "js" } +
            checkNotNull(File(System.getProperty("neri.mod.assets"), "bundled").listFiles())
        for (script in scripts) assertEquals(script.name, emptyList<String>(), inspect(script.readText()).map { "${it.line} ${it.kind} ${it.detail}" })
    }

    @Test
    fun outlinesTheScript() {
        val text = """
            // ---------- Tools ----------
            async function getJson(url) {}
            const toSong = (item) => ({})
            const LIMIT = 5
            neri.source({
              name: 'x',
              async search(query) {
                // TODO: ask your server
              },
              url: async (song) => song.id,
            })
            neri.hook('lyrics.load', () => {})
        """.trimIndent()
        assertEquals(
            listOf(
                "Section Tools 1 0", "Function getJson 2 0", "Function toSong 3 0", "Registration source 5 0", "Function search 7 1",
                "Todo ask your server 8 1", "Function url 10 1", "Registration hook lyrics.load 12 0"
            ),
            ScriptOutline.of(text).map { "${it.kind} ${it.name} ${it.line} ${it.depth}" }
        )
        assertEquals(
            "files that others import", listOf("getJson", "toSong", "Player", "main"),
            ScriptOutline.of("export async function getJson(url) {}\nexport const toSong = (item) => ({})\nexport class Player {}\nexport default function main() {}").map(OutlineItem::name)
        )
    }
}
