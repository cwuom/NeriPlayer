package moe.ouom.neriplayer.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.dynamicColorScheme

private const val RECENT_SEED_PALETTES = 8

/** 同一个种子色在这几项不同时会得到不同的配色 */
internal data class SeedPaletteVariant(
    val isDark: Boolean,
    val style: PaletteStyle,
    val spec: ColorSpec.SpecVersion
)

/**
 * Palettes made from a seed colour, the most recent ones kept.
 *
 * Making one solves for some fifty colours, which takes a slow phone longer than a frame. The theme
 * needs it during composition, so whoever samples a cover calls [prepare] in the background first.
 */
internal class SeedPalettes(private val make: (Color, SeedPaletteVariant) -> ColorScheme) {
    private val recent = object : LinkedHashMap<Pair<Color, SeedPaletteVariant>, ColorScheme>(
        RECENT_SEED_PALETTES, 0.75f, true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Pair<Color, SeedPaletteVariant>, ColorScheme>
        ): Boolean = size > RECENT_SEED_PALETTES
    }
    private var shownVariant: SeedPaletteVariant? = null

    /** 主题在组合里调用；事先准备过就直接返回 */
    fun scheme(seed: Color, variant: SeedPaletteVariant): ColorScheme {
        synchronized(recent) { shownVariant = variant }
        return find(seed, variant)
    }

    /** 按界面正在用的明暗和风格算好 [seed] 的配色；主题还没画过就不知道该算哪种 */
    fun prepare(seed: Color) {
        val variant = synchronized(recent) { shownVariant } ?: return
        find(seed, variant)
    }

    private fun find(seed: Color, variant: SeedPaletteVariant): ColorScheme {
        val key = seed to variant.copy(style = resolveSeedPaletteStyle(seed, variant.style))
        synchronized(recent) { recent[key] }?.let { return it }
        return make(seed, key.second).also { made -> synchronized(recent) { recent[key] = made } }
    }
}

internal val AppSeedPalettes = SeedPalettes { seed, variant ->
    dynamicColorScheme(
        seedColor = seed,
        isDark = variant.isDark,
        style = variant.style,
        specVersion = variant.spec
    )
}
