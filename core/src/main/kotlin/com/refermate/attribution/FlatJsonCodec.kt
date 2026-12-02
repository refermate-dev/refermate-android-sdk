package com.refermate.attribution

import java.util.Locale

/**
 * Minimal RFC 8259 flat JSON object codec (strings, booleans, numbers, null).
 * Avoids `org.json` completely so `:core` runs identically on JVM and Android
 * without Android's `optString("null")` quirk or D8 duplicate-class collisions.
 */
internal object FlatJsonCodec {
    fun encodeFlatObject(entries: Map<String, Any?>): String {
        val sb = StringBuilder()
        sb.append('{')
        var first = true
        for ((key, value) in entries.toSortedMap()) {
            if (!first) sb.append(',')
            first = false
            appendEscapedString(sb, key)
            sb.append(':')
            when (value) {
                null -> sb.append("null")
                is Boolean -> sb.append(if (value) "true" else "false")
                is Int, is Long -> sb.append(value.toString())
                is Double -> {
                    if (value.isFinite()) sb.append(value.toString()) else sb.append("null")
                }
                is String -> appendEscapedString(sb, value)
                else -> appendEscapedString(sb, value.toString())
            }
        }
        sb.append('}')
        return sb.toString()
    }

    fun decodeFlatObject(raw: String): Map<String, Any?>? {
        val parser = Parser(raw)
        val result = parser.parseObject() ?: return null
        parser.skipWhitespace()
        return if (parser.isAtEnd()) result else null
    }

    private fun appendEscapedString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length) {
                when (src[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }

        fun parseObject(): Map<String, Any?>? {
            skipWhitespace()
            if (pos >= src.length || src[pos] != '{') return null
            pos++
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (pos < src.length) {
                skipWhitespace()
                val key = parseString() ?: return null
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') return null
                pos++
                skipWhitespace()
                val value = parsePrimitiveOrSkip()
                if (!value.ok) return null
                map[key] = value.value
                skipWhitespace()
                if (pos >= src.length) return null
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> return null
                }
            }
            return null
        }

        private data class ParseResult(val ok: Boolean, val value: Any?)

        private fun parsePrimitiveOrSkip(): ParseResult {
            if (pos >= src.length) return ParseResult(false, null)
            return when (src[pos]) {
                '"' -> {
                    val s = parseString() ?: return ParseResult(false, null)
                    ParseResult(true, s)
                }
                't' -> {
                    if (src.startsWith("true", pos)) {
                        pos += 4
                        ParseResult(true, true)
                    } else {
                        ParseResult(false, null)
                    }
                }
                'f' -> {
                    if (src.startsWith("false", pos)) {
                        pos += 5
                        ParseResult(true, false)
                    } else {
                        ParseResult(false, null)
                    }
                }
                'n' -> {
                    if (src.startsWith("null", pos)) {
                        pos += 4
                        ParseResult(true, null)
                    } else {
                        ParseResult(false, null)
                    }
                }
                '-', in '0'..'9' -> parseNumber()
                else -> ParseResult(false, null)
            }
        }

        private fun parseString(): String? {
            if (pos >= src.length || src[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch.code < 0x20 -> return null
                    ch == '\\' -> {
                        if (pos >= src.length) return null
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) return null
                                val hex = src.substring(pos, pos + 4)
                                // RFC 8259 requires 4 exact ASCII hex digits (reject +/- signs!).
                                if (!hex.all { chHex -> chHex in '0'..'9' || chHex in 'a'..'f' || chHex in 'A'..'F' }) {
                                    return null
                                }
                                val code = hex.toInt(16)
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            return null
        }

        private fun parseNumber(): ParseResult {
            val start = pos
            if (src[pos] == '-') pos++
            if (pos >= src.length) return ParseResult(false, null)
            if (src[pos] == '0') {
                pos++
            } else if (src[pos] in '1'..'9') {
                while (pos < src.length && src[pos] in '0'..'9') pos++
            } else {
                return ParseResult(false, null)
            }
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                if (pos >= src.length || src[pos] !in '0'..'9') return ParseResult(false, null)
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                if (pos >= src.length || src[pos] !in '0'..'9') return ParseResult(false, null)
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            val parsed: Number? = if (isFloat) token.toDoubleOrNull() else token.toLongOrNull() ?: token.toDoubleOrNull()
            return if (parsed != null) ParseResult(true, parsed) else ParseResult(false, null)
        }
    }
}
