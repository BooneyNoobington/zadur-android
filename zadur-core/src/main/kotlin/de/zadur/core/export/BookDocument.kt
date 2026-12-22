package de.zadur.core.export

import de.zadur.core.model.BookLicense
import de.zadur.core.model.CriticMarkup
import de.zadur.core.model.Manifest
import de.zadur.core.model.TextStats
import de.zadur.core.model.Typography
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser
import java.time.Instant

/** Parsed representation of a book used by EPUB, Word (.docx), and PDF exporters. */
class BookDocument(content: BookContent, options: ExportOptions, val stamp: ExportStamp) {
    data class Style(
        val italic: Boolean = false,
        val bold: Boolean = false,
        val strike: Boolean = false,
        val code: Boolean = false
    )

    sealed interface Inline {
        data class TextRun(val text: String, val style: Style = Style(), val link: String? = null) : Inline
        data object LineBreak : Inline
        data class CommentStart(val id: Int) : Inline
        data class CommentEnd(val id: Int) : Inline
    }

    sealed interface Block {
        data class ParagraphBlock(val inlines: List<Inline>) : Block
        data class QuoteBlock(val blocks: List<Block>) : Block
        data class ListBlock(val startNumber: Int?, val items: List<List<Block>>) : Block
        data class HeadingBlock(val inlines: List<Inline>) : Block
        data object SceneBreak : Block
        data class CodeBlock(val text: String) : Block
    }

    data class Section(val outline: BookOutline.Section, val blocks: List<Block>)
    data class Comment(val author: String, val text: String)

    val manifest: Manifest = content.manifest
    val hasParts: Boolean
    val sections: List<Section>
    val comments: List<Comment>

    init {
        val outline = BookOutline(content, options)
        hasParts = outline.hasParts
        val fallback = manifest.authors.firstOrNull()?.takeIf { it.isNotBlank() } ?: "Zadur"
        val collectedComments = mutableListOf<Comment>()
        sections = outline.sections.map { sec ->
            val blocks = mutableListOf<Block>()
            sec.scenes.forEachIndexed { index, scene ->
                if (index > 0) blocks.add(Block.SceneBreak)
                if (scene.title != null) blocks.add(Block.HeadingBlock(listOf(Inline.TextRun(scene.title))))
                var text = stripPrivateMarks(Typography.apply(scene.body, options.quotes))
                if (options.keepsComments) {
                    text = markComments(text, fallback, collectedComments)
                }
                blocks.addAll(MarkdownBlockReader.parse(TextStats.stripComments(text)))
            }
            Section(sec, blocks)
        }
        comments = collectedComments
    }

    val author: String get() = manifest.authors.filter { it.isNotEmpty() }.joinToString(", ")
    val isGerman: Boolean get() = BookLicense.isGerman(manifest.language)

    val rights: List<String>
        get() = manifest.rightsStatement(stamp.year).lines().map { it.trim() }.filter { it.isNotEmpty() }

    val license: List<Inline>
        get() {
            val text = BookLicense.statement(manifest.license, manifest.language, link = false)
            val url = BookLicense.known(manifest.license)?.url(manifest.language)
            return if (url != null && text.endsWith(url)) {
                listOf(Inline.TextRun(text.removeSuffix(url)), Inline.TextRun(url, link = url))
            } else {
                listOf(Inline.TextRun(text))
            }
        }

    companion object {
        internal const val START_MARK: Char = '\uE000'
        internal const val END_MARK: Char = '\uE001'
        private val DIGITS = CharArray(10) { (0xE010 + it).toChar() }

        internal fun digitValue(ch: Char): Int? {
            val code = ch.code
            return if (code in 0xE010..0xE019) code - 0xE010 else null
        }

        private fun stripPrivateMarks(text: String): String =
            text.filterNot { it.code in 0xE000..0xE01F }

        private fun markComments(text: String, fallback: String, comments: MutableList<Comment>): String {
            val sb = StringBuilder(text.length)
            var last = 0
            for (note in CriticMarkup.notes(text, "", "")) {
                sb.append(text, last, note.from)
                val id = comments.size
                val encodedNum = id.toString().map { DIGITS[it - '0'] }.joinToString("")
                comments.add(
                    Comment(
                        author = note.author ?: fallback,
                        text = (if (note.kind == de.zadur.core.model.NoteItem.Kind.TODO) "TODO: " else "") + note.text
                    )
                )
                sb.append(START_MARK).append(encodedNum).append(note.highlighted.orEmpty()).append(END_MARK).append(encodedNum)
                last = note.to
            }
            sb.append(text, last, text.length)
            return sb.toString()
        }
    }
}

fun List<BookDocument.Inline>.plainText(): String = joinToString("") {
    when (it) {
        is BookDocument.Inline.TextRun -> it.text
        BookDocument.Inline.LineBreak -> "\n"
        else -> ""
    }
}

fun List<BookDocument.Inline>.hasVisibleText(): Boolean = plainText().isNotBlank()

internal object MarkdownBlockReader {
    private val parser: Parser = Parser.builder()
        .extensions(listOf(StrikethroughExtension.create(), TablesExtension.create()))
        .build()

    private val htmlCommentRegex = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)

    fun parse(markdown: String): List<BookDocument.Block> {
        val cleaned = htmlCommentRegex.replace(markdown, "").replace("[^", "\\[^")
        val doc = parser.parse(cleaned)
        val rawBlocks = childrenOf(doc).flatMap(::convertBlock)
        return settleCommentMarks(rawBlocks)
    }

    private fun childrenOf(node: Node): List<Node> {
        val out = mutableListOf<Node>()
        var child = node.firstChild
        while (child != null) {
            out.add(child)
            child = child.next
        }
        return out
    }

    private fun convertBlock(node: Node): List<BookDocument.Block> = when (node) {
        is Paragraph -> {
            val inlines = collectInlines(node, BookDocument.Style(), null)
            if (inlines.isEmpty()) emptyList() else listOf(BookDocument.Block.ParagraphBlock(inlines))
        }
        is Heading -> {
            val inlines = collectInlines(node, BookDocument.Style(), null)
            if (inlines.hasVisibleText()) listOf(BookDocument.Block.HeadingBlock(inlines)) else emptyList()
        }
        is ThematicBreak -> listOf(BookDocument.Block.SceneBreak)
        is FencedCodeBlock -> listOf(BookDocument.Block.CodeBlock(node.literal.removeSuffix("\n")))
        is IndentedCodeBlock -> listOf(BookDocument.Block.CodeBlock(node.literal.removeSuffix("\n")))
        is BlockQuote -> {
            val inner = childrenOf(node).flatMap(::convertBlock)
            if (inner.isEmpty()) emptyList() else listOf(BookDocument.Block.QuoteBlock(inner))
        }
        is BulletList -> {
            val items = childrenOf(node).filterIsInstance<ListItem>().map { item ->
                childrenOf(item).flatMap(::convertBlock)
            }
            listOf(BookDocument.Block.ListBlock(null, items))
        }
        is OrderedList -> {
            val items = childrenOf(node).filterIsInstance<ListItem>().map { item ->
                childrenOf(item).flatMap(::convertBlock)
            }
            listOf(BookDocument.Block.ListBlock(node.markerStartNumber ?: 1, items))
        }
        is TableBlock -> convertTable(node)
        is HtmlBlock -> emptyList()
        else -> childrenOf(node).flatMap(::convertBlock)
    }

    private fun convertTable(table: TableBlock): List<BookDocument.Block> {
        val rows = mutableListOf<BookDocument.Block>()
        fun walk(n: Node) {
            if (n is TableRow) {
                val cells = childrenOf(n).filterIsInstance<TableCell>()
                    .map { collectInlines(it, BookDocument.Style(), null) }
                    .filter { it.hasVisibleText() }
                if (cells.isNotEmpty()) {
                    val joined = mutableListOf<BookDocument.Inline>()
                    cells.forEachIndexed { idx, cell ->
                        if (idx > 0) joined.add(BookDocument.Inline.TextRun(" | "))
                        joined.addAll(cell)
                    }
                    rows.add(BookDocument.Block.ParagraphBlock(joined))
                }
            } else {
                for (c in childrenOf(n)) walk(c)
            }
        }
        walk(table)
        return rows
    }

    private fun collectInlines(
        parent: Node,
        style: BookDocument.Style,
        link: String?
    ): List<BookDocument.Inline> {
        val out = mutableListOf<BookDocument.Inline>()
        for (child in childrenOf(parent)) {
            when (child) {
                is Text -> out.addAll(splitPrivateMarks(child.literal, style, link))
                is SoftLineBreak -> out.add(BookDocument.Inline.TextRun(" ", style, link))
                is HardLineBreak -> out.add(BookDocument.Inline.LineBreak)
                is Code -> out.addAll(splitPrivateMarks(child.literal, style.copy(code = true), link))
                is Emphasis -> out.addAll(collectInlines(child, style.copy(italic = true), link))
                is StrongEmphasis -> out.addAll(collectInlines(child, style.copy(bold = true), link))
                is Strikethrough -> out.addAll(collectInlines(child, style.copy(strike = true), link))
                is Link -> {
                    val dest = child.destination?.takeIf {
                        it.startsWith("http://", true) || it.startsWith("https://", true) || it.startsWith("mailto:", true)
                    }
                    out.addAll(collectInlines(child, style, dest))
                }
                is Image -> out.addAll(collectInlines(child, style, link))
                is HtmlInline -> Unit
                else -> out.addAll(collectInlines(child, style, link))
            }
        }
        return out
    }

    private fun splitPrivateMarks(
        text: String,
        style: BookDocument.Style,
        link: String?
    ): List<BookDocument.Inline> {
        val out = mutableListOf<BookDocument.Inline>()
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotEmpty()) {
                out.add(BookDocument.Inline.TextRun(buf.toString(), style, link))
                buf.clear()
            }
        }
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == BookDocument.START_MARK || ch == BookDocument.END_MARK) {
                flush()
                i++
                var num = 0
                while (i < text.length) {
                    val d = BookDocument.digitValue(text[i]) ?: break
                    num = num * 10 + d
                    i++
                }
                out.add(if (ch == BookDocument.START_MARK) BookDocument.Inline.CommentStart(num) else BookDocument.Inline.CommentEnd(num))
            } else {
                buf.append(ch)
                i++
            }
        }
        flush()
        return out
    }

    private fun settleCommentMarks(blocks: List<BookDocument.Block>): List<BookDocument.Block> {
        val result = mutableListOf<BookDocument.Block>()
        val waiting = mutableListOf<BookDocument.Inline>()
        for (block in blocks) {
            if (block !is BookDocument.Block.ParagraphBlock) {
                result.add(block)
                continue
            }
            if (block.inlines.hasVisibleText()) {
                result.add(BookDocument.Block.ParagraphBlock(waiting + block.inlines))
                waiting.clear()
            } else {
                waiting.addAll(block.inlines.filter { it is BookDocument.Inline.CommentStart || it is BookDocument.Inline.CommentEnd })
            }
        }
        if (waiting.isNotEmpty()) {
            val lastIdx = result.indexOfLast { it is BookDocument.Block.ParagraphBlock }
            if (lastIdx >= 0) {
                val p = result[lastIdx] as BookDocument.Block.ParagraphBlock
                result[lastIdx] = BookDocument.Block.ParagraphBlock(p.inlines + waiting)
            } else {
                result.add(BookDocument.Block.ParagraphBlock(waiting))
            }
        }
        return result
    }
}

internal object XmlText {
    const val DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"

    fun escape(text: String): String = buildString(text.length + 16) {
        for (ch in text) {
            when {
                ch == '&' -> append("&amp;")
                ch == '<' -> append("&lt;")
                ch == '>' -> append("&gt;")
                ch == '"' -> append("&quot;")
                ch == '\t' || ch == '\n' || ch == '\r' -> append(ch)
                ch.code < 0x20 || ch.code == 0xFFFE || ch.code == 0xFFFF -> Unit
                else -> append(ch)
            }
        }
    }

    fun isoDate(date: Instant): String = date.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()
}
