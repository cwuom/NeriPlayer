package com.google.gson.stream

import com.google.gson.Strictness
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStreamReader

enum class JsonToken { BEGIN_ARRAY, END_ARRAY, BEGIN_OBJECT, END_OBJECT, NAME, STRING, NUMBER, BOOLEAN, NULL, END_DOCUMENT }

class MalformedJsonException(message: String) : IOException(message)

/** 边读边解析的 JSON 读取器，只接受严格合法的 UTF-8 JSON */
class JsonReader(private val reader: InputStreamReader) : Closeable {
    private enum class Scope { DOCUMENT, DONE, EMPTY_ARRAY, ARRAY, EMPTY_OBJECT, OBJECT, NAMED }

    private val scopes = ArrayList<Scope>().apply { add(Scope.DOCUMENT) }
    private var token: JsonToken? = null
    private var text = ""
    private var pushedBack = NONE

    fun setStrictness(@Suppress("UNUSED_PARAMETER") strictness: Strictness) = Unit

    fun peek(): JsonToken = token ?: advance().also { token = it }
    fun hasNext(): Boolean = peek().let { it != JsonToken.END_ARRAY && it != JsonToken.END_OBJECT && it != JsonToken.END_DOCUMENT }

    fun beginObject() { take(JsonToken.BEGIN_OBJECT); scopes += Scope.EMPTY_OBJECT }
    fun beginArray() { take(JsonToken.BEGIN_ARRAY); scopes += Scope.EMPTY_ARRAY }
    fun endObject() { take(JsonToken.END_OBJECT); scopes.removeAt(scopes.lastIndex) }
    fun endArray() { take(JsonToken.END_ARRAY); scopes.removeAt(scopes.lastIndex) }
    fun nextName(): String { take(JsonToken.NAME); return text }
    fun nextNull() = take(JsonToken.NULL)
    fun nextBoolean(): Boolean { take(JsonToken.BOOLEAN); return text == "true" }

    fun nextString(): String {
        if (peek() == JsonToken.NUMBER) token = null else take(JsonToken.STRING)
        return text
    }

    fun nextLong(): Long = nextString().toLong()
    fun nextInt(): Int = nextString().toInt()

    fun skipValue() {
        var depth = 0
        do {
            when (peek()) {
                JsonToken.BEGIN_OBJECT -> { beginObject(); depth++ }
                JsonToken.BEGIN_ARRAY -> { beginArray(); depth++ }
                JsonToken.END_OBJECT -> { endObject(); depth-- }
                JsonToken.END_ARRAY -> { endArray(); depth-- }
                JsonToken.END_DOCUMENT -> return
                else -> token = null
            }
        } while (depth > 0)
    }

    private fun take(expected: JsonToken) {
        val actual = peek()
        if (actual != expected) throw IllegalStateException("Expected $expected but was $actual")
        token = null
    }

    private fun advance(): JsonToken {
        if (scopes.size > MAX_DEPTH) throw MalformedJsonException("JSON is nested too deeply")
        when (scopes.last()) {
            Scope.DOCUMENT -> {
                scopes[scopes.lastIndex] = Scope.DONE
                val first = nextSignificant()
                return if (first < 0) throw EOFException("End of input") else value(first)
            }
            Scope.DONE -> return if (nextSignificant() < 0) JsonToken.END_DOCUMENT else throw MalformedJsonException("Trailing content")
            Scope.EMPTY_ARRAY -> {
                scopes[scopes.lastIndex] = Scope.ARRAY
                val next = require()
                return if (next == ']'.code) JsonToken.END_ARRAY else value(next)
            }
            Scope.ARRAY -> return when (require()) {
                ']'.code -> JsonToken.END_ARRAY
                ','.code -> value(require())
                else -> throw MalformedJsonException("Unterminated array")
            }
            Scope.EMPTY_OBJECT -> {
                val next = require()
                return if (next == '}'.code) JsonToken.END_OBJECT else name(next)
            }
            Scope.OBJECT -> return when (require()) {
                '}'.code -> JsonToken.END_OBJECT
                ','.code -> name(require())
                else -> throw MalformedJsonException("Unterminated object")
            }
            Scope.NAMED -> {
                scopes[scopes.lastIndex] = Scope.OBJECT
                if (require() != ':'.code) throw MalformedJsonException("Expected ':'")
                return value(require())
            }
        }
    }

    private fun name(first: Int): JsonToken {
        if (first != '"'.code) throw MalformedJsonException("Expected name")
        text = string()
        scopes[scopes.lastIndex] = Scope.NAMED
        return JsonToken.NAME
    }

    private fun value(first: Int): JsonToken = when (first) {
        '{'.code -> JsonToken.BEGIN_OBJECT
        '['.code -> JsonToken.BEGIN_ARRAY
        '"'.code -> { text = string(); JsonToken.STRING }
        else -> literal(first)
    }

    private fun literal(first: Int): JsonToken {
        val builder = StringBuilder()
        var next = first
        while (next >= 0 && (next.toChar().isLetterOrDigit() || next.toChar() in "+-.")) {
            builder.append(next.toChar())
            next = read()
        }
        pushedBack = next
        text = builder.toString()
        return when {
            text == "true" || text == "false" -> JsonToken.BOOLEAN
            text == "null" -> JsonToken.NULL
            number.matches(text) -> JsonToken.NUMBER
            else -> throw MalformedJsonException("Malformed value")
        }
    }

    private fun string(): String {
        val bytes = ByteArrayOutputStream()
        while (true) {
            when (val next = read()) {
                -1 -> throw EOFException("Unterminated string")
                '"'.code -> return bytes.toString()
                '\\'.code -> escape(bytes)
                else -> if (next < 0x20) throw MalformedJsonException("Unescaped control character") else bytes.write(next)
            }
        }
    }

    private fun escape(bytes: ByteArrayOutputStream) {
        when (val next = read()) {
            '"'.code, '\\'.code, '/'.code -> bytes.write(next)
            'b'.code -> bytes.write(8)
            'f'.code -> bytes.write(12)
            'n'.code -> bytes.write(10)
            'r'.code -> bytes.write(13)
            't'.code -> bytes.write(9)
            'u'.code -> {
                val first = unit()
                if (!first.isHighSurrogate()) return bytes.write(first.toString().encodeToByteArray())
                if (read() != '\\'.code || read() != 'u'.code) throw MalformedJsonException("Unpaired surrogate")
                bytes.write(charArrayOf(first, unit()).concatToString().encodeToByteArray())
            }
            else -> throw MalformedJsonException("Invalid escape sequence")
        }
    }

    private fun unit(): Char {
        var value = 0
        repeat(4) {
            val digit = read().let { if (it < 0) null else it.toChar().digitToIntOrNull(16) }
            value = value * 16 + (digit ?: throw MalformedJsonException("Invalid unicode escape"))
        }
        return value.toChar()
    }

    private fun require(): Int = nextSignificant().also { if (it < 0) throw EOFException("End of input") }

    private fun nextSignificant(): Int {
        while (true) {
            val next = read()
            if (next != ' '.code && next != '\n'.code && next != '\r'.code && next != '\t'.code) return next
        }
    }

    private fun read(): Int {
        if (pushedBack == NONE) return reader.readByte()
        return pushedBack.also { pushedBack = NONE }
    }

    override fun close() = reader.close()

    private companion object {
        const val NONE = -2
        const val MAX_DEPTH = 256
        val number = Regex("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")
    }
}
