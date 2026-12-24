package moe.ouom.neriplayer.mod.manifest

import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModManifestParserTest {
    private fun problem(script: String) =
        assertThrows(ManifestException::class.java) { ModManifestParser.parse(script) }.problem

    @Test
    fun readsEveryField() {
        val manifest = ModManifestParser.parse(
            neri(
                "", "version 1.2.0", "author me", "description does things", "homepage https://example.com",
                "update https://example.com/a.js", "permission network api.example.com *.cdn.example.com",
                "permission network other.example.com:8443", "permission storage",
                """setting {"key":"q","type":"select","title":"Quality","options":[{"value":"a"}],"default":"a"}"""
            )
        )
        assertEquals(ModKind.Neri, manifest.kind)
        assertEquals("1.2.0", manifest.version)
        assertEquals("https://example.com/a.js", manifest.updateUrl)
        assertEquals(setOf(ModPermission.Network, ModPermission.Storage), manifest.requestedPermissions)
        assertEquals(listOf("api.example.com", "*.cdn.example.com", "other.example.com:8443"), manifest.networkHosts)
        assertEquals("a", manifest.settings.single().options.single().title)
    }

    @Test
    fun scriptWithoutNeriTagIsAnLxSourceWithItsRealReach() {
        val script = "/*\r\n * @name A very long name that keeps going on\r\n * @author me\r\n */\r\n"
        val manifest = ModManifestParser.parse(script)
        assertEquals(ModKind.Lx, manifest.kind)
        assertEquals(24, manifest.name.length)
        assertEquals(listOf("*"), manifest.networkHosts)
        assertEquals(manifest.id, ModManifestParser.parse("$script//v2").id)
    }

    @Test
    fun lxNameMayFollowACompatibilityShim() {
        val shim = "/* ===== shim for old WebViews ===== */\nif (!Array.from) { Array.from = function () {} }\n"
        val source = "/*\n * @name Late Source\n * @version 1.1.0\n */\nvar lx = globalThis.lx\n"
        val manifest = ModManifestParser.parse(shim + source)
        assertEquals("Late Source" to "1.1.0", manifest.name to manifest.version)
        assertEquals(ModManifestParser.parse(source).id, manifest.id)
        // 只有开头的注释能申请 NeriPlayer 的权限，藏在后面的不算
        assertEquals(ModKind.Lx, ModManifestParser.parse(shim + neri("", "permission storage")).kind)
    }

    @Test
    fun lxScriptWithoutANameGetsOneAndKeepsItWhenEdited() {
        val first = ModManifestParser.parse("/* hi */\nlx.on()")
        assertTrue(first.name.matches(Regex("user_api_[0-9a-f]{6}")))
        assertFalse(first.id == ModManifestParser.parse("/* hi */\nlx.send()").id)
        assertEquals(first.id, ModManifestParser.parse("/* hi */\nlx.send()", knownName = first.name).id)
    }

    @Test(timeout = 5_000)
    fun unterminatedCommentsAreReadOnlyOnce() {
        val name = ModManifestParser.parse("/* */" + "/*".repeat(ModManifestParser.MAX_SCRIPT_CHARS / 2 - 3)).name
        assertTrue(name.startsWith("user_api_"))
    }

    @Test
    fun picksTheTextForTheLanguageAndFallsBackToTheMainOne() {
        val script = neri(
            "", "description 说明", "description:en English", "description:zh-TW 說明",
            """setting {"key":"q","type":"switch","title":"开关","title:en":"Switch"}"""
        )
        fun read(language: String) = ModManifestParser.parse(script, language).let { it.description to it.settings.single().title }
        assertEquals("English" to "Switch", read("en-GB"))
        assertEquals("說明" to "开关", read("zh-TW"))
        assertEquals("说明" to "开关", read("zh-CN"))
        assertEquals("說明" to "开关", read("zh-Hant"))
        assertEquals("说明" to "开关", read(""))
    }

    /** 应用有 15 种语言，模组多半只写中文和英文，别的语言看英文比看中文强 */
    @Test
    fun otherLanguagesReadTheEnglishTextWhenTheirOwnIsMissing() {
        val both = neri("", "description 说明", "description:en English", "description:fr Français")
        assertEquals("English", ModManifestParser.parse(both, "ja").description)
        assertEquals("Français", ModManifestParser.parse(both, "fr-CA").description)
        assertEquals("说明", ModManifestParser.parse(both, "zh-Hant").description)
        assertEquals("说明", ModManifestParser.parse(neri("", "description 说明"), "ja").description)
    }

    /** 换一种界面语言，要的权限和模组的标识都不能变 */
    @Test
    fun onlyWhatIsShownToTheUserDependsOnTheLanguage() {
        val script = neri("", "permission storage", "permission:en network *", "id:en com.other", "version:en 9", "author:en Me")
        val manifest = ModManifestParser.parse(script, "en")
        assertEquals(setOf("storage"), manifest.permissions.toSet())
        assertEquals(ModManifestParser.parse(script, "zh").id to "Me", manifest.id to manifest.author)
        assertFalse(manifest.version == "9")
        val lx = "/**\n * @name 源\n * @name:en Source\n */"
        val (chinese, english) = listOf("zh", "en").map { ModManifestParser.parse(lx, it) }
        assertEquals(chinese.id, english.id)
        assertEquals("源" to "Source", chinese.name to english.name)
    }

    @Test
    fun anOversizedIconIsIgnoredInsteadOfBlockingTheInstallation() {
        assertEquals("M0 0h1v1z", ModManifestParser.parse(neri("", "icon M0 0h1v1z", "color #ABCDEF")).icon)
        assertEquals("", ModManifestParser.parse(neri("", "icon M" + "0 ".repeat(5000))).icon)
    }

    @Test
    fun rejectsWhatItCannotHonour() {
        assertEquals(ManifestProblem.MissingHeader, problem("console.log(1)"))
        assertEquals(ManifestProblem.MissingHeader, problem("/* never closed"))
        assertEquals(ManifestProblem.MissingName, problem("/**\n * @neri 1\n * @id a.b\n */"))
        assertEquals(ManifestProblem.UnsupportedApi, problem("/**\n * @neri 99\n */"))
        assertEquals(ManifestProblem.UnsupportedApi, problem("/**\n * @neri one\n */"))
        assertEquals(ManifestProblem.InvalidId, problem("/**\n * @neri 1\n * @id ${"a".repeat(64)}.b\n */"))
        assertEquals(ManifestProblem.InvalidId, problem("/**\n * @neri 1\n * @id ../../x\n * @name x\n */"))
        assertEquals("the app keeps its own files next to the mods", ManifestProblem.InvalidId, problem("/**\n * @neri 1\n * @id index.json\n * @name x\n */"))
        assertEquals("a longer one cannot be mistaken for a file", "com.example.json", ModManifestParser.parse("/**\n * @neri 1\n * @id com.example.json\n * @name x\n */").id)
        assertEquals(ManifestProblem.UnknownPermission, problem(neri("", "permission root")))
        assertEquals(ManifestProblem.InvalidHost, problem(neri("", "permission network")))
        assertEquals(ManifestProblem.InvalidHost, problem(neri("", "permission network *.com")))
        assertEquals(ManifestProblem.InvalidHost, problem(neri("", "permission network https://a.com/x")))
        assertEquals(ManifestProblem.InvalidUpdateUrl, problem(neri("", "update http://example.com/a.js")))
        assertEquals(ManifestProblem.InvalidSetting, problem(neri("", "setting {oops")))
        for (setting in listOf(
            """{"key":"a","type":"select","title":"A"}""", """{"key":"1a","type":"switch","title":"A"}""",
            """{"key":"a","type":"switch","title":" "}""", """{"key":"a","type":"slider","title":"A","min":2,"max":1}""",
            """{"key":"a","type":"slider","title":"A","min":0,"max":1,"step":-1}""",
            """{"key":"a","type":"slider","title":"A","min":0,"max":1e300}""",
            """{"key":"a","type":"slider","title":"A","min":1,"max":1.000000000001}"""
        )) assertEquals(setting, ManifestProblem.InvalidSetting, problem(neri("", "setting $setting")))
        val switch = """setting {"key":"a","type":"switch","title":"A"}"""
        assertEquals(ManifestProblem.InvalidSetting, problem(neri("", switch, switch)))
        val many = Array(65) { switch.replace("\"a\"", "\"a$it\"") }
        assertEquals(ManifestProblem.InvalidSetting, problem(neri("", *many)))
        assertEquals(ManifestProblem.TooLarge, problem("/*" + " ".repeat(ModManifestParser.MAX_SCRIPT_CHARS)))
    }

    /** 地址由用户在登录表单里填写的模组，不需要事先写明网站 */
    @Test
    fun networkWithoutHostsIsOnlyForModsWithALogin() {
        val manifest = ModManifestParser.parse(neri("", "permission network", "permission account"))
        assertEquals(emptyList<String>(), manifest.networkHosts)
        assertEquals(setOf(ModPermission.Network, ModPermission.Account), manifest.requestedPermissions)
    }

    @Test
    fun hostRulesMatchExactlyWhatTheySay() {
        val wildcard = checkNotNull(NetworkRule.parse("*.example.com"))
        assertTrue(wildcard.matches("a.example.com", 443))
        assertTrue(wildcard.matches("A.B.Example.com.", 443))
        assertFalse(wildcard.matches("example.com", 443))
        assertFalse(wildcard.matches("evilexample.com", 443))
        val port = checkNotNull(NetworkRule.parse("example.com:8443"))
        assertTrue(port.matches("example.com", 8443))
        assertFalse(port.matches("example.com", 443))
        assertEquals(port, NetworkRule.parse(" EXAMPLE.com:8443 "))
        assertEquals(port.hashCode(), NetworkRule.parse("example.com:8443").hashCode())
        assertFalse(port == wildcard)
        assertEquals("*.example.com", wildcard.toString())
        assertTrue(checkNotNull(NetworkRule.parse("*")).matches("anything.test", 1))
        assertNull(NetworkRule.parse("example.com:99999"))
        assertNull(NetworkRule.parse("example.com:0"))
        assertNull(NetworkRule.parse("example.com:http"))
        assertNull(NetworkRule.parse("[::1]:80"))
        assertNull(NetworkRule.parse("example..com"))
        assertNull(NetworkRule.parse("a b.com"))
    }
}
