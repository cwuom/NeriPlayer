package moe.ouom.neriplayer.core.player.lyrics.floating.island

import java.text.BreakIterator

private const val UPRIGHT_ADVANCE_EM = 1.1f
private const val RAISED_ADVANCE_EM = 0.62f
private const val SPACE_ADVANCE_EM = 0.42f
private const val MAX_COLUMNS = 2
private const val ELLIPSIS = "…"
private const val FIRST_EMOJI_CODE_POINT = 0x1F000
private const val ACROSS_WORDS_PER_UPRIGHT_CHARACTER = 4
private val WHITESPACE = Regex("\\s+")

private val RAISED_PUNCTUATION = setOf("，", "。", "、", "．")
private val SMALL_KANA = "ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ".map(Char::toString).toSet()
private val SIDEWAYS_CJK = "（）「」『』【】〔〕〈〉《》［］｛｝ー～〜—―…‥–"
    .map(Char::toString)
    .toSet()
private val UPRIGHT_SCRIPTS = setOf(
    Character.UnicodeScript.HAN,
    Character.UnicodeScript.HIRAGANA,
    Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.HANGUL,
    Character.UnicodeScript.BOPOMOFO
)

internal enum class VerticalGlyph { Upright, Raised, SmallKana, Sideways }

internal data class VerticalPiece(
    val text: String,
    val glyph: VerticalGlyph,
    val offset: Float,
    val advance: Float,
    val start: Int,
    val end: Int
)

internal data class VerticalColumn(val pieces: List<VerticalPiece>, val length: Float)

internal data class VerticalLyrics(val text: String, val columns: List<VerticalColumn>) {
    val length: Float = columns.maxOfOrNull { it.length } ?: 0f
}

internal class VerticalLyricsLayout(
    private val emPx: Float,
    private val measureText: (String) -> Float
) {
    fun layout(text: String, maxLength: Float): VerticalLyrics {
        val normalized = text.trim()
        val tokens = tokenize(normalized, maxLength)
        val total = wrap(tokens, Float.MAX_VALUE).firstOrNull()?.length ?: 0f
        val columns = if (total <= maxLength) wrap(tokens, maxLength) else balancedColumns(tokens, total, maxLength)
        return VerticalLyrics(normalized, columns)
    }

    private fun balancedColumns(tokens: List<Token>, total: Float, maxLength: Float): List<VerticalColumn> {
        var limit = total / MAX_COLUMNS
        while (limit < maxLength) {
            val columns = wrap(tokens, limit)
            if (columns.size <= MAX_COLUMNS && columns.all { it.length <= maxLength }) return columns
            limit += emPx / 2f
        }
        val columns = wrap(tokens, maxLength)
        if (columns.size <= MAX_COLUMNS) return columns
        return columns.take(MAX_COLUMNS - 1) + ellipsize(columns[MAX_COLUMNS - 1], maxLength)
    }

    private fun ellipsize(column: VerticalColumn, maxLength: Float): VerticalColumn {
        val ellipsisAdvance = measureText(ELLIPSIS)
        val kept = column.pieces.dropLastWhile { it.offset + it.advance + ellipsisAdvance > maxLength }
        val end = kept.lastOrNull()?.let { it.offset + it.advance } ?: 0f
        val character = kept.lastOrNull()?.end ?: column.pieces.first().start
        return VerticalColumn(
            pieces = kept + VerticalPiece(ELLIPSIS, VerticalGlyph.Sideways, end, ellipsisAdvance, character, character),
            length = end + ellipsisAdvance
        )
    }

    private fun wrap(tokens: List<Token>, limit: Float): List<VerticalColumn> {
        val columns = mutableListOf<VerticalColumn>()
        var builder = ColumnBuilder()
        tokens.forEach { token ->
            if (!builder.isEmpty && builder.lengthWith(token) > limit) {
                columns += builder.build()
                builder = ColumnBuilder()
            }
            builder.add(token)
        }
        if (!builder.isEmpty) columns += builder.build()
        return columns
    }

    private fun tokenize(text: String, maxLength: Float): List<Token> {
        val tokens = mutableListOf<Token>()
        val word = StringBuilder()
        var spaceBefore = false
        var position = 0
        fun flushWord() {
            if (word.isEmpty()) return
            var partStart = position - word.length
            splitToFit(word.toString(), maxLength).forEachIndexed { index, part ->
                tokens += Token(part, VerticalGlyph.Sideways, spaceBefore && index == 0, partStart)
                partStart += part.length
            }
            word.clear()
            spaceBefore = false
        }
        graphemes(text).forEach { grapheme ->
            if (grapheme.isBlank()) {
                flushWord()
                spaceBefore = tokens.isNotEmpty()
                position += grapheme.length
                return@forEach
            }
            val glyph = glyphOf(grapheme)
            if (glyph == null) {
                word.append(grapheme)
            } else {
                flushWord()
                tokens += Token(grapheme, glyph, spaceBefore, position)
                spaceBefore = false
            }
            position += grapheme.length
        }
        flushWord()
        return tokens
    }

    private fun splitToFit(word: String, maxLength: Float): List<String> {
        if (measureText(word) <= maxLength) return listOf(word)
        val parts = mutableListOf<String>()
        val part = StringBuilder()
        graphemes(word).forEach { grapheme ->
            if (part.isNotEmpty() && measureText(part.toString() + grapheme) > maxLength) {
                parts += part.toString()
                part.clear()
            }
            part.append(grapheme)
        }
        if (part.isNotEmpty()) parts += part.toString()
        return parts
    }

    private fun graphemes(text: String): List<String> {
        val boundaries = BreakIterator.getCharacterInstance().apply { setText(text) }
        val result = mutableListOf<String>()
        var start = boundaries.first()
        var end = boundaries.next()
        while (end != BreakIterator.DONE) {
            result += text.substring(start, end)
            start = end
            end = boundaries.next()
        }
        return result
    }

    private fun advanceOf(token: Token): Float = when (token.glyph) {
        VerticalGlyph.Upright, VerticalGlyph.SmallKana -> emPx * UPRIGHT_ADVANCE_EM
        VerticalGlyph.Raised -> emPx * RAISED_ADVANCE_EM
        VerticalGlyph.Sideways -> measureText(token.text)
    }

    private inner class ColumnBuilder {
        private val pieces = mutableListOf<VerticalPiece>()
        private var length = 0f

        val isEmpty: Boolean get() = pieces.isEmpty()

        fun lengthWith(token: Token): Float {
            val joined = joinedWithLast(token)
            return if (joined != null) joined.offset + joined.advance else length + gapBefore(token) + advanceOf(token)
        }

        fun add(token: Token) {
            val joined = joinedWithLast(token)
            val piece = if (joined != null) {
                pieces.removeAt(pieces.lastIndex)
                joined
            } else {
                VerticalPiece(
                    token.text, token.glyph, length + gapBefore(token), advanceOf(token), token.start, token.end
                )
            }
            pieces += piece
            length = piece.offset + piece.advance
        }

        fun build(): VerticalColumn = VerticalColumn(pieces.toList(), length)

        private fun gapBefore(token: Token): Float =
            if (token.spaceBefore && pieces.isNotEmpty()) emPx * SPACE_ADVANCE_EM else 0f

        /** 相邻单词合成一段再画，保留字距和从右向左文字的顺序 */
        private fun joinedWithLast(token: Token): VerticalPiece? {
            val last = pieces.lastOrNull() ?: return null
            if (token.glyph != VerticalGlyph.Sideways || last.glyph != VerticalGlyph.Sideways) return null
            val text = if (token.spaceBefore) "${last.text} ${token.text}" else last.text + token.text
            return last.copy(text = text, advance = measureText(text), end = token.end)
        }
    }

    private data class Token(
        val text: String,
        val glyph: VerticalGlyph,
        val spaceBefore: Boolean,
        val start: Int
    ) {
        val end: Int get() = start + text.length
    }
}

internal fun readsAcross(text: String): Boolean {
    val uprightCharacters = text.codePoints().filter { Character.isLetter(it) && isUpright(it) }.count()
    val acrossWords = text.split(WHITESPACE).count { word ->
        word.codePoints().anyMatch { Character.isLetterOrDigit(it) && !isUpright(it) }
    }
    return acrossWords > 0 && acrossWords >= uprightCharacters * ACROSS_WORDS_PER_UPRIGHT_CHARACTER
}

private fun glyphOf(grapheme: String): VerticalGlyph? = when {
    grapheme in RAISED_PUNCTUATION -> VerticalGlyph.Raised
    grapheme in SMALL_KANA -> VerticalGlyph.SmallKana
    grapheme in SIDEWAYS_CJK -> VerticalGlyph.Sideways
    isUpright(grapheme.codePointAt(0)) -> VerticalGlyph.Upright
    else -> null
}

private fun isUpright(codePoint: Int): Boolean =
    codePoint >= FIRST_EMOJI_CODE_POINT ||
        codePoint in 0x3000..0x303F ||
        codePoint in 0xFF01..0xFF60 ||
        codePoint in 0x2600..0x27BF ||
        Character.UnicodeScript.of(codePoint) in UPRIGHT_SCRIPTS
