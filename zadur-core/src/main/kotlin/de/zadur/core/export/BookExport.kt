package de.zadur.core.export

import java.io.File

/** Print geometry matching Zadur's book.typ (13.5 x 21 cm) & manuscript.typ (A4) specifications. */
data class PrintDesign(
    val isBook: Boolean,
    val pageWidthPt: Float,
    val pageHeightPt: Float,
    val innerMarginPt: Float,
    val outerMarginPt: Float,
    val topMarginPt: Float,
    val bottomMarginPt: Float,
    val fontSizePt: Float,
    val lineHeightFactor: Float,
    val indentPt: Float,
    val quoteSizePt: Float,
    val quoteInsetPt: Float,
    val sceneBreak: String,
    val headingDropPt: Float,
    val h1SizePt: Float,
    val h2SizePt: Float,
    val sceneTitleSizePt: Float
) {
    val contentWidthPt: Float get() = pageWidthPt - innerMarginPt - outerMarginPt
    val contentBottomPt: Float get() = pageHeightPt - bottomMarginPt

    companion object {
        private const val MM = 72f / 25.4f

        val BOOK = PrintDesign(
            isBook = true,
            pageWidthPt = 135f * MM,
            pageHeightPt = 210f * MM,
            innerMarginPt = 20f * MM,
            outerMarginPt = 16f * MM,
            topMarginPt = 21f * MM,
            bottomMarginPt = 23f * MM,
            fontSizePt = 10.5f,
            lineHeightFactor = 1.42f,
            indentPt = 1.1f * 10.5f,
            quoteSizePt = 9.5f,
            quoteInsetPt = 1.2f * 10.5f,
            sceneBreak = "⁂",
            headingDropPt = 0.24f * (210f - 21f - 23f) * MM,
            h1SizePt = 15f,
            h2SizePt = 14f,
            sceneTitleSizePt = 9.5f
        )

        val MANUSCRIPT = PrintDesign(
            isBook = false,
            pageWidthPt = 210f * MM,
            pageHeightPt = 297f * MM,
            innerMarginPt = 25f * MM,
            outerMarginPt = 25f * MM,
            topMarginPt = 30f * MM,
            bottomMarginPt = 26f * MM,
            fontSizePt = 12f,
            lineHeightFactor = 1.85f,
            indentPt = 12.5f * MM,
            quoteSizePt = 12f,
            quoteInsetPt = 12.5f * MM,
            sceneBreak = "#",
            headingDropPt = 50f * MM,
            h1SizePt = 14f,
            h2SizePt = 13f,
            sceneTitleSizePt = 11f
        )
    }
}

/** Platform PDF renderer plugged in by Android (`PdfDocument`) or JVM fallback. */
fun interface PdfBookRenderer {
    fun renderPdf(document: BookDocument, design: PrintDesign, coverFile: File?, targetFile: File)
}

/** Coordinates all 5 self-contained mobile exports: PDF Manuscript, PDF Book, EPUB, Word, Markdown. */
object BookExport {
    val formats: List<ExportFormat> = ExportFormat.entries

    fun write(
        content: BookContent,
        options: ExportOptions,
        stamp: ExportStamp,
        targetFile: File,
        coverForEpub: EpubWriter.CoverInfo? = null,
        pdfRenderer: PdfBookRenderer? = null
    ) {
        if (targetFile.exists()) targetFile.delete()
        targetFile.parentFile?.mkdirs()
        try {
            when (options.format) {
                ExportFormat.MARKDOWN -> {
                    targetFile.writeText(CombinedMarkdown.build(content, options, stamp), Charsets.UTF_8)
                }
                ExportFormat.EPUB -> {
                    EpubWriter(content, BookDocument(content, options, stamp), coverForEpub).write(targetFile)
                }
                ExportFormat.DOCX -> {
                    WordWriter(BookDocument(content, options, stamp)).write(targetFile)
                }
                ExportFormat.PDF_BOOK, ExportFormat.PDF_MANUSCRIPT -> {
                    val renderer = pdfRenderer
                        ?: throw IllegalStateException("PDF-Renderer ist auf dieser Plattform nicht konfiguriert.")
                    val coverFile = if (options.format == ExportFormat.PDF_BOOK) {
                        content.manifest.cover?.let { File(content.folder, it) }?.takeIf { it.isFile }
                    } else null
                    val design = if (options.format == ExportFormat.PDF_BOOK) PrintDesign.BOOK else PrintDesign.MANUSCRIPT
                    renderer.renderPdf(BookDocument(content, options, stamp), design, coverFile, targetFile)
                }
            }
        } catch (e: Exception) {
            targetFile.delete()
            throw e
        }
    }
}
