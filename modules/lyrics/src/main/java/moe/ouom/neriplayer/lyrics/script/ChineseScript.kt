package moe.ouom.neriplayer.lyrics.script

import android.content.Context
import android.content.res.Resources
import moe.ouom.neriplayer.common.locale.LanguageManager
import moe.ouom.neriplayer.common.locale.LanguageManager.Language
import java.util.Locale

enum class ChineseScript(private val file: String, private val variantBlock: Int?) {
    SIMPLIFIED("to-simplified.txt", null),
    TAIWAN("to-traditional.txt", 2),
    HONG_KONG("to-traditional.txt", 3);

    val converter: ChineseScriptConverter by lazy { ChineseScriptConverter(ChineseScriptTable.load(file, variantBlock)) }

    companion object {
        private val HONG_KONG_REGIONS = setOf("HK", "MO")

        fun forReader(context: Context): ChineseScript? {
            val locales = Resources.getSystem().configuration.locales
            return forReader(LanguageManager.getCurrentLanguage(context), List(locales.size()) { locales[it] })
        }

        internal fun forReader(appLanguage: Language, systemLocales: List<Locale>): ChineseScript? {
            val chinese = systemLocales.filter { it.language == Language.CHINESE.code }
            val language = appLanguage.takeIf { it == Language.CHINESE || it == Language.CHINESE_TRADITIONAL }
                ?: chinese.firstNotNullOfOrNull { Language.matching(it) }
            val region = chinese.firstOrNull { Language.matching(it) == language } ?: chinese.firstOrNull()
            return when (language) {
                Language.CHINESE -> SIMPLIFIED
                Language.CHINESE_TRADITIONAL -> if (region?.country in HONG_KONG_REGIONS) HONG_KONG else TAIWAN
                else -> null
            }
        }
    }
}
