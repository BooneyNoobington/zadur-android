package de.zadur.core.export

import de.zadur.core.git.BookVersions
import de.zadur.core.model.BookLicense
import de.zadur.core.model.BookPage
import de.zadur.core.model.Chapter
import de.zadur.core.model.ExportQuotes
import de.zadur.core.model.Manifest
import de.zadur.core.model.PageKind
import de.zadur.core.model.SceneFile
import de.zadur.core.model.StructureNode
import de.zadur.core.model.TextStats
import de.zadur.core.model.Typography
import de.zadur.core.model.YamlCodec
import org.yaml.snakeyaml.nodes.Node
import java.io.File
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ExportFormat(
    val rawValue: String,
    val label: String,
    val detail: String,
    val fileExtension: String,
    val tagName: String,
    val mimeType: String
) {
    PDF_MANUSCRIPT(
        "pdfManuscript",
        "PDF – Manuskript",
        "A4, Times 12 pt, großer Zeilenabstand, Kopfzeile mit Name, Titel und Seite – zum Ausdrucken und Anmerken.",
        "pdf",
        "pdf-manuskript",
        "application/pdf"
    ),
    PDF_BOOK(
        "pdfBook",
        "PDF – Buch",
        "Buchsatz 13,5 × 21 cm, Blocksatz, Kolumnentitel, Kapitel auf rechten Seiten.",
        "pdf",
        "pdf-buch",
        "application/pdf"
    ),
    EPUB(
        "epub",
        "ePUB",
        "E-Book mit Inhaltsverzeichnis, Cover und deinem Stylesheet.",
        "epub",
        "epub",
        "application/epub+zip"
    ),
    DOCX(
        "docx",
        "Word (.docx)",
        "Für Word und LibreOffice; Kommentare können als Word-Kommentare mit.",
        "docx",
        "docx",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    ),
    MARKDOWN(
        "markdown",
        "Markdown (zusammengeführt)",
        "Alle Szenen in einer Datei, mit Kapitelüberschriften.",
        "md",
        "markdown",
        "text/markdown"
    );

    val supportsWordComments: Boolean get() = this == DOCX
}

data class ExportOptions(
    val format: ExportFormat,
    val quotes: ExportQuotes = ExportQuotes.GUILLEMETS,
    val commentsAsAnnotations: Boolean = false,
    val sceneTitles: Boolean = false
) {
    val keepsComments: Boolean get() = commentsAsAnnotations && format.supportsWordComments
}

data class ExportStamp(
    val commit: String,
    val date: Instant,
    val versionName: String,
    val words: Int
) {
    val shortCommit: String get() = commit.take(7)
    val year: Int get() = date.atZone(ZoneId.systemDefault()).year
    val dateText: String
        get() = DateTimeFormatter.ofPattern("d. MMMM yyyy", Locale.GERMAN)
            .withZone(ZoneId.systemDefault())
            .format(date)

    val line: String
        get() {
            val version = if (versionName == BookVersions.MAIN_VERSION_NAME) "" else " ($versionName)"
            return "Fassung $shortCommit$version vom $dateText"
        }
}

data class BookContent(
    val manifest: Manifest,
    val folder: File,
    val readScene: (String) -> SceneFile?
)

class BookOutline(content: BookContent, options: ExportOptions) {
    data class Scene(val title: String?, val body: String)

    data class Section(
        val role: Role,
        val level: Int = 1,
        val name: String,
        val heading: String?,
        val isInPart: Boolean = false,
        val scenes: List<Scene> = emptyList()
    ) {
        sealed interface Role {
            data object Part : Role
            data object Chapter : Role
            data class Page(val kind: PageKind) : Role
        }
    }

    val sections: List<Section>
    val hasParts: Boolean

    init {
        val manifest = content.manifest
        hasParts = manifest.structure.any { it is StructureNode.PartNode }
        val built = mutableListOf<Section>()

        fun loadScene(id: String, withTitle: Boolean): Pair<String?, Scene>? {
            val file = content.readScene(id) ?: return null
            val body = file.body.trim()
            val title = if (withTitle) file.title else null
            val shown = if (options.keepsComments) body else TextStats.stripComments(body).trim()
            return if (shown.isEmpty() && title == null) null else file.title to Scene(title, body)
        }

        fun loadPage(page: BookPage): Section? {
            val (sceneTitle, scene) = loadScene(page.sceneId, withTitle = false) ?: return null
            val kind = page.pageKind
            val name = sceneTitle ?: kind.title(manifest.language)
            val untitled = !kind.hasHeading || (kind == PageKind.PAGE && sceneTitle == null)
            return Section(
                role = Section.Role.Page(kind),
                level = 1,
                name = name,
                heading = if (untitled) null else name,
                scenes = listOf(scene)
            )
        }

        fun loadChapter(ch: Chapter, inPart: Boolean): Section = Section(
            role = Section.Role.Chapter,
            level = if (hasParts) 2 else 1,
            name = ch.title,
            heading = ch.title,
            isInPart = inPart,
            scenes = ch.sceneIds.mapNotNull { loadScene(it, withTitle = options.sceneTitles)?.second }
        )

        manifest.front.mapNotNullTo(built, ::loadPage)
        for (node in manifest.structure) {
            when (node) {
                is StructureNode.ChapterNode -> built.add(loadChapter(node.chapter, inPart = false))
                is StructureNode.PartNode -> {
                    built.add(Section(Section.Role.Part, level = 1, name = node.part.title, heading = node.part.title))
                    node.part.chapters.mapTo(built) { loadChapter(it, inPart = true) }
                }
            }
        }
        manifest.back.mapNotNullTo(built, ::loadPage)
        sections = built
    }
}

object CombinedMarkdown {
    fun build(content: BookContent, options: ExportOptions, stamp: ExportStamp): String {
        val manifest = content.manifest
        val outline = BookOutline(content, options)
        val blocks = mutableListOf(metadata(manifest, options, stamp))

        fun prose(body: String): String {
            val text = Typography.apply(body, options.quotes)
            return TextStats.stripComments(text)
        }

        for (section in outline.sections) {
            when (val role = section.role) {
                is BookOutline.Section.Role.Page -> {
                    val texts = section.scenes.map { prose(it.body) }
                    if (section.heading != null) {
                        blocks.add("# ${escapeHeading(section.heading)} {.unnumbered}")
                        blocks.addAll(texts)
                    } else {
                        val name = if (role.kind.hasHeading) "untitled" else role.kind.rawValue
                        blocks.add("::: {.zadur-$name title=\"${section.name.replace("\"", "'")}\"}")
                        blocks.addAll(texts)
                        blocks.add(":::")
                    }
                }
                BookOutline.Section.Role.Part -> {
                    blocks.add("# ${escapeHeading(section.name)} {.part}")
                }
                BookOutline.Section.Role.Chapter -> {
                    blocks.add("${"#".repeat(section.level)} ${escapeHeading(section.name)}")
                    section.scenes.forEachIndexed { idx, scene ->
                        if (idx > 0) blocks.add("* * *")
                        if (scene.title != null) {
                            blocks.add("${"#".repeat(section.level + 1)} ${escapeHeading(scene.title)} {.unnumbered .scene-title}")
                        }
                        blocks.add(prose(scene.body))
                    }
                }
            }
        }
        return blocks.joinToString("\n\n") + "\n"
    }

    private fun metadata(manifest: Manifest, options: ExportOptions, stamp: ExportStamp): String {
        fun str(s: String): Node = YamlCodec.scalar(s, quoted = true)
        val nf = NumberFormat.getIntegerInstance(Locale.GERMAN)
        val pairs = mutableListOf<Pair<Node, Node>>(
            YamlCodec.scalar("title") to str(manifest.title),
            YamlCodec.scalar("author") to YamlCodec.sequence(manifest.authors.map(::str)),
            YamlCodec.scalar("lang") to str(manifest.language),
            YamlCodec.scalar("zadur-version") to str(stamp.shortCommit),
            YamlCodec.scalar("zadur-version-line") to str(stamp.line),
            YamlCodec.scalar("zadur-date") to str(stamp.dateText),
            YamlCodec.scalar("zadur-words") to str(nf.format(stamp.words)),
            YamlCodec.scalar("zadur-year") to str((manifest.year ?: stamp.year).toString()),
            YamlCodec.scalar("zadur-rights") to str(markdownLines(manifest.rightsStatement(stamp.year))),
            YamlCodec.scalar("zadur-license") to str(BookLicense.statement(manifest.license, manifest.language))
        )
        if (options.quotes == ExportQuotes.KEEP) {
            pairs.add(YamlCodec.scalar("zadur-keep-quotes") to str("true"))
        }
        return "---\n${YamlCodec.emit(YamlCodec.mapping(pairs))}---"
    }

    private fun markdownLines(text: String): String =
        text.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\\\n")

    private fun escapeHeading(text: String): String =
        text.replace("{", "\\{").replace("#", "\\#")
}
