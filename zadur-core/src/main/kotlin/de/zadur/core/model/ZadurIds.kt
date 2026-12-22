package de.zadur.core.model

import java.security.SecureRandom
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

/** UTF-16 range matching CodeMirror 6 offsets (`from` inclusive, `to` exclusive). */
data class Utf16Range(val from: Int, val to: Int) {
    val length: Int get() = (to - from).coerceAtLeast(0)
    fun overlaps(other: Utf16Range): Boolean = from < other.to && other.from < to
    fun contains(offset: Int): Boolean = offset in from until to
}

/** Short random identifiers for scenes, chapters and parts (`7f3a9c`). */
object ZadurId {
    private const val ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyz"
    private val random = SecureRandom()

    fun make(prefix: String = "", avoiding: Set<String> = emptySet()): String {
        while (true) {
            val sb = StringBuilder(prefix.length + 6)
            sb.append(prefix)
            repeat(6) {
                sb.append(ALPHABET[random.nextInt(ALPHABET.length)])
            }
            val id = sb.toString()
            if (id !in avoiding) return id
        }
    }
}

/** Word counts and comment stripping (CriticMarkup comments don't count as words). */
object TextStats {
    private val commentRegex = Regex("""\{>>[^\n]*?<<\}""")
    private val highlightDelimitersRegex = Regex("""\{==|==\}""")

    fun stripComments(text: String): String {
        val withoutComments = commentRegex.replace(text, "")
        return highlightDelimitersRegex.replace(withoutComments, "")
    }

    fun words(text: String, locale: Locale = Locale.GERMAN): Int {
        val prose = stripComments(text)
        if (prose.isBlank()) return 0
        val iter = BreakIterator.getWordInstance(locale)
        iter.setText(prose)
        var count = 0
        var start = iter.first()
        var end = iter.next()
        while (end != BreakIterator.DONE) {
            if (hasWordChar(prose, start, end)) {
                count++
            }
            start = end
            end = iter.next()
        }
        return count
    }

    /** The first few words of a text, for scenes without a title. */
    fun opening(text: String, limit: Int = 7, locale: Locale = Locale.GERMAN): String {
        val prose = stripComments(text)
        if (prose.isBlank()) return ""
        val iter = BreakIterator.getWordInstance(locale)
        iter.setText(prose)
        val result = mutableListOf<String>()
        var start = iter.first()
        var end = iter.next()
        while (end != BreakIterator.DONE && result.size < limit) {
            if (hasWordChar(prose, start, end)) {
                result.add(prose.substring(start, end))
            }
            start = end
            end = iter.next()
        }
        return if (result.isEmpty()) "" else result.joinToString(" ") + "…"
    }

    private fun hasWordChar(text: String, start: Int, end: Int): Boolean {
        var i = start
        while (i < end) {
            val cp = text.codePointAt(i)
            if (Character.isLetterOrDigit(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }
}

/** Safety copies of unsaved work (Crea spec §9.6): one hidden ref per device. */
object Snapshots {
    fun ref(device: String): String = "refs/crea/snapshots/$device"
    fun message(device: String): String = "Schnappschuss\n\nCrea-Snapshot: $device\n"
}

/** File and branch names from a title, keeping umlauts and case. */
object Slug {
    private val forbidden = setOf(
        '~', '^', ':', '?', '*', '[', ']', '\\', '@', '{', '}', '/', '.', '"', '\'', '`',
        '!', '$', '&', '(', ')', '<', '>', '|', ';', ',', '#', '%'
    )

    fun make(name: String): String {
        val normalized = Normalizer.normalize(name, Normalizer.Form.NFC)
        val words = normalized.split(Regex("\\s+")).map { part ->
            buildString {
                for (ch in part) {
                    if (ch !in forbidden && !Character.isISOControl(ch)) {
                        append(ch)
                    }
                }
            }
        }.filter { it.isNotEmpty() }
        var slug = words.joinToString("-")
        while (slug.contains("--")) {
            slug = slug.replace("--", "-")
        }
        slug = slug.trim('-')
        return slug.ifEmpty { "experiment" }
    }
}
