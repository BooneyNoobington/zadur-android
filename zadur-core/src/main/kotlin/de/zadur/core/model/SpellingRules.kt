package de.zadur.core.model

data class SpellingHint(
    val range: Utf16Range,
    val word: String,
    val suggestion: String,
    val reason: String
)

data class MisspelledWord(
    val range: Utf16Range,
    val word: String
)

/** Shared spelling rules (wiki names + genitives, book words, comment skipping, German apostrophe hints). */
object SpellingRules {
    private val commentRegex = Regex("""\{>>.*?<<\}""", RegexOption.DOT_MATCHES_ALL)
    private val possessiveRegex = Regex("""(?<![\p{L}\p{N}])(\p{L}[\p{L}\p{N}]*)(['’])s(?![\p{L}\p{N}])""")
    private val nonWordRegex = Regex("""[^\p{L}\p{N}]+""")
    private val genitiveEndChars = setOf('s', 'ß', 'x', 'z', 'S', 'X', 'Z')

    fun allowedForms(words: Collection<String>): Set<String> = buildSet {
        for (entry in words) {
            add(entry)
            for (part in parts(entry)) {
                add(part)
                add("${part}s")
                if (part.last() in genitiveEndChars) add("${part}ens")
            }
        }
    }

    fun nameParts(names: Collection<String>): Set<String> =
        names.flatMap(::parts).toSet()

    private fun parts(entry: String): List<String> =
        entry.split(nonWordRegex).filter { it.isNotEmpty() }

    fun commentRanges(text: String): List<Utf16Range> =
        commentRegex.findAll(text).map { Utf16Range(it.range.first, it.range.last + 1) }.toList()

    fun apostropheHints(
        text: String,
        language: String,
        names: Set<String>,
        allowed: Set<String>
    ): List<SpellingHint> {
        if (!language.lowercase().startsWith("de")) return emptyList()
        val comments = commentRanges(text)
        return possessiveRegex.findAll(text).mapNotNull { m ->
            val range = Utf16Range(m.range.first, m.range.last + 1)
            val word = m.value
            val base = m.groupValues[1]
            val apostrophe = m.groupValues[2]
            if (base !in names || "${base}s" in names || word in allowed) return@mapNotNull null
            if (comments.any { it.overlaps(range) }) return@mapNotNull null
            if (base.last() in genitiveEndChars) {
                SpellingHint(
                    range = range,
                    word = word,
                    suggestion = base + apostrophe,
                    reason = "Bei Namen auf s, ß, x oder z steht im Genitiv nur der Apostroph."
                )
            } else {
                SpellingHint(
                    range = range,
                    word = word,
                    suggestion = "${base}s",
                    reason = "Im Deutschen steht beim Genitiv kein Apostroph."
                )
            }
        }.toList()
    }

    /** Filters raw misspelled words against comments and allowed forms. */
    fun filterMisspellings(
        text: String,
        raw: List<MisspelledWord>,
        allowed: Set<String>
    ): List<MisspelledWord> {
        val comments = commentRanges(text)
        return raw.filter { m ->
            m.word !in allowed && comments.none { it.overlaps(m.range) }
        }
    }
}

data class SpellingIssue(
    val word: String,
    val occurrences: List<Occurrence>,
    val suggestion: String? = null,
    val reason: String? = null
) {
    data class Occurrence(
        val sceneId: String,
        val range: Utf16Range,
        val excerpt: TextExcerpt
    ) {
        val id: String get() = "$sceneId-${range.from}"
    }

    val sceneIds: Set<String> get() = occurrences.map { it.sceneId }.toSet()
    val frequency: String get() = if (occurrences.size == 1) "Kommt einmal vor." else "Kommt ${occurrences.size}-mal vor."

    companion object {
        fun replaced(word: String, replacement: String, count: Int): String =
            "„$word“ an $count ${if (count == 1) "Stelle" else "Stellen"} durch „$replacement“ ersetzt"
    }
}

class SpellingReview {
    data class Finds(
        val misspellings: List<MisspelledWord>,
        val hints: List<SpellingHint>
    ) {
        fun rangesOf(word: String): List<Utf16Range> =
            misspellings.filter { it.word == word }.map { it.range } +
                hints.filter { it.word == word }.map { it.range }
    }

    private data class Find(
        val word: String,
        val occurrence: SpellingIssue.Occurrence,
        val suggestion: String?,
        val reason: String?
    )

    private val order = mutableListOf<String>()
    private val finds = LinkedHashMap<String, MutableList<Find>>()
    var issues: List<SpellingIssue> = emptyList()
        private set

    fun setAll(scenes: List<Triple<String, String, Finds>>) {
        order.clear()
        finds.clear()
        for ((id, text, f) in scenes) {
            order.add(id)
            putFinds(id, text, f)
        }
        collect()
    }

    fun update(sceneId: String, text: String, f: Finds) {
        if (sceneId !in order) order.add(sceneId)
        putFinds(sceneId, text, f)
        collect()
    }

    fun drop(word: String, isUnknown: (String) -> Boolean) {
        val others = issues
            .filter { it.word != word && it.reason == null && !isUnknown(it.word) }
            .map { it.word }
            .toSet()
        for (id in order) {
            finds[id]?.removeAll { it.word == word || it.word in others }
        }
        collect()
    }

    private fun putFinds(sceneId: String, text: String, f: Finds) {
        fun occ(r: Utf16Range) = SpellingIssue.Occurrence(sceneId, r, TextExcerpt.around(r, text))
        val list = (f.misspellings.map { Find(it.word, occ(it.range), null, null) } +
            f.hints.map { Find(it.word, occ(it.range), it.suggestion, it.reason) })
            .sortedBy { it.occurrence.range.from }
            .toMutableList()
        finds[sceneId] = list
    }

    private fun collect() {
        val grouped = LinkedHashMap<String, MutableList<Find>>()
        for (id in order) {
            for (item in finds[id].orEmpty()) {
                grouped.getOrPut(item.word) { mutableListOf() }.add(item)
            }
        }
        issues = grouped.entries.map { (word, list) ->
            val first = list.first()
            SpellingIssue(
                word = word,
                occurrences = list.map { it.occurrence },
                suggestion = first.suggestion,
                reason = first.reason
            )
        }.sortedWith(compareByDescending<SpellingIssue> { it.occurrences.size }.thenBy { it.word.lowercase() })
    }

    companion object {
        fun replacing(ranges: List<Utf16Range>, text: String, replacement: String): String {
            val sb = StringBuilder(text)
            for (r in ranges.sortedByDescending { it.from }) {
                if (r.from in 0..sb.length && r.to in r.from..sb.length) {
                    sb.replace(r.from, r.to, replacement)
                }
            }
            return sb.toString()
        }
    }
}
