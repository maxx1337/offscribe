package de.offscribe.core.json

/**
 * Minimal JSON (RFC 8259) reader and writer for the few small messages of the one-time Plaud key
 * setup (E-016). Numbers become Double, objects Map<String, Any?>, arrays List<Any?>.
 * No new library for a handful of fields (like the speaker database format, E-011).
 */
object Json {
    class ParseException(message: String) : Exception(message)

    @Throws(ParseException::class)
    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipWhitespace()
        val value = p.value(0)
        p.skipWhitespace()
        if (!p.atEnd()) throw ParseException("Trailing characters after JSON value")
        return value
    }

    fun write(value: Any?): String = buildString { write(this, value) }

    private fun write(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is Boolean -> out.append(value)
            is Int, is Long -> out.append(value)
            is Double -> out.append(value)
            is String -> {
                out.append('"')
                for (c in value) when {
                    c == '"' -> out.append("\\\"")
                    c == '\\' -> out.append("\\\\")
                    c == '\n' -> out.append("\\n")
                    c == '\r' -> out.append("\\r")
                    c == '\t' -> out.append("\\t")
                    c < ' ' -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    else -> out.append(c)
                }
                out.append('"')
            }
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { i, v -> if (i > 0) out.append(','); write(out, v) }
                out.append(']')
            }
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) out.append(',')
                    first = false
                    write(out, k as String)
                    out.append(':')
                    write(out, v)
                }
                out.append('}')
            }
            else -> throw IllegalArgumentException("Cannot write ${value::class.simpleName} as JSON")
        }
    }

    private class Parser(private val s: String) {
        private var i = 0

        fun atEnd() = i >= s.length

        fun skipWhitespace() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun value(depth: Int): Any? {
            if (depth > 64) throw ParseException("JSON nested too deeply")
            if (atEnd()) throw ParseException("Unexpected end of JSON")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> array(depth)
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c in '0'..'9') number() else throw ParseException("Unexpected character '$c'")
            }
        }

        private fun literal(word: String, result: Any?): Any? {
            if (!s.startsWith(word, i)) throw ParseException("Invalid literal")
            i += word.length
            return result
        }

        private fun number(): Double {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            return s.substring(start, i).toDoubleOrNull() ?: throw ParseException("Invalid number")
        }

        private fun string(): String {
            i++ // opening quote
            val out = StringBuilder()
            while (true) {
                if (atEnd()) throw ParseException("Unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        if (atEnd()) throw ParseException("Unterminated escape")
                        when (val e = s[i++]) {
                            '"' -> out.append('"'); '\\' -> out.append('\\'); '/' -> out.append('/')
                            'b' -> out.append('\b'); 'f' -> out.append('\u000c'); 'n' -> out.append('\n')
                            'r' -> out.append('\r'); 't' -> out.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw ParseException("Short unicode escape")
                                val code = s.substring(i, i + 4).toIntOrNull(16) ?: throw ParseException("Invalid unicode escape")
                                out.append(code.toChar())
                                i += 4
                            }
                            else -> throw ParseException("Invalid escape \\$e")
                        }
                    }
                    c < ' ' -> throw ParseException("Control character in string")
                    else -> out.append(c)
                }
            }
        }

        private fun array(depth: Int): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            skipWhitespace()
            if (!atEnd() && s[i] == ']') { i++; return out }
            while (true) {
                skipWhitespace()
                out += value(depth + 1)
                skipWhitespace()
                if (atEnd()) throw ParseException("Unterminated array")
                when (s[i++]) {
                    ',' -> continue
                    ']' -> return out
                    else -> throw ParseException("Expected ',' or ']'")
                }
            }
        }

        private fun obj(depth: Int): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!atEnd() && s[i] == '}') { i++; return out }
            while (true) {
                skipWhitespace()
                if (atEnd() || s[i] != '"') throw ParseException("Expected a key")
                val key = string()
                skipWhitespace()
                if (atEnd() || s[i++] != ':') throw ParseException("Expected ':'")
                skipWhitespace()
                out[key] = value(depth + 1)
                skipWhitespace()
                if (atEnd()) throw ParseException("Unterminated object")
                when (s[i++]) {
                    ',' -> continue
                    '}' -> return out
                    else -> throw ParseException("Expected ',' or '}'")
                }
            }
        }
    }
}
