package moe.ouom.neriplayer.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.LineBreak
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle

private val PhraseLanguages = setOf("ja", "ko")

@Composable
internal fun rememberNeriTypography(
    uiStyle: UiStyle,
    customFontFamily: FontFamily? = LocalAppCustomFont.current.fontFamily
): Typography {
    val language = LocalConfiguration.current.locales[0].language
    return remember(uiStyle, language, customFontFamily) {
        val base = (if (uiStyle == UiStyle.Clean) CleanTypography else NeriTypography)
            .withFontFamily(customFontFamily)
        if (breaksLinesAtPhrases(language)) base.breakingAtPhrases() else base
    }
}

/** 系统默认会在韩语和日语的词中间换行，这两种语言改成按词换行；Android 13 以下没有这个能力，会忽略 */
internal fun breaksLinesAtPhrases(language: String): Boolean = language in PhraseLanguages

private fun TextStyle.phrases(): TextStyle = copy(lineBreak = LineBreak.Simple.copy(wordBreak = LineBreak.WordBreak.Phrase))

internal fun Typography.breakingAtPhrases(): Typography = copy(
    displayLarge = displayLarge.phrases(),
    displayMedium = displayMedium.phrases(),
    displaySmall = displaySmall.phrases(),
    headlineLarge = headlineLarge.phrases(),
    headlineMedium = headlineMedium.phrases(),
    headlineSmall = headlineSmall.phrases(),
    titleLarge = titleLarge.phrases(),
    titleMedium = titleMedium.phrases(),
    titleSmall = titleSmall.phrases(),
    bodyLarge = bodyLarge.phrases(),
    bodyMedium = bodyMedium.phrases(),
    bodySmall = bodySmall.phrases(),
    labelLarge = labelLarge.phrases(),
    labelMedium = labelMedium.phrases(),
    labelSmall = labelSmall.phrases()
)
