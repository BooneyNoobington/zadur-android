package de.zadur.core.model

import java.text.NumberFormat
import java.util.Locale

/** Plain text search across scenes, matching ZadurKit/TextSearch.swift. */
object TextSearch {
    fun ranges(query: String, text: String, caseSensitive: Boolean): List<Utf16Range> {
        if (query.isEmpty()) return emptyList()
        val result = mutableListOf<Utf16Range>()
        var start = 0
        while (start < text.length) {
            val idx = text.indexOf(query, startIndex = start, ignoreCase = !caseSensitive)
            if (idx < 0) break
            val end = idx + query.length
            result.add(Utf16Range(idx, end))
            start = end
        }
        return result
    }

    fun replacingAll(query: String, replacement: String, text: String): Pair<String, Int> {
        val found = ranges(query, text, caseSensitive = true)
        if (found.isEmpty()) return text to 0
        val sb = StringBuilder(text)
        for (r in found.asReversed()) {
            sb.replace(r.from, r.to, replacement)
        }
        return sb.toString() to found.size
    }
}

data class BookSearch(
    val query: String = "",
    val matches: List<Match> = emptyList(),
    private val order: List<String> = emptyList()
) {
    data class Match(val sceneId: String, val range: Utf16Range)

    val sceneCount: Int get() = matches.map { it.sceneId }.toSet().size

    fun indicesIn(sceneId: String?): List<Int> =
        matches.indices.filter { matches[it].sceneId == sceneId }

    fun indexIn(sceneId: String?, fromCursor: Int): Int? {
        val here = indicesIn(sceneId)
        return here.firstOrNull { matches[it].range.from >= fromCursor } ?: here.firstOrNull()
    }

    fun indexAfter(current: Int?, inSceneId: String?, forward: Boolean): Int? {
        if (matches.isEmpty()) return null
        if (current != null) {
            return (current + if (forward) 1 else matches.size - 1) % matches.size
        }
        val place = order.withIndex().associate { it.value to it.index }
        val here = inSceneId?.let { place[it] } ?: -1
        return if (forward) {
            matches.indexOfFirst { (place[it.sceneId] ?: 0) > here }.takeIf { it >= 0 } ?: 0
        } else {
            matches.indexOfLast { (place[it.sceneId] ?: 0) < here }.takeIf { it >= 0 } ?: matches.lastIndex
        }
    }

    fun status(current: Int?): String {
        val nf = NumberFormat.getIntegerInstance(Locale.GERMAN)
        if (query.isEmpty()) return ""
        if (matches.isEmpty()) return "Nicht gefunden"
        if (current != null) return "${nf.format(current + 1)} von ${nf.format(matches.size)}"
        return if (matches.size == 1) "1 Treffer" else "${nf.format(matches.size)} Treffer"
    }

    fun replaceAllQuestion(replacement: String): String {
        val nf = NumberFormat.getIntegerInstance(Locale.GERMAN)
        val places = if (matches.size == 1) "einer Stelle" else "${nf.format(matches.size)} Stellen"
        val scenes = inScenes(sceneCount)
        return if (replacement.isEmpty()) {
            "„$query“ an $places in $scenes löschen?"
        } else {
            "„$query“ an $places in $scenes durch „$replacement“ ersetzen?"
        }
    }

    companion object {
        const val REPLACE_ALL_EXPLANATION =
            "Vorher sichert Zadur einen Schnappschuss: Im Verlauf jeder Szene lässt sich der alte Stand wiederherstellen."

        fun search(query: String, caseSensitive: Boolean, texts: List<Pair<String, String>>): BookSearch {
            if (query.isEmpty()) return BookSearch()
            val matches = mutableListOf<Match>()
            for ((id, text) in texts) {
                for (r in TextSearch.ranges(query, text, caseSensitive)) {
                    matches.add(Match(id, r))
                }
            }
            return BookSearch(query = query, matches = matches, order = texts.map { it.first })
        }

        fun replaced(count: Int, scenes: Int): String {
            val nf = NumberFormat.getIntegerInstance(Locale.GERMAN)
            return "${nf.format(count)}-mal ersetzt, in ${inScenes(scenes)}. Der Stand davor ist als Schnappschuss im Verlauf."
        }

        private fun inScenes(count: Int): String {
            val nf = NumberFormat.getIntegerInstance(Locale.GERMAN)
            return if (count == 1) "einer Szene" else "${nf.format(count)} Szenen"
        }
    }
}

/** Excerpt around a range within its line, stripping CriticMarkup. */
data class TextExcerpt(val before: String, val after: String) {
    companion object {
        private val markup = Regex("""\{>>[^\n]*?<<\}|\{==|==\}|\{>>|<<\}""")
        private const val FARTHEST = 2000

        fun around(range: Utf16Range, text: String, reach: Int = 40): TextExcerpt {
            val safeFrom = range.from.coerceIn(0, text.length)
            val safeTo = range.to.coerceIn(safeFrom, text.length)
            val lineStart = text.lastIndexOf('\n', (safeFrom - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
            val lineEnd = text.indexOf('\n', safeTo).let { if (it < 0) text.length else it }
            val from = maxOf(lineStart, safeFrom - FARTHEST)
            val to = minOf(lineEnd, safeTo + FARTHEST)
            val head = markup.replace(text.substring(from, safeFrom), "")
            val tail = markup.replace(text.substring(safeTo, to), "").trimEnd('\r', '\n')
            val before = if (head.length > reach) "…" + head.takeLast(reach) else head
            val after = if (tail.length > reach) tail.take(reach) + "…" else tail
            return TextExcerpt(before, after)
        }
    }
}
