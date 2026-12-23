package moe.ouom.neriplayer.ui.viewmodel.mod

import java.io.ByteArrayInputStream
import moe.ouom.neriplayer.core.mod.ModScriptLoader
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.ui.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModFormRulesTest {
    @Test
    fun serverAddressAllowsOnlyThatHostAndPort() {
        assertEquals("192.168.1.10:5005", modServerHost(" http://192.168.1.10:5005/music "))
        assertEquals("a password must not travel in the clear by accident", "nas.local:443", modServerHost("nas.local/dav"))
        assertEquals("the mod gets the address that was allowed", "https://nas.local/dav", modServerAddress(" nas.local/dav "))
        assertEquals("http://nas.local", modServerAddress("http://nas.local"))
        assertEquals("cloud.example.com:443", modServerHost("https://cloud.example.com"))
        val rule = checkNotNull(NetworkRule.parse(checkNotNull(modServerHost("https://cloud.example.com"))))
        assertTrue(rule.matches("cloud.example.com", 443))
        assertFalse(rule.matches("cloud.example.com", 80))
        for (bad in listOf("", "   ", "ftp://a.com", "http://", "http://[::1]/")) assertNull(bad, modServerHost(bad))
    }

    @Test
    fun oversizedScriptsAreRejectedWhileReading() {
        assertEquals("中文", ModScriptLoader.read(ByteArrayInputStream("中文".toByteArray())).script)
        val endless = object : java.io.InputStream() {
            override fun read(): Int = 0
            override fun read(target: ByteArray, offset: Int, length: Int): Int = length
        }
        val error = assertThrows(ManifestException::class.java) { ModScriptLoader.read(endless) }
        assertEquals(ManifestProblem.PackageTooLarge, error.problem)
        assertTrue(ModManifestParser.MAX_SCRIPT_CHARS > 0)
    }

    @Test
    fun everyManifestProblemHasItsOwnMessage() {
        val texts = ManifestProblem.entries.map { (modManifestText(ManifestException(it, "x")) as UiText.Resource).id }
        assertEquals(texts.size, texts.toSet().size)
    }
}
