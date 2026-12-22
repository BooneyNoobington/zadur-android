package de.zadur.core.model

/**
 * Finds a passage (e.g. a Word comment's anchor) in prose ignoring typography, dashes,
 * ellipses, emphasis markers, CriticMarkup, line breaks and whitespace runs.
 */
class PassageFinder(texts: List<Pair<String, String>>) {
    private class Plain(text: String, skipMarkup: Boolean) {
        val chars = ArrayList<Char>(text.length)
        private val starts = ArrayList<Int>(text.length)
        private val ends = ArrayList<Int>(text.length)

        init {
            val hidden = if (skipMarkup) {
                HIDDEN_REGEX.findAll(text).map { Utf16Range(it.range.first, it.range.last + 1) }.toList()
            } else emptyList()
            var hiddenIdx = 0
            var i = 0
            while (i < text.length) {
                val start = i
                val ch = text[i]
                val next = i + 1
                while (hiddenIdx < hidden.size && hidden[hiddenIdx].to <= start) hiddenIdx++
                if (hiddenIdx < hidden.size && hidden[hiddenIdx].from <= start) {
                    i = next
                    continue
                }
                when (ch) {
                    '„', '“', '”', '»', '«' -> add('"', start, next)
                    '‚', '‘', '’', '›', '‹' -> add('\'', start, next)
                    '–', '—', '‑', '-' -> {
                        if (skipMarkup && chars.lastOrNull() == '-' && ends.lastOrNull() == start) {
                            ends[ends.lastIndex] = next
                        } else {
                            add('-', start, next)
                        }
                    }
                    '*', '_' -> if (!skipMarkup) add(ch, start, next)
                    '…' -> repeat(3) { add('.', start, next) }
                    '\u00AD' -> Unit
                    else -> {
                        if (ch.isWhitespace()) {
                            if (chars.isNotEmpty() && chars.last() != ' ') add(' ', start, next)
                        } else {
                            add(ch.lowercaseChar(), start, next)
                        }
                    }
                }
                i = next
            }
        }

        private fun add(ch: Char, start: Int, end: Int) {
            chars.add(ch)
            starts.add(start)
            ends.add(end)
        }

        fun places(passage: List<Char>): List<Int> {
            val first = passage.firstOrNull() ?: return emptyList()
            if (chars.size < passage.size) return emptyList()
            val result = mutableListOf<Int>()
            for (s in 0..(chars.size - passage.size)) {
                if (chars[s] != first) continue
                var ok = true
                for (k in 1 until passage.size) {
                    if (chars[s + k] != passage[k]) {
                        ok = false
                        break
                    }
                }
                if (ok) result.add(s)
            }
            return result
        }

        fun range(start: Int, end: Int): Utf16Range = Utf16Range(starts[start], ends[end - 1])
    }

    private val items = texts.map { it.first to Plain(it.second, skipMarkup = true) }.toMutableList()

    fun update(id: String, text: String) {
        val idx = items.indexOfFirst { it.first == id }
        if (idx >= 0) items[idx] = id to Plain(text, skipMarkup = true)
    }

    fun find(passage: String, surroundings: Surroundings? = null): Pair<String, Utf16Range>? {
        val wanted = Plain(passage, skipMarkup = false).chars.toMutableList()
        if (wanted.lastOrNull() == ' ') wanted.removeAt(wanted.lastIndex)
        val before = surroundings?.let { Plain(it.before, skipMarkup = false).chars.filter { c -> c != ' ' } } ?: emptyList()
        val after = surroundings?.let { Plain(it.after, skipMarkup = false).chars.filter { c -> c != ' ' } } ?: emptyList()
        val knowsAround = before.size + after.size >= ENOUGH_AROUND
        if (wanted.size < if (knowsAround) 1 else 3) return null

        data class Candidate(val id: String, val range: Utf16Range, val around: Int, val whole: Boolean)
        var best: Candidate? = null

        for ((id, plain) in items) {
            for (start in plain.places(wanted)) {
                val end = start + wanted.size
                val around = commonNonSpaceReversed(before, plain.chars, start) +
                    commonNonSpaceForward(after, plain.chars, end)
                val whole = (start == 0 || !plain.chars[start - 1].isLetter()) &&
                    (end == plain.chars.size || !plain.chars[end].isLetter())
                val prev = best
                if (prev != null) {
                    val prevScore = prev.around * 2 + if (prev.whole) 1 else 0
                    val curScore = around * 2 + if (whole) 1 else 0
                    if (prevScore >= curScore) continue
                }
                best = Candidate(id, plain.range(start, end), around, whole)
            }
        }
        val winner = best ?: return null
        if (knowsAround && wanted.size < TELLING && winner.around < ENOUGH_AROUND) return null
        return winner.id to winner.range
    }

    private fun commonNonSpaceReversed(expected: List<Char>, haystack: List<Char>, beforeIdx: Int): Int {
        var count = 0
        var hi = beforeIdx - 1
        for (ei in expected.lastIndex downTo 0) {
            while (hi >= 0 && haystack[hi] == ' ') hi--
            if (hi < 0 || haystack[hi] != expected[ei]) break
            count++
            hi--
        }
        return count
    }

    private fun commonNonSpaceForward(expected: List<Char>, haystack: List<Char>, fromIdx: Int): Int {
        var count = 0
        var hi = fromIdx
        for (ch in expected) {
            while (hi < haystack.size && haystack[hi] == ' ') hi++
            if (hi >= haystack.size || haystack[hi] != ch) break
            count++
            hi++
        }
        return count
    }

    companion object {
        private val HIDDEN_REGEX = Regex("""\{>>[^\n]*?<<\}|\{==|==\}""")
        private const val TELLING = 24
        private const val ENOUGH_AROUND = 8

        fun find(passage: String, text: String): Utf16Range? =
            PassageFinder(listOf("" to text)).find(passage)?.second
    }
}

class CommentPlacement(
    commentIndices: List<Int>,
    entry: FeedbackEntry,
    surroundings: List<Surroundings?>,
    inputTexts: List<Pair<String, String>>
) {
    val texts: List<Pair<String, String>>
    val placed: List<Int>
    val missing: List<Int>
    val last: Pair<String, Utf16Range>?

    init {
        val finder = PassageFinder(inputTexts)
        val current = LinkedHashMap<String, String>().apply {
            for ((id, text) in inputTexts) putIfAbsent(id, text)
        }
        val changed = HashSet<String>()
        val placedList = mutableListOf<Int>()
        val missingList = mutableListOf<Int>()
        var lastPlaced: Pair<String, Utf16Range>? = null

        for (index in commentIndices) {
            val comment = entry.wordComments.getOrNull(index) ?: continue
            val place = finder.find(comment.anchor, surroundings.getOrNull(index))
            val text = place?.let { current[it.first] }
            if (place == null || text == null) {
                missingList.add(index)
                continue
            }
            val edit = CriticMarkup.placing(comment.text, comment.author, place.second, text)
            val updated = text.substring(0, edit.range.from) + edit.text + text.substring(edit.range.to)
            current[place.first] = updated
            finder.update(place.first, updated)
            changed.add(place.first)
            placedList.add(index)
            lastPlaced = place.first to Utf16Range(edit.range.from, edit.range.from + edit.text.length)
        }

        texts = inputTexts.mapNotNull { (id, _) -> if (id in changed) id to current[id]!! else null }
        placed = placedList
        missing = missingList
        last = lastPlaced
    }
}
