package de.zadur.core.model

import java.io.File
import java.text.Normalizer

/** A comment or TODO somewhere in the book (CriticMarkup in a scene). UTF-16 offsets. */
data class NoteItem(
    val sceneId: String,
    val sceneTitle: String,
    val kind: Kind,
    val author: String?,
    val text: String,
    val highlighted: String?,
    val from: Int,
    val to: Int
) {
    enum class Kind { COMMENT, TODO }
    val id: String get() = "$sceneId@$from"
}

object CriticMarkup {
    internal val pattern = Regex("""\{==([^\n]*?)==\}\{>>([^\n]*?)<<\}|\{>>([^\n]*?)<<\}""")
    private val todoRegex = Regex("""^TODO\b[:\s]*""", RegexOption.IGNORE_CASE)
    private val atRegex = Regex("""^@([^:\n]{1,40}):\s*""")

    fun notes(body: String, sceneId: String, sceneTitle: String): List<NoteItem> =
        pattern.findAll(body).map { m ->
            val highlighted = m.groups[1]?.value
            var text = (m.groups[2]?.value ?: m.groups[3]?.value ?: "").trim()
            var kind = NoteItem.Kind.COMMENT
            var author: String? = null
            val todoMatch = todoRegex.find(text)
            if (todoMatch != null) {
                kind = NoteItem.Kind.TODO
                text = text.substring(todoMatch.range.last + 1)
            } else {
                val atMatch = atRegex.find(text)
                if (atMatch != null) {
                    author = atMatch.groupValues[1].trim()
                    text = text.substring(atMatch.range.last + 1)
                }
            }
            NoteItem(
                sceneId = sceneId,
                sceneTitle = sceneTitle,
                kind = kind,
                author = author,
                text = text,
                highlighted = highlighted,
                from = m.range.first,
                to = m.range.last + 1
            )
        }.toList()

    fun removing(note: NoteItem, fromBody: String): String? {
        if (note.from < 0 || note.to > fromBody.length || note.from >= note.to) return null
        val current = fromBody.substring(note.from, note.to)
        if (!current.startsWith("{") || !current.endsWith("}")) return null
        return fromBody.substring(0, note.from) + (note.highlighted ?: "") + fromBody.substring(note.to)
    }

    fun commentAuthor(writer: String?, bookAuthors: List<String>): String? {
        val name = writer?.trim().orEmpty()
        if (name.isEmpty() || bookAuthors.isEmpty()) return null
        return if (bookAuthors.any { sameName(it, name) }) null else name
    }

    fun authorsLine(authors: List<String>): String = when {
        authors.size > 1 -> authors.dropLast(1).joinToString(", ") + " und " + authors.last()
        authors.size == 1 -> authors.first()
        else -> ""
    }

    fun sameName(a: String, b: String): Boolean {
        fun words(s: String): List<String> {
            val folded = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replace(Regex("""\p{Mn}"""), "")
                .lowercase()
            return folded.split(Regex("""[^\p{L}]+""")).filter { it.isNotEmpty() }
        }
        val x = words(a)
        val y = words(b)
        if (x.isEmpty() || y.isEmpty()) return false
        val (short, long) = if (x.size <= y.size) x to y else y to x
        return short.all { it in long }
    }

    fun comment(text: String, author: String?, aroundPassage: String? = null): String {
        val clean = text.replace("\n", " ").replace("<<}", "<< }")
        val name = author.orEmpty().replace(":", " ").trim().replace(Regex("\\s+"), " ").take(40)
        val content = (if (name.isEmpty()) "" else "@$name: ") + clean
        return if (!aroundPassage.isNullOrEmpty()) "{==$aroundPassage==}{>>$content<<}" else "{>>$content<<}"
    }

    data class PlacementEdit(val range: Utf16Range, val text: String)

    fun placing(text: String, author: String?, at: Utf16Range, inBody: String): PlacementEdit {
        val others = pattern.findAll(inBody).map { Utf16Range(it.range.first, it.range.last + 1) }.toList()
        val clamped = Utf16Range(
            at.from.coerceIn(0, inBody.length),
            at.to.coerceIn(at.from.coerceIn(0, inBody.length), inBody.length)
        )
        val passage = firstLine(clamped, inBody)
        val whole = if (others.none { it.overlaps(passage) }) withEmphasis(passage, inBody) else null
        if (whole != null && whole.length > 0) {
            return PlacementEdit(whole, comment(text, author, inBody.substring(whole.from, whole.to)))
        }
        var place = passage.to
        while (true) {
            val next = others.firstOrNull { place in it.from until it.to } ?: break
            place = next.to
        }
        return PlacementEdit(Utf16Range(place, place), comment(text, author))
    }

    private fun firstLine(range: Utf16Range, body: String): Utf16Range {
        var from = range.from
        var to = range.to
        while (from < to && body[from].isWhitespace()) from++
        val nl = body.indexOf('\n', from)
        if (nl in from until to) to = nl
        while (to > from && body[to - 1].isWhitespace()) to--
        return Utf16Range(from, to)
    }

    private fun withEmphasis(range: Utf16Range, body: String): Utf16Range? {
        var from = range.from
        var to = range.to
        for (mark in charArrayOf('*', '_')) {
            val runs = mutableMapOf<Int, Int>()
            var pos = range.from
            while (pos < range.to) {
                var len = 0
                while (pos + len < range.to && body[pos + len] == mark) len++
                if (len > 0) runs[len] = (runs[len] ?: 0) + 1
                pos += maxOf(len, 1)
            }
            for ((len, count) in runs) {
                if (count % 2 == 1) {
                    fun isRun(start: Int): Boolean =
                        start >= 0 && start + len <= body.length && (start until start + len).all { body[it] == mark }
                    when {
                        isRun(from - len) -> from -= len
                        isRun(to) -> to += len
                        else -> return null
                    }
                }
            }
        }
        return Utf16Range(from, to)
    }

    object OwnBookMark {
        private const val REL_PATH = ".local/zadur-own-book"

        fun isSet(bookDir: File): Boolean = File(bookDir, REL_PATH).isFile

        fun set(own: Boolean, bookDir: File) {
            val file = File(bookDir, REL_PATH)
            if (own) {
                file.parentFile?.mkdirs()
                file.writeText("Auf diesem Gerät als eigenes Buch markiert: Kommentare ohne Namen.\n", Charsets.UTF_8)
            } else if (file.exists()) {
                file.delete()
            }
        }
    }
}
