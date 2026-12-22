package de.zadur.core.model

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

class WordDocumentException(message: String) : Exception(message)

/**
 * Reads comments from a returned `.docx` file (Word, LibreOffice, Pages, Google Docs).
 * Disables XML external entities (XXE) and bounds entry size.
 */
object WordDocument {
    private const val MAX_PART_SIZE = 256L * 1024 * 1024
    private const val CONTEXT_LENGTH = 120
    private const val WORDS_AT_POINT = 4

    data class Found(
        val comment: WordComment,
        val before: String,
        val after: String
    )

    fun comments(docx: File): List<Found> {
        val name = docx.name
        if (!docx.isFile) throw WordDocumentException("„$name“ ist keine Word-Datei (.docx).")
        val magic = ByteArray(4)
        docx.inputStream().use { it.read(magic) }
        if (magic[0] == 0xD0.toByte() && magic[1] == 0xCF.toByte() && magic[2] == 0x11.toByte() && magic[3] == 0xE0.toByte()) {
            throw WordDocumentException("„$name“ ist im alten Word-Format (.doc) oder mit einem Passwort geschützt. Bitte als .docx ohne Passwort sichern lassen.")
        }

        val zip = try {
            ZipFile(docx)
        } catch (_: Exception) {
            throw WordDocumentException("„$name“ ist keine Word-Datei (.docx).")
        }

        return zip.use { zf ->
            fun readPart(path: String): ByteArray? {
                val entry = zf.getEntry(path) ?: return null
                if (entry.size > MAX_PART_SIZE) throw WordDocumentException("Die Word-Datei „$name“ ist beschädigt.")
                return zf.getInputStream(entry).use { it.readBytes() }
            }

            fun <T : DefaultHandler> parse(data: ByteArray, handler: T): T {
                try {
                    val spf = SAXParserFactory.newInstance().apply {
                        isNamespaceAware = true
                        setFeatureSafe("http://apache.org/xml/features/disallow-doctype-decl", true)
                        setFeatureSafe("http://xml.org/sax/features/external-general-entities", false)
                        setFeatureSafe("http://xml.org/sax/features/external-parameter-entities", false)
                    }
                    spf.newSAXParser().parse(InputSource(ByteArrayInputStream(data)), handler)
                    return handler
                } catch (_: Exception) {
                    throw WordDocumentException("Die Word-Datei „$name“ ist beschädigt.")
                }
            }

            fun related(path: String, kind: String): String? {
                val folder = if ('/' in path) path.substringBeforeLast('/') else ""
                val file = path.substringAfterLast('/')
                val relPath = (if (folder.isEmpty()) "" else "$folder/") + "_rels/$file.rels"
                val data = readPart(relPath) ?: return null
                val target = parse(data, RelationshipsHandler()).targets[kind] ?: return null
                return resolvePath(target, folder)
            }

            val textPath = related("", "officeDocument") ?: "word/document.xml"
            val textData = readPart(textPath) ?: throw WordDocumentException("„$name“ ist keine Word-Datei (.docx).")
            val commentsPath = related(textPath, "comments") ?: "word/comments.xml"
            val commentsData = readPart(commentsPath) ?: return emptyList()
            val rawComments = parse(commentsData, CommentsHandler()).comments
            if (rawComments.isEmpty()) return emptyList()
            parse(textData, DocumentTextHandler()).place(rawComments)
        }
    }

    private fun SAXParserFactory.setFeatureSafe(name: String, value: Boolean) {
        try {
            setFeature(name, value)
        } catch (_: Exception) {
        }
    }

    private fun resolvePath(target: String, folder: String): String {
        val parts = if (target.startsWith("/")) mutableListOf() else folder.split('/').filter { it.isNotEmpty() }.toMutableList()
        for (part in target.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(part)
            }
        }
        return parts.joinToString("/")
    }

    private fun isWordNs(uri: String?): Boolean = uri?.contains("/wordprocessingml/") == true

    private fun attrValue(attrs: Attributes, local: String): String? {
        for (i in 0 until attrs.length) {
            if (attrs.getLocalName(i) == local || attrs.getQName(i) == "w:$local" || attrs.getQName(i).endsWith(":$local")) {
                return attrs.getValue(i)
            }
        }
        return null
    }

    private fun oneLine(text: String): String = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    private class RelationshipsHandler : DefaultHandler() {
        val targets = mutableMapOf<String, String>()
        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            if (localName != "Relationship" && qName != "Relationship") return
            if (attributes.getValue("TargetMode") == "External") return
            val type = attributes.getValue("Type") ?: return
            val target = attributes.getValue("Target") ?: return
            val kind = type.substringAfterLast('/')
            targets.putIfAbsent(kind, target)
        }
    }

    private data class RawComment(val id: String, val author: String, val text: StringBuilder = StringBuilder())

    private class CommentsHandler : DefaultHandler() {
        val comments = mutableListOf<RawComment>()
        private var collects = false

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            if (!isWordNs(uri)) return
            when (localName) {
                "comment" -> comments.add(
                    RawComment(
                        id = attrValue(attributes, "id").orEmpty(),
                        author = attrValue(attributes, "author").orEmpty()
                    )
                )
                "t" -> collects = true
                "tab", "br", "cr", "p" -> comments.lastOrNull()?.text?.append(' ')
                "noBreakHyphen" -> comments.lastOrNull()?.text?.append('-')
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            if (localName == "t") collects = false
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (collects) comments.lastOrNull()?.text?.append(ch, start, length)
        }
    }

    private class DocumentTextHandler : DefaultHandler() {
        private val sb = StringBuilder()
        private val starts = mutableMapOf<String, Int>()
        private val ends = mutableMapOf<String, Int>()
        private val marks = mutableMapOf<String, Int>()
        private var collects = false
        private var runs = 0
        private var skipping = 0

        private fun isLeftOut(local: String?, uri: String?): Boolean = when (local) {
            "ins", "moveTo" -> isWordNs(uri)
            "Fallback" -> uri?.contains("/markup-compatibility/") == true
            else -> false
        }

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            if (isLeftOut(localName, uri)) skipping++
            if (!isWordNs(uri)) return
            when (localName) {
                "r" -> runs++
                "t", "delText" -> collects = skipping == 0
                "tab", "br", "cr" -> if (runs > 0 && skipping == 0) sb.append(' ')
                "noBreakHyphen" -> if (skipping == 0) sb.append('-')
                "commentRangeStart" -> attrValue(attributes, "id")?.let { starts.putIfAbsent(it, sb.length) }
                "commentRangeEnd" -> attrValue(attributes, "id")?.let { ends.putIfAbsent(it, sb.length) }
                "commentReference" -> attrValue(attributes, "id")?.let { marks.putIfAbsent(it, sb.length) }
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            if (isLeftOut(localName, uri)) skipping = (skipping - 1).coerceAtLeast(0)
            if (!isWordNs(uri)) return
            when (localName) {
                "r" -> runs = (runs - 1).coerceAtLeast(0)
                "t", "delText" -> collects = false
                "p" -> sb.append('\n')
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (collects) sb.append(ch, start, length)
        }

        fun place(rawComments: List<RawComment>): List<Found> {
            val text = sb.toString()
            val found = mutableListOf<Pair<Int, Found>>()
            for (raw in rawComments) {
                val words = oneLine(raw.text.toString())
                if (words.isEmpty()) continue
                val author = oneLine(raw.author)
                val start = starts[raw.id] ?: marks[raw.id]
                if (start == null) {
                    found.add(Int.MAX_VALUE to Found(WordComment(author, words, ""), "", ""))
                    continue
                }
                var from = start
                var to = maxOf(start, ends[raw.id] ?: marks[raw.id] ?: start)
                if (text.substring(from, to).isBlank()) {
                    val (f, t) = wordsAround(text, to)
                    from = f
                    to = t
                }
                val anchor = oneLine(text.substring(from, to))
                val before = text.substring(0, from).takeLast(CONTEXT_LENGTH)
                val after = text.substring(to, text.length).take(CONTEXT_LENGTH)
                found.add(start to Found(WordComment(author, words, anchor), before, after))
            }
            return found.withIndex()
                .sortedWith(compareBy({ it.value.first }, { it.index }))
                .map { it.value.second }
        }

        private fun wordsAround(text: String, point: Int): Pair<Int, Int> {
            val lineStart = text.lastIndexOf('\n', (point - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
            var start = point
            var count = 0
            var inWord = false
            while (start > lineStart) {
                val prev = start - 1
                if (text[prev].isWhitespace()) {
                    if (inWord) count++
                    if (count == WORDS_AT_POINT) break
                    inWord = false
                } else {
                    inWord = true
                }
                start = prev
            }
            if (text.substring(start, point).isNotBlank()) return start to point
            val lineEnd = text.indexOf('\n', point).let { if (it < 0) text.length else it }
            val afterLine = text.substring(point, lineEnd)
            val matches = Regex("""\S+""").findAll(afterLine).take(WORDS_AT_POINT).toList()
            if (matches.isEmpty()) return point to point
            return (point + matches.first().range.first) to (point + matches.last().range.last + 1)
        }
    }
}
