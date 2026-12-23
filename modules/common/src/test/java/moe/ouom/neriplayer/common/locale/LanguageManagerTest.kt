package moe.ouom.neriplayer.common.locale

import moe.ouom.neriplayer.common.locale.LanguageManager.Language
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class LanguageManagerTest {

    @Test
    fun systemLanguageUsesOnlyThePrimarySystemLocale() {
        assertEquals(
            Locale.SIMPLIFIED_CHINESE,
            LanguageManager.resolveApplicationLocale(
                language = LanguageManager.Language.SYSTEM,
                systemLocales = listOf(Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH),
                fallbackLocale = Locale.ENGLISH
            )
        )
    }

    @Test
    fun changingThePrimarySystemLocaleChangesTheResolvedLanguage() {
        val beforeEnglishIsMovedToSecond = LanguageManager.resolveApplicationLocale(
            language = LanguageManager.Language.SYSTEM,
            systemLocales = listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE),
            fallbackLocale = Locale.SIMPLIFIED_CHINESE
        )
        val afterEnglishIsMovedToSecond = LanguageManager.resolveApplicationLocale(
            language = LanguageManager.Language.SYSTEM,
            systemLocales = listOf(Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH),
            fallbackLocale = Locale.ENGLISH
        )

        assertEquals(Locale.ENGLISH, beforeEnglishIsMovedToSecond)
        assertEquals(Locale.SIMPLIFIED_CHINESE, afterEnglishIsMovedToSecond)
    }

    @Test
    fun manualLanguageOverridesEverySystemLocale() {
        assertEquals(
            Locale.ENGLISH,
            LanguageManager.resolveApplicationLocale(
                language = LanguageManager.Language.ENGLISH,
                systemLocales = listOf(Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH),
                fallbackLocale = Locale.SIMPLIFIED_CHINESE
            )
        )
        assertEquals(
            Locale.forLanguageTag("zh"),
            LanguageManager.resolveApplicationLocale(
                language = LanguageManager.Language.CHINESE,
                systemLocales = listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE),
                fallbackLocale = Locale.ENGLISH
            )
        )
    }

    @Test
    fun systemLanguageUsesFallbackWhenTheSystemLocaleListIsEmpty() {
        assertEquals(
            Locale.ENGLISH,
            LanguageManager.resolveApplicationLocale(
                language = LanguageManager.Language.SYSTEM,
                systemLocales = emptyList(),
                fallbackLocale = Locale.ENGLISH
            )
        )
    }

    @Test
    fun systemLanguageSkipsLocalesWithoutATranslation() {
        assertEquals(Locale.JAPAN, resolveSystemLocale(Locale.forLanguageTag("ar-EG"), Locale.JAPAN, Locale.ENGLISH))
        assertEquals(
            Locale.forLanguageTag("ar-EG"),
            resolveSystemLocale(Locale.forLanguageTag("ar-EG"), Locale.forLanguageTag("hi-IN"))
        )
    }

    @Test
    fun regionalLocalesMatchTheirLanguage() {
        val expected = mapOf(
            "en-GB" to Language.ENGLISH,
            "zh-CN" to Language.CHINESE,
            "zh-SG" to Language.CHINESE,
            "zh-Hans-HK" to Language.CHINESE,
            "zh-TW" to Language.CHINESE_TRADITIONAL,
            "zh-HK" to Language.CHINESE_TRADITIONAL,
            "zh-Hant-CN" to Language.CHINESE_TRADITIONAL,
            "pt-BR" to Language.PORTUGUESE,
            "es-419" to Language.SPANISH,
            "in-ID" to Language.INDONESIAN,
            "id-ID" to Language.INDONESIAN,
            "ar-EG" to null
        )

        assertEquals(expected, expected.mapValues { (tag, _) -> Language.matching(Locale.forLanguageTag(tag)) })
    }

    @Test
    fun everyLanguageMatchesItsOwnLocale() {
        assertEquals(Language.translated, Language.translated.map { Language.matching(it.locale) })
    }

    private fun resolveSystemLocale(vararg systemLocales: Locale): Locale =
        LanguageManager.resolveApplicationLocale(Language.SYSTEM, systemLocales.toList(), Locale.ROOT)
}
