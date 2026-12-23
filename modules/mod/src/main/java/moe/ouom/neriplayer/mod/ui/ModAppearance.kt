package moe.ouom.neriplayer.mod.ui

import moe.ouom.neriplayer.mod.manifest.ModBackground
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.manifest.ModEffect
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModScheduledLayer
import moe.ouom.neriplayer.mod.manifest.ModTheme
import moe.ouom.neriplayer.mod.manifest.modLanguages
import moe.ouom.neriplayer.mod.store.InstalledMod

data class OwnedBackground(val modId: String, val background: ModBackground) {
    /** 自带着色器的背景和动效走同一套试运行与掉帧保护 */
    val shader: OwnedEffect? = background.shader?.let {
        OwnedEffect(modId, "background", ModEffect(it, ModEffect.SLOT_BACKGROUND, background.uniforms))
    }
}

data class OwnedIcon(val modId: String, val icon: ModIcon)

data class OwnedEffect(val modId: String, val id: String, val effect: ModEffect) {
    /** 着色器一旦换了内容就是新的效果，之前因为出错被停掉的不再算数 */
    val key: String get() = "$modId/$id/${effect.shader.hashCode()}"
}

/** 所有模组合成后的外观改动。界面只读这一份，不需要启动任何模组 */
data class ModAppearance(
    val background: OwnedBackground? = null,
    /** 播放页上的浮层和衬在内容后面的装饰，按先后排列，合起来不超过 [MAX_LAYERS] 层 */
    val layers: List<OwnedEffect> = emptyList(),
    val cover: OwnedEffect? = null,
    val texts: Map<String, Map<String, String>> = emptyMap(),
    val icons: Map<String, OwnedIcon> = emptyMap(),
    val theme: ModTheme? = null,
    /** 换歌时封面怎样过渡，null 是应用自己的样子 */
    val coverMotion: ModCoverMotion? = null
) {
    /** 越具体的语言越优先，见 [modLanguages]。`*` 写明了是给所有语言的，所以排在借用的英文前面 */
    fun texts(languageTag: String): Map<String, String> {
        if (texts.isEmpty()) return emptyMap()
        val candidates = modLanguages(languageTag)
        val (borrowed, own) = candidates.partition { it == "en" && !languageTag.startsWith("en") }
        return (borrowed + "*" + own.reversed()).fold(emptyMap()) { merged, tag -> merged + texts[tag].orEmpty() }
    }

    companion object {
        val None = ModAppearance()

        /** 每层都要多画一遍全屏，再多就会明显掉帧 */
        const val MAX_LAYERS = 3

        private val LAYER_SLOTS = setOf(ModEffect.SLOT_OVERLAY, ModEffect.SLOT_BACKDROP)

        /** 多个模组改同一处时，最后打开的生效。[today] 的格式是 `yyyy-MM-dd` */
        fun of(mods: List<InstalledMod>, stopped: Set<String>, today: String): ModAppearance {
            val layers = mods.filter(InstalledMod::running).sortedByDescending(InstalledMod::activatedAt)
                .flatMap { mod -> layers(mod, today) }
            if (layers.isEmpty()) return None
            val effects = layers.flatMap(Layer::effects).filterNot { it.key in stopped }
            return ModAppearance(
                background = layers.firstNotNullOfOrNull(Layer::background)
                    // 自带的着色器被停用后退回内置背景，速度、颜色这些参数继续有效
                    ?.let { if (it.shader?.key in stopped) OwnedBackground(it.modId, it.background.copy(shader = null)) else it },
                layers = effects.filter { it.effect.slot in LAYER_SLOTS }.take(MAX_LAYERS),
                cover = effects.firstOrNull { it.effect.slot == ModEffect.SLOT_COVER },
                texts = texts(layers),
                icons = layers.asReversed().fold(emptyMap()) { merged, layer -> merged + layer.icons },
                theme = layers.firstNotNullOfOrNull(Layer::theme),
                coverMotion = layers.firstNotNullOfOrNull(Layer::coverMotion)
            )
        }

        /** 一个模组的外观分成几层，当天生效的排在平时的前面 */
        private fun layers(mod: InstalledMod, today: String): List<Layer> {
            val ui = mod.contributions.ui
            val always = ModScheduledLayer(emptyList(), ui.background, ui.effects, ui.texts, ui.icons, ui.theme, ui.coverMotion)
            return (ui.schedule.filter { it.isActive(today) } + always).map { layer(mod, it) }
        }

        private fun layer(mod: InstalledMod, look: ModScheduledLayer) = Layer(
            background = look.background?.takeIf { mod.isGranted(ModPermission.Background) }?.let { OwnedBackground(mod.id, it) },
            effects = if (mod.isGranted(ModPermission.Effect)) look.effects.map { (id, effect) -> OwnedEffect(mod.id, id, effect) }
            else emptyList(),
            texts = if (mod.isGranted(ModPermission.Text)) look.texts else emptyMap(),
            icons = if (mod.isGranted(ModPermission.Icon)) look.icons.mapValues { OwnedIcon(mod.id, it.value) } else emptyMap(),
            theme = look.theme?.takeIf { mod.isGranted(ModPermission.Theme) && it.seedHex != null },
            coverMotion = look.coverMotion?.takeIf { mod.isGranted(ModPermission.Effect) }
        )

        private fun texts(layers: List<Layer>): Map<String, Map<String, String>> {
            val merged = HashMap<String, HashMap<String, String>>()
            for ((language, entries) in layers.flatMap { it.texts.entries }) {
                val target = merged.getOrPut(language, ::HashMap)
                entries.forEach { (name, text) -> target.putIfAbsent(name, text) }
            }
            return merged
        }
    }

    private class Layer(
        val background: OwnedBackground?, val effects: List<OwnedEffect>, val texts: Map<String, Map<String, String>>,
        val icons: Map<String, OwnedIcon>, val theme: ModTheme?, val coverMotion: ModCoverMotion?
    )
}
