package moe.ouom.neriplayer.lyrics.script

import java.util.BitSet

internal class ChineseScriptTable private constructor(
    private val characters: CharArray,
    private val phrases: Map<Char, List<String>>,
    private val sourceOnly: BitSet,
    private val targetOnly: BitSet
) {
    fun leaning(line: String): Int = when {
        line.any { sourceOnly[it.code] } -> 1
        line.any { targetOnly[it.code] } -> -1
        else -> 0
    }

    /** 单个字的写法，不看它在哪个词里 */
    fun convert(character: Char): Char = characters[character.code]

    fun convert(line: String): String = buildString(line.length) {
        while (length < line.length) {
            val phrase = phrases[line[length]]?.firstOrNull { line.startsWithSourceOf(it, length) }
            if (phrase == null) append(characters[line[length].code]) else append(phrase, phrase.length / 2, phrase.length)
        }
    }

    companion object {
        private const val DIRECTORY = "/chinese-script/"

        fun load(file: String, variantBlock: Int?): ChineseScriptTable {
            val stream = checkNotNull(ChineseScriptTable::class.java.getResourceAsStream(DIRECTORY + file)) { file }
            return parse(stream.bufferedReader().use { it.readText() }, variantBlock)
        }

        fun parse(text: String, variantBlock: Int?): ChineseScriptTable {
            // 在 Windows 上检出仓库时，Git 默认把换行改成 CRLF
            val blocks = text.replace("\r\n", "\n").trimEnd().split("\n\n")
            val variants = variantBlock?.let { blocks[it].toPairs() }.orEmpty()
            val characters = blocks[0].toPairs()
            val phrases = blocks[1].split(' ', '\n')
            val usage = CharacterUsage(variants)
            characters.forEach { (source, target) -> usage.add(source, target) }
            phrases.forEach { phrase -> repeat(phrase.length / 2) { usage.add(phrase[it], phrase[it + phrase.length / 2]) } }
            return ChineseScriptTable(
                characters = characterTable(characters, variants, usage),
                phrases = phrases.map { it.withTargetVariants(variants) }.sortedByDescending(String::length).groupBy { it[0] },
                sourceOnly = usage.sourceOnly(characters.keys),
                // 繁转简是多对一，“后”“里”在繁体里也用，看到它们不能说明原文已经是简体
                targetOnly = if (variantBlock == null) BitSet() else usage.targetOnly()
            )
        }

        private fun characterTable(characters: Map<Char, Char>, variants: Map<Char, Char>, usage: CharacterUsage) =
            CharArray(Char.MAX_VALUE.code + 1) { it.toChar() }.also { table ->
                // “着”在简体里也用，直接换成当地写法；“說”只会是转换结果，原文写成这样就不动它
                variants.forEach { (source, target) -> if (!usage.isConverted(source)) table[source.code] = target }
                characters.forEach { (source, target) -> table[source.code] = variants[target] ?: target }
            }
    }
}

private class CharacterUsage(private val variants: Map<Char, Char>) {
    private val written = BitSet()
    private val shown = BitSet()
    private val converted = BitSet()

    fun add(source: Char, target: Char) {
        written.set(source.code)
        listOf(target, variants[target] ?: target).forEach {
            shown.set(it.code)
            if (source != target) converted.set(it.code)
        }
    }

    fun isConverted(character: Char): Boolean = converted[character.code]

    fun sourceOnly(sources: Set<Char>) = BitSet().apply {
        sources.forEach { set(it.code) }
        andNot(shown)
    }

    fun targetOnly() = (converted.clone() as BitSet).apply { andNot(written) }
}

private fun String.toPairs(): Map<Char, Char> = chunked(2).associate { it[0] to it[1] }

private fun String.withTargetVariants(variants: Map<Char, Char>): String =
    take(length / 2) + drop(length / 2).map { variants[it] ?: it }.joinToString("")

private fun String.startsWithSourceOf(phrase: String, index: Int): Boolean =
    regionMatches(index, phrase, 0, phrase.length / 2)
