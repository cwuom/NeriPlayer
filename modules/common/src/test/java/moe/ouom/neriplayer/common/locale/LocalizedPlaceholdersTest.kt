package moe.ouom.neriplayer.common.locale

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** 占位名字换了翻译却没同步改 [LocalizedPlaceholders]，旧数据里的名字就认不出来了 */
class LocalizedPlaceholdersTest {
    @Test
    fun `every translation of a placeholder is recognized`() {
        assertEquals(translationsOf("music_unknown_artist"), LocalizedPlaceholders.unknownArtists)
        assertEquals(translationsOf("local_files"), LocalizedPlaceholders.localFiles)
        assertEquals(translationsOf("favorite_my_music"), LocalizedPlaceholders.favorites)
    }

    private fun translationsOf(name: String): Set<String> {
        val text = Regex("""<string name="$name">(.*?)</string>""")
        val translations = File("src/main/res").listFiles { file -> file.name.startsWith("values") }.orEmpty()
            .flatMap { it.listFiles { file -> file.extension == "xml" }.orEmpty().toList() }
            .mapNotNull { text.find(it.readText())?.groupValues?.get(1)?.replace("\\'", "'") }
        assertEquals("$name 的翻译数量", LanguageManager.Language.translated.size, translations.size)
        return translations.toSet()
    }
}
