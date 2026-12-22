package moe.ouom.neriplayer.mod.authoring.icon

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer

/**
 * 随应用附带、可以直接拿来用的图标，形状来自 Material Icons
 *
 * [outline] 和 [solid] 都是 24×24 画布上的填充路径，前者是线条的样子，适合没选中的导航图标
 */
@Serializable
data class ModGlyph(val key: String, val group: String, val zh: String, val en: String, val outline: String, val solid: String) {
    fun title(chinese: Boolean): String = if (chinese) zh else en

    /** 中英文名字都能搜到 */
    fun matches(query: String): Boolean = listOf(key, zh, en).any { it.contains(query.trim(), ignoreCase = true) }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): List<ModGlyph> = json.decodeFromString(text)
    }
}

/** 给导航栏等位置换上的图标。[selected] 是选中时的样子，为空时和平时一样 */
data class ModIconChoice(val shapes: List<IconShape>, val selected: List<IconShape>? = null) {
    constructor(glyph: ModGlyph) : this(listOf(IconShape(glyph.outline)), listOf(IconShape(glyph.solid)))

    fun icon(): ModIcon = ModIcon(layersOf(shapes), selected?.let(::layersOf))

    private fun layersOf(shapes: List<IconShape>) = shapes.map { ModIconLayer(it.path, stroke = it.stroke?.toFloat(), evenOdd = it.evenOdd) }

    /** 路径只有数字和字母，写进引号里不需要转义 */
    fun script(slot: String): String = "neri.ui.icon('$slot', ${literal()})"

    /** 只有图标本身，菜单项的 `icon` 也这样写 */
    fun literal(): String = buildString {
        append("{\n  layers: ").append(layers(shapes))
        if (selected != null) append(",\n  selected: ").append(layers(selected))
        append(",\n}")
    }

    private fun layers(shapes: List<IconShape>): String =
        shapes.singleOrNull()?.let(::layer) ?: shapes.joinToString(",\n    ", "[\n    ", ",\n  ]") { layer(it) }

    private fun layer(shape: IconShape): String = when {
        shape.stroke != null -> "{ path: '${shape.path}', stroke: ${SvgPath.format(shape.stroke)} }"
        shape.evenOdd -> "{ path: '${shape.path}', evenOdd: true }"
        else -> "'${shape.path}'"
    }
}
