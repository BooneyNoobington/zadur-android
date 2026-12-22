package de.zadur.core.model

/** Word-level diff of two texts for history comparison and conflict highlighting. */
object WordDiff {
    enum class Kind { SAME, INSERTED, REMOVED }
    data class Segment(val kind: Kind, val text: String)
    data class Summary(val insertedWords: Int = 0, val removedWords: Int = 0)

    private enum class TokenClass { WORD, SPACE, OTHER }

    internal fun tokenize(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        fun classify(c: Char): TokenClass = when {
            c.isLetterOrDigit() -> TokenClass.WORD
            c.isWhitespace() -> TokenClass.SPACE
            else -> TokenClass.OTHER
        }
        val tokens = mutableListOf<String>()
        var start = 0
        var current: TokenClass? = null
        for (i in text.indices) {
            val kind = classify(text[i])
            if (current != null && kind == current && kind != TokenClass.OTHER) continue
            if (i != start) tokens.add(text.substring(start, i))
            start = i
            current = kind
        }
        if (start < text.length) tokens.add(text.substring(start))
        return tokens
    }

    /** Myers shortest-edit-script diff on tokens. */
    fun diff(old: String, new: String): List<Segment> {
        val a = tokenize(old)
        val b = tokenize(new)
        if (a == b) return if (old.isEmpty()) emptyList() else listOf(Segment(Kind.SAME, old))
        if (a.isEmpty()) return listOf(Segment(Kind.INSERTED, new))
        if (b.isEmpty()) return listOf(Segment(Kind.REMOVED, old))

        // Trim common prefix & suffix for speed on large scenes
        var prefix = 0
        val minLen = minOf(a.size, b.size)
        while (prefix < minLen && a[prefix] == b[prefix]) prefix++
        var suffix = 0
        while (suffix < minLen - prefix && a[a.size - 1 - suffix] == b[b.size - 1 - suffix]) suffix++

        val aMid = a.subList(prefix, a.size - suffix)
        val bMid = b.subList(prefix, b.size - suffix)

        val segments = mutableListOf<Segment>()
        fun append(kind: Kind, token: String) {
            if (segments.isNotEmpty() && segments.last().kind == kind) {
                segments[segments.lastIndex] = Segment(kind, segments.last().text + token)
            } else {
                segments.add(Segment(kind, token))
            }
        }

        for (i in 0 until prefix) append(Kind.SAME, a[i])
        val ops = myers(aMid, bMid)
        for ((kind, tok) in ops) append(kind, tok)
        for (i in a.size - suffix until a.size) append(Kind.SAME, a[i])
        return segments
    }

    private fun myers(a: List<String>, b: List<String>): List<Pair<Kind, String>> {
        val n = a.size
        val m = b.size
        if (n == 0) return b.map { Kind.INSERTED to it }
        if (m == 0) return a.map { Kind.REMOVED to it }
        val max = n + m
        // Guard against extreme pathological inputs
        if (max > 12_000) {
            return a.map { Kind.REMOVED to it } + b.map { Kind.INSERTED to it }
        }
        val offset = max
        val v = IntArray(2 * max + 1)
        val trace = ArrayList<IntArray>()

        outer@ for (d in 0..max) {
            trace.add(v.copyOf())
            var k = -d
            while (k <= d) {
                var x = if (k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1])) {
                    v[offset + k + 1]
                } else {
                    v[offset + k - 1] + 1
                }
                var y = x - k
                while (x < n && y < m && a[x] == b[y]) {
                    x++
                    y++
                }
                v[offset + k] = x
                if (x >= n && y >= m) break@outer
                k += 2
            }
        }

        val result = ArrayList<Pair<Kind, String>>()
        var x = n
        var y = m
        for (d in trace.size - 1 downTo 1) {
            val prevV = trace[d]
            val k = x - y
            val prevK = if (k == -d || (k != d && prevV[offset + k - 1] < prevV[offset + k + 1])) {
                k + 1
            } else {
                k - 1
            }
            val prevX = prevV[offset + prevK]
            val prevY = prevX - prevK
            while (x > prevX && y > prevY) {
                result.add(Kind.SAME to a[x - 1])
                x--
                y--
            }
            if (x == prevX) {
                result.add(Kind.INSERTED to b[prevY])
            } else {
                result.add(Kind.REMOVED to a[prevX])
            }
            x = prevX
            y = prevY
        }
        while (x > 0 && y > 0) {
            result.add(Kind.SAME to a[x - 1])
            x--
            y--
        }
        result.reverse()
        return result
    }

    fun summary(segments: List<Segment>): Summary {
        var inserted = 0
        var removed = 0
        for (s in segments) {
            when (s.kind) {
                Kind.INSERTED -> inserted += TextStats.words(s.text)
                Kind.REMOVED -> removed += TextStats.words(s.text)
                Kind.SAME -> Unit
            }
        }
        return Summary(inserted, removed)
    }
}
