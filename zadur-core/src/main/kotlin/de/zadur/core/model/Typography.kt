package de.zadur.core.model

/** A book's quotation marks: typed quotes become these, exports set them. */
enum class QuoteStyle(val rawValue: String, val label: String) {
    GUILLEMETS("guillemets", "»Buch« ›Zitat‹"),
    DE("de", "„Deutsch“ ‚Zitat‘"),
    EN("en", "“English” ‘quote’");

    data class Marks(val dOpen: Char, val dClose: Char, val sOpen: Char, val sClose: Char)

    val marks: Marks
        get() = when (this) {
            GUILLEMETS -> Marks('»', '«', '›', '‹')
            DE -> Marks('„', '“', '‚', '‘')
            EN -> Marks('“', '”', '‘', '’')
        }

    val sample: String get() = "${marks.dOpen}…${marks.dClose}"

    companion object {
        fun fromRaw(raw: String?): QuoteStyle? = entries.firstOrNull { it.rawValue == raw }
        fun standard(language: String): QuoteStyle =
            if (language.lowercase().startsWith("en")) EN else GUILLEMETS
    }
}

enum class ExportQuotes(val rawValue: String) {
    GUILLEMETS("guillemets"),
    DE("de"),
    EN("en"),
    KEEP("keep");

    val style: QuoteStyle?
        get() = when (this) {
            GUILLEMETS -> QuoteStyle.GUILLEMETS
            DE -> QuoteStyle.DE
            EN -> QuoteStyle.EN
            KEEP -> null
        }

    val label: String get() = style?.label ?: "unverändert"

    companion object {
        fun fromStyle(style: QuoteStyle): ExportQuotes = when (style) {
            QuoteStyle.GUILLEMETS -> GUILLEMETS
            QuoteStyle.DE -> DE
            QuoteStyle.EN -> EN
        }
    }
}

object Typography {
    private val doubleMarks = setOf('"', '„', '“', '”', '»', '«')
    private val singleMarks = setOf('\'', '‚', '‘', '’', '›', '‹')
    private const val APOSTROPHE = '’'
    private val openingPunct = setOf('(', '[', '{', '–', '—', '-', '/', '>')

    /** Converts every quotation mark in `text` to the chosen style. */
    fun quotes(text: String, style: QuoteStyle): String {
        val m = style.marks
        val chars = text.toCharArray()
        val out = StringBuilder(chars.size)
        var singleOpen = false

        fun before(index: Int, seq: CharSequence): Char? {
            var j = index - 1
            while (j >= 0 && (seq[j] == '*' || seq[j] == '_')) j--
            return if (j >= 0) seq[j] else null
        }

        fun isWordChar(c: Char?): Boolean = c != null && (c.isLetter() || c.isDigit())
        fun isOpeningContext(previous: Char?): Boolean =
            previous == null || previous.isWhitespace() || previous in openingPunct

        fun opens(previous: Char?): Boolean =
            isOpeningContext(previous) || previous == m.dOpen || previous == m.sOpen

        fun closesLater(afterIndex: Int): Boolean {
            var k = afterIndex + 1
            while (k < chars.size && chars[k] != '\n') {
                if (chars[k] in singleMarks) {
                    val next = if (k + 1 < chars.size) chars[k + 1] else null
                    if (!(isWordChar(chars[k - 1]) && isWordChar(next))) {
                        val previous = before(k, text)
                        val opening = isOpeningContext(previous) ||
                            (previous != null && previous in doubleMarks && isWordChar(next))
                        return !opening
                    }
                }
                k++
            }
            return false
        }

        for (i in chars.indices) {
            val c = chars[i]
            if (c == '\n') singleOpen = false
            when {
                c in doubleMarks -> {
                    out.append(if (opens(before(out.length, out))) m.dOpen else m.dClose)
                }
                c in singleMarks -> {
                    val previous = before(out.length, out)
                    val lastOut = if (out.isNotEmpty()) out[out.length - 1] else null
                    val next = if (i + 1 < chars.size) chars[i + 1] else null
                    when {
                        isWordChar(lastOut) && isWordChar(next) -> out.append(APOSTROPHE)
                        opens(previous) -> {
                            if (closesLater(i)) {
                                out.append(m.sOpen)
                                singleOpen = true
                            } else {
                                out.append(APOSTROPHE)
                            }
                        }
                        singleOpen -> {
                            out.append(m.sClose)
                            singleOpen = false
                        }
                        isWordChar(lastOut) -> out.append(APOSTROPHE)
                        else -> out.append(m.sClose)
                    }
                }
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    fun changes(old: String, new: String): Int {
        val minLen = minOf(old.length, new.length)
        var count = kotlin.math.abs(old.length - new.length)
        for (i in 0 until minLen) {
            if (old[i] != new[i]) count++
        }
        return count
    }

    /** `--` between spaces becomes an en-dash `–`, `...` an ellipsis `…`. */
    fun dashesAndEllipses(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '.' && i + 2 < text.length && text[i + 1] == '.' && text[i + 2] == '.') {
                out.append('…')
                i += 3
            } else if (
                c == '-' && i + 1 < text.length && text[i + 1] == '-' &&
                (out.isEmpty() || out[out.length - 1].isWhitespace()) &&
                (i + 2 >= text.length || text[i + 2].isWhitespace())
            ) {
                out.append('–')
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    fun apply(text: String, quotes: ExportQuotes): String {
        val style = quotes.style ?: return text
        return quotes(dashesAndEllipses(text), style)
    }
}
