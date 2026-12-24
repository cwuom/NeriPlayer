package moe.ouom.neriplayer.lyrics.script

import moe.ouom.neriplayer.common.locale.LanguageManager.Language
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class ChineseScriptTest {
    private fun script(appLanguage: Language, vararg system: String): ChineseScript? =
        ChineseScript.forReader(appLanguage, system.map(Locale::forLanguageTag))

    @Test
    fun `the first Chinese system language decides`() {
        assertEquals(ChineseScript.SIMPLIFIED, script(Language.SYSTEM, "zh-Hans-CN"))
        assertEquals(ChineseScript.TAIWAN, script(Language.SYSTEM, "zh-Hant-TW"))
        assertEquals(ChineseScript.HONG_KONG, script(Language.SYSTEM, "zh-Hant-HK"))
        assertEquals(ChineseScript.HONG_KONG, script(Language.SYSTEM, "zh-MO"))
        assertEquals(ChineseScript.TAIWAN, script(Language.SYSTEM, "en-US", "zh-TW", "zh-Hans-CN"))
        assertEquals(ChineseScript.TAIWAN, script(Language.SYSTEM, "zh-Hant-TW", "zh-Hant-HK"))
        assertEquals(ChineseScript.HONG_KONG, script(Language.SYSTEM, "zh-Hant-HK", "zh-Hant-TW"))
        assertEquals(ChineseScript.SIMPLIFIED, script(Language.ENGLISH, "ja-JP", "zh-Hans-SG"))
    }

    @Test
    fun `Chinese chosen inside the app wins over the system`() {
        assertEquals(ChineseScript.SIMPLIFIED, script(Language.CHINESE, "zh-Hant-TW"))
        assertEquals(ChineseScript.TAIWAN, script(Language.CHINESE_TRADITIONAL, "en-US"))
        assertEquals(ChineseScript.HONG_KONG, script(Language.CHINESE_TRADITIONAL, "zh-Hant-HK"))
        assertEquals(ChineseScript.HONG_KONG, script(Language.CHINESE_TRADITIONAL, "zh-Hans-CN", "zh-Hant-HK"))
        assertEquals(ChineseScript.HONG_KONG, script(Language.CHINESE_TRADITIONAL, "zh-Hans-HK"))
    }

    @Test
    fun `without any Chinese there is nothing to convert to`() {
        assertNull(script(Language.SYSTEM, "en-US", "ja-JP"))
        assertNull(script(Language.JAPANESE, "ja-JP"))
        assertNull(script(Language.SYSTEM))
    }
}
