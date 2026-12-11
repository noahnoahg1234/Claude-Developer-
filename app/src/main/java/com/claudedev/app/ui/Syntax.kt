package com.claudedev.app.ui

/** Token kinds the code view colours. */
enum class Tok { KEYWORD, STRING, COMMENT, NUMBER, TAG, ATTR, FUNC, TYPE, PROP }

/** A coloured range [start, end) in the text. */
data class Span(val start: Int, val end: Int, val tok: Tok)

/**
 * A small regex-based syntax highlighter for the languages people write on a phone:
 * JS/TS, Kotlin, Java, Python, shell, HTML, CSS, JSON and Markdown.
 */
object Syntax {
    private const val MAX_CHARS = 150_000

    private fun words(vararg w: String) = """\b(?:${w.joinToString("|")})\b"""

    private val JS_KW = words("break", "case", "catch", "class", "const", "continue", "debugger", "default", "delete", "do", "else",
        "export", "extends", "finally", "for", "function", "if", "import", "from", "in", "instanceof", "let", "new", "of", "return",
        "super", "switch", "this", "throw", "try", "typeof", "var", "void", "while", "with", "yield", "async", "await", "static",
        "get", "set", "true", "false", "null", "undefined", "interface", "type", "enum", "implements", "private", "public", "readonly")
    private val KT_KW = words("package", "import", "class", "interface", "object", "fun", "val", "var", "if", "else", "when", "for",
        "while", "do", "return", "break", "continue", "try", "catch", "finally", "throw", "is", "in", "as", "null", "true", "false",
        "this", "super", "data", "enum", "sealed", "private", "public", "internal", "protected", "override", "open", "abstract",
        "companion", "suspend", "inline", "lateinit", "const", "by", "init", "typealias", "static", "final", "void", "new",
        "extends", "implements", "int", "long", "boolean", "double", "float", "char", "byte", "short", "throws", "record")
    private val PY_KW = words("False", "None", "True", "and", "as", "assert", "async", "await", "break", "class", "continue", "def",
        "del", "elif", "else", "except", "finally", "for", "from", "global", "if", "import", "in", "is", "lambda", "nonlocal", "not",
        "or", "pass", "raise", "return", "try", "while", "with", "yield", "self")
    private val SH_KW = words("if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done", "case", "esac", "in",
        "function", "return", "exit", "export", "local", "echo", "cd", "set", "unset", "read", "shift", "source")

    private const val STR = """"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'"""
    private const val NUM = """\b(?:0x[0-9a-fA-F]+|\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)[fFLlu]?\b"""
    private const val FUNC = """\b[A-Za-z_$][\w$]*(?=\s*\()"""
    private const val TYPE = """\b[A-Z][A-Za-z0-9_]*\b"""

    /** Ordered (token, pattern) rules: earlier rules win where they overlap. */
    private class Rules(val rx: Regex, val toks: List<Tok>)

    private val RULES: Map<String, Rules> = run {
        // Each rule is one numbered group (the patterns themselves only use non-capturing groups).
        fun build(vararg rules: Pair<Tok, String>) =
            Rules(Regex(rules.joinToString("|") { (_, p) -> "($p)" }, RegexOption.MULTILINE), rules.map { it.first })
        val c = build(Tok.COMMENT to """//[^\n]*|/\*[\s\S]*?(?:\*/|\z)""", Tok.STRING to "$STR|`(?:\\\\.|[^`\\\\])*`",
            Tok.KEYWORD to JS_KW, Tok.NUMBER to NUM, Tok.FUNC to FUNC, Tok.TYPE to TYPE)
        val kt = build(Tok.COMMENT to """//[^\n]*|/\*[\s\S]*?(?:\*/|\z)""", Tok.STRING to "\"\"\"[\\s\\S]*?(?:\"\"\"|\\z)|$STR",
            Tok.KEYWORD to KT_KW, Tok.NUMBER to NUM, Tok.ATTR to """@\w+""", Tok.FUNC to FUNC, Tok.TYPE to TYPE)
        val py = build(Tok.COMMENT to """#[^\n]*""", Tok.STRING to "\"\"\"[\\s\\S]*?(?:\"\"\"|\\z)|'''[\\s\\S]*?(?:'''|\\z)|$STR",
            Tok.KEYWORD to PY_KW, Tok.NUMBER to NUM, Tok.ATTR to """@\w+""", Tok.FUNC to FUNC, Tok.TYPE to TYPE)
        val sh = build(Tok.COMMENT to """(?<![\w$])#[^\n]*""", Tok.STRING to STR, Tok.KEYWORD to SH_KW,
            Tok.PROP to """\$\{?\w+\}?""", Tok.NUMBER to NUM)
        val html = build(Tok.COMMENT to """<!--[\s\S]*?(?:-->|\z)""", Tok.TAG to """</?[A-Za-z][\w-]*|/?>|<!DOCTYPE[^>]*>""",
            Tok.STRING to STR, Tok.ATTR to """(?<=\s)[A-Za-z_:][\w:.-]*(?=\s*=)""")
        val css = build(Tok.COMMENT to """/\*[\s\S]*?(?:\*/|\z)""", Tok.STRING to STR, Tok.PROP to """[\w-]+(?=\s*:[^{}]*[;}])""",
            Tok.NUMBER to """#[0-9a-fA-F]{3,8}\b|-?\d+(?:\.\d+)?(?:px|em|rem|%|vh|vw|s|ms|deg|fr)?""", Tok.TAG to """[.#]?[\w-]+(?=[^{};]*\{)""",
            Tok.KEYWORD to """@[\w-]+|!important""")
        val json = build(Tok.PROP to """"(?:\\.|[^"\\\n])*"(?=\s*:)""", Tok.STRING to STR, Tok.NUMBER to NUM,
            Tok.KEYWORD to words("true", "false", "null"))
        val md = build(Tok.KEYWORD to """^#{1,6}\s.*$""", Tok.STRING to """`[^`\n]+`|^```.*$""", Tok.ATTR to """\*\*[^*\n]+\*\*|\[[^\]\n]+\]\([^)\n]+\)""",
            Tok.COMMENT to """^>.*$""", Tok.TAG to """^\s*(?:[-*+]|\d+\.)\s""")
        mapOf("js" to c, "mjs" to c, "cjs" to c, "ts" to c, "jsx" to c, "tsx" to c, "c" to c, "h" to c, "cpp" to c, "go" to c,
            "rs" to c, "swift" to c, "cs" to c, "kt" to kt, "kts" to kt, "java" to kt, "gradle" to kt, "py" to py,
            "sh" to sh, "bash" to sh, "zsh" to sh, "html" to html, "htm" to html, "xml" to html, "svg" to html,
            "css" to css, "scss" to css, "json" to json, "md" to md, "markdown" to md)
    }

    fun supports(fileName: String) = RULES.containsKey(fileName.substringAfterLast('.', "").lowercase())

    /** Colour spans for [text] in the language of [fileName]. */
    fun spans(fileName: String, text: String): List<Span> {
        val rules = RULES[fileName.substringAfterLast('.', "").lowercase()] ?: return emptyList()
        if (text.length > MAX_CHARS) return emptyList()
        val out = ArrayList<Span>()
        for (m in rules.rx.findAll(text)) {
            val g = (1..rules.toks.size).firstOrNull { m.groups[it] != null } ?: continue
            val t = rules.toks[g - 1]
            if (m.value.isNotEmpty()) out += Span(m.range.first, m.range.last + 1, t)
        }
        // Inside HTML, colour <script> and <style> contents as JS and CSS.
        if (fileName.substringAfterLast('.').lowercase() in setOf("html", "htm")) {
            for (blk in Regex("""(<script\b[^>]*>)([\s\S]*?)(</script>)|(<style\b[^>]*>)([\s\S]*?)(</style>)""").findAll(text)) {
                val isJs = blk.groups[2] != null
                val inner = blk.groups[if (isJs) 2 else 5] ?: continue
                val start = inner.range.first
                out.removeAll { it.start >= start && it.end <= inner.range.last + 1 }
                spans(if (isJs) "x.js" else "x.css", inner.value).forEach { out += Span(it.start + start, it.end + start, it.tok) }
            }
        }
        return out
    }
}
