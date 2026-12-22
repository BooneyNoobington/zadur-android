package de.zadur.core.export

import de.zadur.core.model.PageKind
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Self-contained Word (.docx) writer using Zadur's reference.docx template with native Word comments. */
class WordWriter(private val book: BookDocument) {
    private val links = mutableListOf<String>()
    private val listStarts = mutableListOf<Int?>()
    private val usedComments = LinkedHashSet<Int>()

    private val pageXml =
        "<w:pgSz w:w=\"11906\" w:h=\"16838\" /><w:pgMar w:top=\"1417\" w:right=\"1417\" w:bottom=\"1417\" w:left=\"1417\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\" />"

    fun write(targetFile: File) {
        val templateStream = javaClass.classLoader.getResourceAsStream("templates/reference.docx")
            ?: throw IllegalStateException("Die Vorlage „reference.docx“ fehlt in Zadur.")

        val documentXml = buildDocument()
        val replaced = mapOf(
            "word/document.xml" to documentXml,
            "word/comments.xml" to buildComments(),
            "word/numbering.xml" to buildNumbering(),
            "docProps/core.xml" to buildCoreProps(),
            "docProps/app.xml" to (XmlText.DECLARATION +
                "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\"><Application>Zadur</Application></Properties>")
        )

        val modTime = book.stamp.date.toEpochMilli()
        val seenEntries = HashSet<String>()

        ZipOutputStream(BufferedOutputStream(FileOutputStream(targetFile))).use { zos ->
            ZipInputStream(templateStream).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    val original = zis.readBytes()
                    zis.closeEntry()
                    seenEntries.add(entry.name)

                    val outBytes = when {
                        entry.name in replaced -> replaced[entry.name]!!.toByteArray(Charsets.UTF_8)
                        entry.name == "word/styles.xml" -> updateStyles(original.toString(Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
                        entry.name == "word/_rels/document.xml.rels" -> updateRelations(original.toString(Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
                        else -> original
                    }
                    zos.putNextEntry(ZipEntry(entry.name).apply { time = modTime })
                    zos.write(outBytes)
                    zos.closeEntry()
                }
            }
            // Ensure comments.xml and numbering.xml are present even if template omitted them
            for ((name, xml) in replaced) {
                if (name !in seenEntries) {
                    zos.putNextEntry(ZipEntry(name).apply { time = modTime })
                    zos.write(xml.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
        }
    }

    private fun buildDocument(): String {
        val body = StringBuilder()
        body.append(paragraph("Title", listOf(BookDocument.Inline.TextRun(book.manifest.title))))
        for (author in book.manifest.authors.filter { it.isNotEmpty() }) {
            body.append(paragraph("Author", listOf(BookDocument.Inline.TextRun(author))))
        }
        body.append(paragraph("Date", listOf(BookDocument.Inline.TextRun(book.stamp.line))))
        val rightsInlines = mutableListOf<BookDocument.Inline>()
        book.rights.forEachIndexed { idx, line ->
            if (idx > 0) rightsInlines.add(BookDocument.Inline.LineBreak)
            rightsInlines.add(BookDocument.Inline.TextRun(line))
        }
        body.append(paragraph("Impressum", rightsInlines))
        body.append(paragraph("Impressum", book.license))

        var startsPage = false
        for (section in book.sections) {
            val outline = section.outline
            if (outline.heading != null) {
                body.append(paragraph("Heading${outline.level}", listOf(BookDocument.Inline.TextRun(outline.heading)), onNewPage = startsPage))
                startsPage = false
                body.append(renderBlocks(section.blocks, outline.level + 1))
            } else if (outline.role is BookOutline.Section.Role.Page) {
                val style = when (outline.role.kind) {
                    PageKind.EPIGRAPH -> "Motto"
                    PageKind.DEDICATION -> "Widmung"
                    else -> "Seite"
                }
                body.append(renderBlocks(section.blocks, 2, fixedStyle = style, startOnNewPage = true))
                startsPage = true
            }
        }
        return XmlText.DECLARATION +
            "<w:document $NAMESPACES><w:body>\n$body<w:sectPr><w:footnotePr><w:numRestart w:val=\"eachSect\" /></w:footnotePr>$pageXml</w:sectPr>\n</w:body></w:document>"
    }

    private fun renderBlocks(
        blocks: List<BookDocument.Block>,
        headingLevel: Int,
        fixedStyle: String? = null,
        startOnNewPage: Boolean = false
    ): String {
        val sb = StringBuilder()
        var isFirst = true
        var nextNewPage = startOnNewPage

        fun appendP(style: String, inlines: List<BookDocument.Inline>, extra: String = "") {
            sb.append(paragraph(style, inlines, extra, onNewPage = nextNewPage))
            nextNewPage = false
        }

        fun addBlock(block: BookDocument.Block, quoted: Boolean = false) {
            when (block) {
                is BookDocument.Block.ParagraphBlock -> {
                    val s = if (quoted) "BlockText" else fixedStyle ?: if (isFirst) "FirstParagraph" else "BodyText"
                    appendP(s, block.inlines)
                    isFirst = false
                }
                is BookDocument.Block.QuoteBlock -> {
                    for (inner in block.blocks) addBlock(inner, quoted = true)
                    isFirst = true
                }
                is BookDocument.Block.ListBlock -> {
                    fun addList(start: Int?, items: List<List<BookDocument.Block>>, level: Int) {
                        listStarts.add(start)
                        val numId = listStarts.size
                        for (item in items) {
                            item.forEachIndexed { idx, b ->
                                when (b) {
                                    is BookDocument.Block.ListBlock -> addList(b.startNumber, b.items, minOf(level + 1, 8))
                                    is BookDocument.Block.ParagraphBlock -> {
                                        val extra = if (idx == 0) {
                                            "<w:numPr><w:ilvl w:val=\"$level\" /><w:numId w:val=\"$numId\" /></w:numPr>"
                                        } else {
                                            "<w:ind w:left=\"${720 * (level + 1)}\" w:firstLine=\"0\" />"
                                        }
                                        appendP("Compact", b.inlines, extra)
                                    }
                                    else -> addBlock(b)
                                }
                            }
                        }
                    }
                    addList(block.startNumber, block.items, 0)
                    isFirst = true
                }
                is BookDocument.Block.HeadingBlock -> {
                    appendP("Heading$headingLevel", block.inlines)
                    isFirst = true
                }
                BookDocument.Block.SceneBreak -> {
                    appendP("Szenenwechsel", listOf(BookDocument.Inline.TextRun("#")))
                    isFirst = true
                }
                is BookDocument.Block.CodeBlock -> {
                    val codeInlines = mutableListOf<BookDocument.Inline>()
                    block.text.split('\n').forEachIndexed { idx, line ->
                        if (idx > 0) codeInlines.add(BookDocument.Inline.LineBreak)
                        codeInlines.add(BookDocument.Inline.TextRun(line, BookDocument.Style(code = true)))
                    }
                    appendP("FirstParagraph", codeInlines)
                    isFirst = true
                }
            }
        }
        for (b in blocks) addBlock(b)
        return sb.toString()
    }

    private fun paragraph(style: String, inlines: List<BookDocument.Inline>, extra: String = "", onNewPage: Boolean = false): String =
        "<w:p><w:pPr><w:pStyle w:val=\"$style\" />${if (onNewPage) "<w:pageBreakBefore />" else ""}$extra</w:pPr>${renderRuns(inlines)}</w:p>\n"

    private fun renderRuns(inlines: List<BookDocument.Inline>): String {
        val sb = StringBuilder()
        val open = mutableListOf<Int>()
        fun closeComment(id: Int) {
            if (!open.remove(id)) return
            sb.append("<w:commentRangeEnd w:id=\"$id\" /><w:r><w:rPr><w:rStyle w:val=\"CommentReference\" /></w:rPr><w:commentReference w:id=\"$id\" /></w:r>")
        }
        for (inline in inlines) {
            when (inline) {
                BookDocument.Inline.LineBreak -> sb.append("<w:r><w:br /></w:r>")
                is BookDocument.Inline.CommentStart -> {
                    if (inline.id in book.comments.indices && usedComments.add(inline.id)) {
                        open.add(inline.id)
                        sb.append("<w:commentRangeStart w:id=\"${inline.id}\" />")
                    }
                }
                is BookDocument.Inline.CommentEnd -> closeComment(inline.id)
                is BookDocument.Inline.TextRun -> {
                    val props = buildString {
                        if (inline.link != null) append("<w:rStyle w:val=\"Hyperlink\" />")
                        else if (inline.style.code) append("<w:rStyle w:val=\"VerbatimChar\" />")
                        if (inline.style.bold) append("<w:b /><w:bCs />")
                        if (inline.style.italic) append("<w:i /><w:iCs />")
                        if (inline.style.strike) append("<w:strike />")
                    }
                    val run = "<w:r>${if (props.isEmpty()) "" else "<w:rPr>$props</w:rPr>"}<w:t xml:space=\"preserve\">${XmlText.escape(inline.text)}</w:t></w:r>"
                    if (inline.link != null) {
                        links.add(inline.link)
                        sb.append("<w:hyperlink r:id=\"rIdLink${links.size}\">$run</w:hyperlink>")
                    } else {
                        sb.append(run)
                    }
                }
            }
        }
        for (id in open.toList()) closeComment(id)
        return sb.toString()
    }

    private fun buildComments(): String {
        val date = XmlText.isoDate(book.stamp.date)
        val body = usedComments.sorted().joinToString("") { id ->
            val c = book.comments[id]
            val initials = c.author.split(' ').mapNotNull { it.firstOrNull() }.take(3).joinToString("")
            "<w:comment w:id=\"$id\" w:author=\"${XmlText.escape(c.author)}\" w:date=\"$date\" w:initials=\"${XmlText.escape(initials)}\"><w:p><w:pPr><w:pStyle w:val=\"CommentText\" /></w:pPr><w:r><w:rPr><w:rStyle w:val=\"CommentReference\" /></w:rPr><w:annotationRef /></w:r><w:r><w:t xml:space=\"preserve\">${XmlText.escape(c.text)}</w:t></w:r></w:p></w:comment>\n"
        }
        return "${XmlText.DECLARATION}<w:comments $NAMESPACES>\n$body</w:comments>"
    }

    private fun buildNumbering(): String {
        fun levels(format: String, text: (Int) -> String): String = (0 until 9).joinToString("") { lvl ->
            "<w:lvl w:ilvl=\"$lvl\"><w:start w:val=\"1\" /><w:numFmt w:val=\"$format\" /><w:lvlText w:val=\"${text(lvl)}\" /><w:lvlJc w:val=\"left\" />" +
                "<w:pPr><w:ind w:left=\"${720 * (lvl + 1)}\" w:hanging=\"360\" /></w:pPr></w:lvl>"
        }
        val bullets = "<w:abstractNum w:abstractNumId=\"1\"><w:multiLevelType w:val=\"multilevel\" />${levels("bullet") { if (it % 2 == 0) "•" else "–" }}</w:abstractNum>"
        val numbers = "<w:abstractNum w:abstractNumId=\"2\"><w:multiLevelType w:val=\"multilevel\" />${levels("decimal") { "%${it + 1}." }}</w:abstractNum>"
        val nums = listStarts.mapIndexed { idx, start ->
            if (start == null) {
                "<w:num w:numId=\"${idx + 1}\"><w:abstractNumId w:val=\"1\" /></w:num>"
            } else {
                val ov = (0 until 9).joinToString("") { "<w:lvlOverride w:ilvl=\"$it\"><w:startOverride w:val=\"$start\" /></w:lvlOverride>" }
                "<w:num w:numId=\"${idx + 1}\"><w:abstractNumId w:val=\"2\" />$ov</w:num>"
            }
        }.joinToString("")
        return "${XmlText.DECLARATION}<w:numbering $NAMESPACES>$bullets$numbers$nums</w:numbering>"
    }

    private fun updateStyles(template: String): String {
        val lang = if ('-' in book.manifest.language) book.manifest.language else when (book.manifest.language.lowercase()) {
            "de" -> "de-DE"
            "en" -> "en-US"
            "fr" -> "fr-FR"
            "es" -> "es-ES"
            "it" -> "it-IT"
            else -> book.manifest.language
        }
        var result = template.replace(Regex("""<w:lang w:val="[^"]*""""), "<w:lang w:val=\"${XmlText.escape(lang)}\"")
        fun ensureStyle(id: String, xml: String) {
            if ("w:styleId=\"$id\"" !in result) {
                val idx = result.lastIndexOf("</w:styles>")
                if (idx >= 0) result = result.substring(0, idx) + xml + "\n" + result.substring(idx)
            }
        }
        ensureStyle(
            "CommentText",
            "<w:style w:type=\"paragraph\" w:styleId=\"CommentText\"><w:name w:val=\"annotation text\" /><w:basedOn w:val=\"Normal\" /><w:rPr><w:sz w:val=\"20\" /><w:szCs w:val=\"20\" /></w:rPr></w:style>"
        )
        ensureStyle(
            "CommentReference",
            "<w:style w:type=\"character\" w:styleId=\"CommentReference\"><w:name w:val=\"annotation reference\" /><w:rPr><w:sz w:val=\"16\" /><w:szCs w:val=\"16\" /></w:rPr></w:style>"
        )
        return result
    }

    private fun updateRelations(template: String): String {
        val own = links.mapIndexed { idx, url ->
            "<Relationship Id=\"rIdLink${idx + 1}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink\" Target=\"${XmlText.escape(url)}\" TargetMode=\"External\" />"
        }.joinToString("")
        return template
            .replace(Regex("""<Relationship [^>]*relationships/hyperlink"[^>]*/>"""), "")
            .replace("</Relationships>", "$own</Relationships>")
    }

    private fun buildCoreProps(): String {
        val date = XmlText.isoDate(book.stamp.date)
        return XmlText.DECLARATION +
            "<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:dcterms=\"http://purl.org/dc/terms/\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">" +
            "<dc:title>${XmlText.escape(book.manifest.title)}</dc:title>" +
            "<dc:creator>${XmlText.escape(book.author)}</dc:creator>" +
            "<dc:description>${XmlText.escape(book.stamp.line)}</dc:description>" +
            "<dc:language>${XmlText.escape(book.manifest.language)}</dc:language>" +
            "<dcterms:created xsi:type=\"dcterms:W3CDTF\">$date</dcterms:created>" +
            "<dcterms:modified xsi:type=\"dcterms:W3CDTF\">$date</dcterms:modified>" +
            "</cp:coreProperties>"
    }

    companion object {
        private const val NAMESPACES =
            "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
    }
}
