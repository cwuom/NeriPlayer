package moe.ouom.neriplayer.ui.bigscreen.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager

/** 换语言要由 Activity 重新套用资源，这里只负责把选择交上去 */
internal val LocalBigLanguageChange = staticCompositionLocalOf<(LanguageManager.Language) -> Unit> { {} }

@Composable
internal fun bigLanguageName(language: LanguageManager.Language): String =
    language.nativeName.ifEmpty { stringResource(CoreCommonR.string.language_display_system) }

@Composable
internal fun BigLanguageList(selected: LanguageManager.Language, onSelect: (LanguageManager.Language) -> Unit) = BigChoiceList(
    options = LanguageManager.Language.entries.map { BigChoice(it, bigLanguageName(it)) },
    selected = selected,
    onSelect = onSelect
)
