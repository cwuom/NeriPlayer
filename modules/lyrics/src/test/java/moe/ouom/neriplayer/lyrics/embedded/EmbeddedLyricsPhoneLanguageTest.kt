package moe.ouom.neriplayer.lyrics.embedded

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** 单独一个文件：EmbeddedLyricsCompatibilityTest 也在苹果平台上编译，那边没有 java.util.Locale */
class EmbeddedLyricsPhoneLanguageTest {
    @Test
    fun `car players get plain digits when the phone language has its own digits`() {
        val previous = Locale.getDefault()
        try {
            listOf("ar-EG", "fa-IR").forEach { language ->
                Locale.setDefault(Locale.forLanguageTag(language))
                assertEquals(
                    language,
                    "[01:01.23]ab",
                    toLineTimedLyricsForExternalPlayers("[61230,1000](61230,500,0)a(61730,500,0)b")
                )
            }
        } finally {
            Locale.setDefault(previous)
        }
    }
}
