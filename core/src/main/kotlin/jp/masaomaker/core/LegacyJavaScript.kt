package jp.masaomaker.core

import kotlinx.serialization.json.*

/** Preserve ordinary JSMasao.replace/replaceAll source without running it in the editor. */
internal object LegacyJavaScript {
    fun extras(html: String): Map<String, JsonElement> {
        val sources = mutableListOf<String>(); val files = mutableListOf<String>(); val options = mutableListOf<String>()
        Regex("<script\\b([^>]*)>(.*?)</script\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).findAll(html).forEach { tag ->
            val src = Regex("\\bsrc\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(tag.groupValues[1])?.groupValues?.get(1)
            if (src != null) { if (!RuntimeDetector.knownFilename(src)) files += src; return@forEach }
            val body = tag.groupValues[2]; val calls = Regex("(?m)^[ \\t]*JSMasao\\.replace(?:All)?\\s*\\(").findAll(body).toList()
            var remaining = body
            calls.asReversed().forEach { call ->
                val start = call.range.last + 1
                val arguments = arguments(body, start)
                if (arguments != null) {
                    val (end, args) = arguments
                    val option = args.lastOrNull()?.trim()?.takeIf { it.startsWith("{") }
                    if (option != null) options.add(0, option)
                    remaining = remaining.removeRange(call.range.first, end + 1)
                }
            }
            if (remaining.isNotBlank() && remaining.trim() != ";") sources += remaining
        }
        return buildMap {
            if (files.isNotEmpty()) put("scripts", JsonArray(files.map(::JsonPrimitive)))
            if (sources.isNotEmpty()) put("userJS", JsonPrimitive(sources.joinToString("\n")))
            if (options.isNotEmpty()) put("runtimeOptions", JsonPrimitive("Object.assign({},${options.joinToString()})"))
        }
    }
    private fun arguments(text: String, start: Int): Pair<Int, List<String>>? {
        var depth = 0; var quote: Char? = null; var escaped = false; var lineComment = false; var blockComment = false
        var regex = false; var regexClass = false; var lastToken = ""; var significant = '('; val token = StringBuilder()
        val args = mutableListOf<String>(); var begin = start; var i = start
        while (i < text.length) {
            val c = text[i]; val next = text.getOrNull(i + 1)
            if (lineComment) { if (c == '\n') lineComment = false }
            else if (blockComment) { if (c == '*' && next == '/') { blockComment = false; i++ } }
            else if (quote != null) { if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == quote) { quote = null; significant = 'v'; lastToken = "" } }
            else if (regex) {
                if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '[') regexClass = true else if (c == ']') regexClass = false else if (c == '/' && !regexClass) { regex = false; significant = 'v'; lastToken = "" }
            } else {
                if (c.isLetterOrDigit() || c == '_' || c == '$') token.append(c)
                else if (token.isNotEmpty()) { lastToken = token.toString(); token.setLength(0) }
                when {
                c == '/' && next == '/' -> { lineComment = true; i++ }
                c == '/' && next == '*' -> { blockComment = true; i++ }
                c == '/' && (significant in "(,[{:;=!?&|" || lastToken in setOf("return", "throw", "case", "yield")) -> { regex = true; escaped = false; regexClass = false }
                c == '\'' || c == '"' || c == '`' -> quote = c
                c == '(' || c == '[' || c == '{' -> depth++
                c == ')' && depth == 0 -> { args += text.substring(begin, i); return i to args }
                c == ')' || c == ']' || c == '}' -> { depth--; if (depth < 0) return null }
                c == ',' && depth == 0 -> { args += text.substring(begin, i); begin = i + 1 }
                }
                if (!c.isWhitespace() && !regex && quote == null) significant = c
            }
            i++
        }
        return null
    }
}
