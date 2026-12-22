package de.zadur.core.export

import de.zadur.core.crypto.sha256
import de.zadur.core.model.BookLicense
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Self-contained EPUB 3 writer matching ZadurKit's EPUBWriter byte structure & classes. */
class EpubWriter(
    private val content: BookContent,
    private val book: BookDocument,
    private val coverInfo: CoverInfo? = null
) {
    data class CoverInfo(val fileName: String, val mimeType: String, val bytes: ByteArray, val width: Int, val height: Int)

    private data class Page(
        val name: String,
        val title: String,
        val inContents: Pair<Int, Boolean>? = null,
        val matter: String,
        val body: String,
        val hasDrawing: Boolean = false
    )

    fun write(targetFile: File) {
        val pages = mutableListOf<Page>()
        if (coverInfo != null) {
            pages.add(coverPage(coverInfo))
        }
        pages.add(titlePage())
        pages.addAll(chapterPages())
        pages.add(colophonPage())

        val modTime = book.stamp.date.toEpochMilli()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(targetFile))).use { zos ->
            // mimetype MUST be first and STORED (uncompressed)
            writeStored(zos, "mimetype", "application/epub+zip".toByteArray(Charsets.US_ASCII), modTime)
            fun addUtf8(path: String, text: String) = writeDeflated(zos, path, text.toByteArray(Charsets.UTF_8), modTime)

            addUtf8(
                "META-INF/container.xml",
                XmlText.DECLARATION + """
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="EPUB/content.opf" media-type="application/oebps-package+xml" />
                  </rootfiles>
                </container>
                """.trimIndent() + "\n"
            )
            addUtf8("EPUB/content.opf", contentOpf(pages))
            addUtf8("EPUB/nav.xhtml", navXhtml(pages))
            addUtf8("EPUB/toc.ncx", tocNcx(pages))
            addUtf8("EPUB/styles/stylesheet1.css", stylesheet())
            for (p in pages) {
                addUtf8("EPUB/text/${p.name}", xhtml(p.title, p.matter, "../styles/stylesheet1.css", p.body))
            }
            if (coverInfo != null) {
                writeStored(zos, "EPUB/media/${coverInfo.fileName}", coverInfo.bytes, modTime)
            }
        }
    }

    private fun writeStored(zos: ZipOutputStream, name: String, bytes: ByteArray, modTime: Long) {
        val crc = CRC32().apply { update(bytes) }.value
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            this.crc = crc
            time = modTime
        }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun writeDeflated(zos: ZipOutputStream, name: String, bytes: ByteArray, modTime: Long) {
        val entry = ZipEntry(name).apply { time = modTime }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun stylesheet(): String {
        val own = book.manifest.epubCss?.let { rel ->
            val f = File(content.folder, rel)
            if (f.isFile) f.readText(Charsets.UTF_8) + "\n" else null
        }.orEmpty()
        val base = javaClass.classLoader.getResourceAsStream("templates/epub.css")?.use {
            it.readBytes().toString(Charsets.UTF_8)
        } ?: "body { font-family: serif; line-height: 1.5; }\n.scene-break { text-align: center; margin: 1.2em 0; }\n"
        return own + base
    }

    private fun coverPage(c: CoverInfo): Page = Page(
        name = "cover.xhtml",
        title = "Cover",
        matter = "frontmatter",
        body = """
        <section epub:type="cover">
        <div id="cover-image">
        <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" version="1.1" width="100%" height="100%" viewBox="0 0 ${c.width} ${c.height}" preserveAspectRatio="xMidYMid" role="img" aria-label="${XmlText.escape(book.manifest.title)}">
        <image width="${c.width}" height="${c.height}" xlink:href="../media/${c.fileName}" />
        </svg>
        </div>
        </section>
        """.trimIndent(),
        hasDrawing = true
    )

    private val rightsLine: String
        get() = (book.rights + BookLicense.statement(book.manifest.license, book.manifest.language, link = false))
            .joinToString(" · ")

    private fun titlePage(): Page {
        val authors = book.manifest.authors.filter { it.isNotEmpty() }
            .joinToString("") { "  <p class=\"author\">${XmlText.escape(it)}</p>\n" }
        return Page(
            name = "title_page.xhtml",
            title = book.manifest.title,
            matter = "frontmatter",
            body = """
            <section epub:type="titlepage" class="titlepage">
              <h1 class="title">${XmlText.escape(book.manifest.title)}</h1>
            $authors  <div class="rights">${XmlText.escape(rightsLine)}</div>
            </section>
            """.trimIndent()
        )
    }

    private fun chapterPages(): List<Page> {
        val storyIndices = book.sections.indices.filter { book.sections[it].outline.role !is BookOutline.Section.Role.Page }
        val firstStory = storyIndices.firstOrNull() ?: 0
        val lastStory = storyIndices.lastOrNull() ?: Int.MAX_VALUE

        return book.sections.mapIndexed { idx, section ->
            val outline = section.outline
            val classes = mutableListOf("level${outline.level}")
            var type: String? = null
            var headingClasses = emptyList<String>()

            when (val role = outline.role) {
                BookOutline.Section.Role.Part -> {
                    classes.add("part")
                    headingClasses = listOf("part")
                    type = "part"
                }
                BookOutline.Section.Role.Chapter -> {
                    type = "chapter"
                }
                is BookOutline.Section.Role.Page -> {
                    headingClasses = if (outline.heading == null) {
                        listOf("zadur-hidden", "zadur-" + if (role.kind.hasHeading) "untitled" else role.kind.rawValue)
                    } else {
                        listOf("zadur-page")
                    }
                    classes.addAll(headingClasses)
                    type = role.kind.epubType
                }
            }
            val hAttr = if (headingClasses.isEmpty()) "" else " class=\"${headingClasses.joinToString(" ")}\""
            val typeAttr = type?.let { " epub:type=\"$it\"" }.orEmpty()
            val body = "<section class=\"${classes.joinToString(" ")}\"$typeAttr>\n" +
                "<h${outline.level}$hAttr>${XmlText.escape(outline.name)}</h${outline.level}>\n" +
                renderBlocks(section.blocks) + "</section>"
            val matter = when {
                idx < firstStory -> "frontmatter"
                idx > lastStory -> "backmatter"
                else -> "bodymatter"
            }
            Page(
                name = "ch%03d.xhtml".format(idx + 1),
                title = outline.name,
                inContents = if (outline.heading == null) null else outline.level to outline.isInPart,
                matter = matter,
                body = body
            )
        }
    }

    private fun colophonPage(): Page {
        val title = "Über diese Ausgabe"
        return Page(
            name = "ch%03d.xhtml".format(book.sections.size + 1),
            title = title,
            inContents = 1 to false,
            matter = "backmatter",
            body = """
            <section class="level1 colophon" epub:type="colophon">
            <h1 class="colophon">$title</h1>
            <p>${book.rights.joinToString("<br />\n") { XmlText.escape(it) }}</p>
            <p>${renderInlines(book.license)}</p>
            <p>${XmlText.escape(book.stamp.line)}. Gesetzt mit Zadur.</p>
            </section>
            """.trimIndent()
        )
    }

    private fun xhtml(title: String, matter: String, css: String, body: String): String {
        val lang = XmlText.escape(book.manifest.language)
        return XmlText.DECLARATION + """
        <!DOCTYPE html>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="$lang" xml:lang="$lang">
        <head>
          <meta charset="utf-8" />
          <meta name="generator" content="Zadur" />
          <title>${XmlText.escape(title)}</title>
          <link rel="stylesheet" type="text/css" href="$css" />
        </head>
        <body epub:type="$matter">
        $body
        </body>
        </html>
        """.trimIndent() + "\n"
    }

    private fun renderBlocks(blocks: List<BookDocument.Block>): String =
        blocks.joinToString("") { renderBlock(it) }

    private fun renderBlock(block: BookDocument.Block): String = when (block) {
        is BookDocument.Block.ParagraphBlock -> "<p>${renderInlines(block.inlines)}</p>\n"
        is BookDocument.Block.QuoteBlock -> "<blockquote>\n${renderBlocks(block.blocks)}</blockquote>\n"
        is BookDocument.Block.HeadingBlock -> "<h3 class=\"scene-title\">${renderInlines(block.inlines)}</h3>\n"
        BookDocument.Block.SceneBreak -> "<p class=\"scene-break\">⁂</p>\n"
        is BookDocument.Block.CodeBlock -> "<pre><code>${XmlText.escape(block.text)}</code></pre>\n"
        is BookDocument.Block.ListBlock -> {
            val tag = if (block.startNumber == null) "ul" else "ol"
            val start = if (block.startNumber != null && block.startNumber != 1) " start=\"${block.startNumber}\"" else ""
            val items = block.items.joinToString("") { item ->
                val first = item.firstOrNull()
                if (first is BookDocument.Block.ParagraphBlock) {
                    val rest = if (item.size > 1) "\n" + renderBlocks(item.drop(1)) else ""
                    "<li>${renderInlines(first.inlines)}$rest</li>\n"
                } else {
                    "<li>${renderBlocks(item)}</li>\n"
                }
            }
            "<$tag$start>\n$items</$tag>\n"
        }
    }

    private fun renderInlines(inlines: List<BookDocument.Inline>): String = inlines.joinToString("") { inline ->
        when (inline) {
            BookDocument.Inline.LineBreak -> "<br />\n"
            is BookDocument.Inline.CommentStart, is BookDocument.Inline.CommentEnd -> ""
            is BookDocument.Inline.TextRun -> {
                var r = XmlText.escape(inline.text)
                if (inline.style.code) r = "<code>$r</code>"
                if (inline.style.strike) r = "<del>$r</del>"
                if (inline.style.italic) r = "<em>$r</em>"
                if (inline.style.bold) r = "<strong>$r</strong>"
                if (inline.link != null) r = "<a href=\"${XmlText.escape(inline.link)}\">$r</a>"
                r
            }
        }
    }

    private val identifier: String
        get() {
            val digest = "${book.stamp.commit}\n${book.manifest.title}".toByteArray(Charsets.UTF_8).sha256().copyOf(16)
            digest[6] = ((digest[6].toInt() and 0x0F) or 0x80).toByte()
            digest[8] = ((digest[8].toInt() and 0x3F) or 0x80).toByte()
            val bb = ByteBuffer.wrap(digest)
            return "urn:uuid:${UUID(bb.long, bb.long).toString().lowercase()}"
        }

    private fun contentOpf(pages: List<Page>): String {
        val m = book.manifest
        val date = XmlText.isoDate(book.stamp.date)
        fun id(p: Page) = p.name.replace('.', '_')
        val creators = m.authors.filter { it.isNotEmpty() }.mapIndexed { i, name ->
            "    <dc:creator id=\"epub-creator-${i + 1}\">${XmlText.escape(name)}</dc:creator>\n" +
                "    <meta refines=\"#epub-creator-${i + 1}\" property=\"role\" scheme=\"marc:relators\">aut</meta>\n"
        }.joinToString("")
        val items = pages.joinToString("") { p ->
            "    <item id=\"${id(p)}\" href=\"text/${p.name}\" media-type=\"application/xhtml+xml\"${if (p.hasDrawing) " properties=\"svg\"" else ""} />\n"
        }
        val spine = pages.flatMap { p ->
            listOf("    <itemref idref=\"${id(p)}\" />\n") +
                if (p.name == "title_page.xhtml") listOf("    <itemref idref=\"nav\" />\n") else emptyList()
        }.joinToString("")
        val coverMeta = if (coverInfo != null) "    <meta name=\"cover\" content=\"cover-image\" />\n" else ""
        val coverItem = coverInfo?.let {
            "    <item id=\"cover-image\" href=\"media/${it.fileName}\" media-type=\"${it.mimeType}\" properties=\"cover-image\" />\n"
        }.orEmpty()
        return XmlText.DECLARATION + """
        <package version="3.0" xmlns="http://www.idpf.org/2007/opf" xml:lang="${XmlText.escape(m.language)}" unique-identifier="epub-id-1">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:identifier id="epub-id-1">$identifier</dc:identifier>
            <dc:title id="epub-title-1">${XmlText.escape(m.title)}</dc:title>
            <dc:date id="epub-date">$date</dc:date>
            <dc:language>${XmlText.escape(m.language)}</dc:language>
        $creators    <dc:description>${XmlText.escape(book.stamp.line)}</dc:description>
            <dc:rights>${XmlText.escape(rightsLine)}</dc:rights>
            <meta property="dcterms:modified">$date</meta>
            <meta property="schema:accessMode">textual</meta>
            <meta property="schema:accessModeSufficient">textual</meta>
            <meta property="schema:accessibilityFeature">readingOrder</meta>
            <meta property="schema:accessibilityFeature">structuralNavigation</meta>
            <meta property="schema:accessibilityFeature">tableOfContents</meta>
            <meta property="schema:accessibilityHazard">none</meta>
        $coverMeta  </metadata>
          <manifest>
            <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml" />
            <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav" />
            <item id="stylesheet1" href="styles/stylesheet1.css" media-type="text/css" />
        $coverItem$items  </manifest>
          <spine toc="ncx">
        $spine  </spine>
        </package>
        """.trimIndent() + "\n"
    }

    private fun tocTree(pages: List<Page>): List<Pair<Page, MutableList<Page>>> {
        val result = mutableListOf<Pair<Page, MutableList<Page>>>()
        for (p in pages) {
            val place = p.inContents ?: continue
            if (place.second && result.isNotEmpty()) result.last().second.add(p) else result.add(p to mutableListOf())
        }
        return result
    }

    private fun navXhtml(pages: List<Page>): String {
        val name = if (book.isGerman) "Inhalt" else "Contents"
        fun link(p: Page) = "<a href=\"text/${p.name}\">${XmlText.escape(p.title)}</a>"
        val entries = tocTree(pages).joinToString("") { (parent, inner) ->
            val sub = inner.joinToString("") { "<li>${link(it)}</li>\n" }
            "<li>${link(parent)}${if (sub.isEmpty()) "" else "\n<ol class=\"toc\">\n$sub</ol>\n"}</li>\n"
        }
        val start = pages.firstOrNull { it.matter == "bodymatter" }
            ?.let { "<li><a href=\"text/${it.name}\" epub:type=\"bodymatter\">${XmlText.escape(it.title)}</a></li>\n" }.orEmpty()
        val cover = pages.firstOrNull { it.hasDrawing }
            ?.let { "<li><a href=\"text/${it.name}\" epub:type=\"cover\">Cover</a></li>\n" }.orEmpty()
        return xhtml(
            name,
            "frontmatter",
            "styles/stylesheet1.css",
            """
            <nav epub:type="toc" role="doc-toc" id="toc">
            <h1 id="toc-title">$name</h1>
            <ol class="toc">
            $entries</ol>
            </nav>
            <nav epub:type="landmarks" id="landmarks" hidden="hidden">
            <ol>
            $cover<li><a href="text/title_page.xhtml" epub:type="titlepage">${XmlText.escape(book.manifest.title)}</a></li>
            <li><a href="#toc" epub:type="toc">$name</a></li>
            $start</ol>
            </nav>
            """.trimIndent()
        )
    }

    private fun tocNcx(pages: List<Page>): String {
        var count = 0
        fun point(p: Page, inner: String = "") =
            "<navPoint id=\"navPoint-$count\">\n<navLabel><text>${XmlText.escape(p.title)}</text></navLabel>\n<content src=\"text/${p.name}\" />\n$inner</navPoint>\n"
        val tree = tocTree(pages)
        val sb = StringBuilder()
        for ((parent, children) in tree) {
            val inner = StringBuilder()
            for (c in children) {
                count++
                inner.append(point(c))
            }
            count++
            sb.append(point(parent, inner.toString()))
        }
        val depth = if (tree.any { it.second.isNotEmpty() }) 2 else 1
        return XmlText.DECLARATION + """
        <ncx version="2005-1" xmlns="http://www.daisy.org/z3986/2005/ncx/">
        <head>
        <meta name="dtb:uid" content="$identifier" />
        <meta name="dtb:depth" content="$depth" />
        <meta name="dtb:totalPageCount" content="0" />
        <meta name="dtb:maxPageNumber" content="0" />
        </head>
        <docTitle><text>${XmlText.escape(book.manifest.title)}</text></docTitle>
        <navMap>
        $sb</navMap>
        </ncx>
        """.trimIndent() + "\n"
    }
}
