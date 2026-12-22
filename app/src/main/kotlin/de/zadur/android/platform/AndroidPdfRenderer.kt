package de.zadur.android.platform

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import de.zadur.core.export.BookDocument
import de.zadur.core.export.BookOutline
import de.zadur.core.export.PdfBookRenderer
import de.zadur.core.export.PrintDesign
import de.zadur.core.model.PageKind
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/** Native Android PdfDocument typesetter matching Zadur's book (13.5x21 cm) & manuscript (A4) layouts. */
class AndroidPdfRenderer : PdfBookRenderer {

    override fun renderPdf(document: BookDocument, design: PrintDesign, coverFile: File?, targetFile: File) {
        val pdf = PdfDocument()
        val pageW = design.pageWidthPt.roundToInt()
        val pageH = design.pageHeightPt.roundToInt()
        var pageNumber = 0
        var currentPage: PdfDocument.Page? = null
        var cursorY = 0f
        var currentHeader: String? = null
        var showPageNumber = false

        fun finishCurrentPage() {
            val p = currentPage ?: return
            if (showPageNumber) {
                val canvas = p.canvas
                val numPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.SERIF
                    textSize = if (design.isBook) 9f else 10.5f
                    color = Color.rgb(90, 86, 80)
                    textAlign = Paint.Align.CENTER
                }
                if (design.isBook) {
                    canvas.drawText(pageNumber.toString(), pageW / 2f, pageH - design.bottomMarginPt * 0.45f, numPaint)
                    currentHeader?.let { head ->
                        numPaint.textSize = 8.5f
                        canvas.drawText(head, pageW / 2f, design.topMarginPt * 0.6f, numPaint)
                    }
                } else {
                    val left = design.innerMarginPt
                    val right = pageW - design.outerMarginPt
                    val headerText = listOfNotNull(
                        document.author.takeIf { it.isNotBlank() },
                        document.manifest.title
                    ).joinToString(" / ")
                    numPaint.textAlign = Paint.Align.LEFT
                    canvas.drawText(headerText, left, design.topMarginPt * 0.55f, numPaint)
                    numPaint.textAlign = Paint.Align.RIGHT
                    canvas.drawText(pageNumber.toString(), right, design.topMarginPt * 0.55f, numPaint)
                }
            }
            pdf.finishPage(p)
            currentPage = null
        }

        fun leftMargin(pageNo: Int): Float =
            if (!design.isBook || pageNo % 2 == 1) design.innerMarginPt else design.outerMarginPt

        fun startPage(header: String? = null, numbered: Boolean = true): PdfDocument.Page {
            finishCurrentPage()
            pageNumber++
            val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, pageNumber).create()
            val page = pdf.startPage(pageInfo)
            currentPage = page
            currentHeader = header
            showPageNumber = numbered
            cursorY = design.topMarginPt
            return page
        }

        fun ensureRightHandPage(header: String?, numbered: Boolean) {
            if (design.isBook && pageNumber % 2 == 1) {
                // Insert blank verso page so next page is odd (recto)
                startPage(header = null, numbered = false)
            }
            startPage(header = header, numbered = numbered)
        }

        // 1. Optional cover page (Book PDF only)
        if (design.isBook && coverFile != null && coverFile.isFile) {
            val bmp = BitmapFactory.decodeFile(coverFile.absolutePath)
            if (bmp != null) {
                val p = startPage(header = null, numbered = false)
                val dest = Rect(0, 0, pageW, pageH)
                p.canvas.drawBitmap(bmp, null, dest, Paint(Paint.FILTER_BITMAP_FLAG))
                bmp.recycle()
            }
        }

        // 2. Title page
        run {
            val p = startPage(header = null, numbered = false)
            val canvas = p.canvas
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                textSize = if (design.isBook) 20f else 18f
                color = Color.rgb(30, 27, 24)
            }
            val titleLayout = buildLayout(document.manifest.title, titlePaint, design.contentWidthPt.roundToInt(), Layout.Alignment.ALIGN_CENTER, 1.25f)
            canvas.save()
            canvas.translate(leftMargin(pageNumber), pageH * 0.28f)
            titleLayout.draw(canvas)
            canvas.restore()

            if (document.author.isNotBlank()) {
                val authorPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                    textSize = if (design.isBook) 12.5f else 13f
                    color = Color.rgb(80, 75, 68)
                }
                val authorLayout = buildLayout(document.author, authorPaint, design.contentWidthPt.roundToInt(), Layout.Alignment.ALIGN_CENTER, 1.3f)
                canvas.save()
                canvas.translate(leftMargin(pageNumber), pageH * 0.28f + titleLayout.height + 24f)
                authorLayout.draw(canvas)
                canvas.restore()
            }

            // Stamp & word count at bottom of title page
            val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.SERIF
                textSize = 9.5f
                color = Color.rgb(110, 104, 96)
            }
            val metaText = if (design.isBook) {
                (document.rights + listOf(document.stamp.line)).joinToString("\n")
            } else {
                "${document.stamp.words} Wörter\n${document.stamp.line}\n${document.rights.joinToString(" · ")}"
            }
            val metaLayout = buildLayout(metaText, metaPaint, design.contentWidthPt.roundToInt(), Layout.Alignment.ALIGN_CENTER, 1.35f)
            canvas.save()
            canvas.translate(leftMargin(pageNumber), pageH - design.bottomMarginPt - metaLayout.height)
            metaLayout.draw(canvas)
            canvas.restore()
        }

        // 3. Body sections
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.SERIF
            textSize = design.fontSizePt
            color = Color.rgb(28, 25, 22)
        }
        val quotePaint = TextPaint(bodyPaint).apply {
            textSize = design.quoteSizePt
            typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        }
        val sceneTitlePaint = TextPaint(bodyPaint).apply {
            textSize = design.sceneTitleSizePt
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            color = Color.rgb(75, 70, 64)
        }

        fun drawSpanned(
            text: CharSequence,
            paint: TextPaint,
            widthPt: Float,
            xOffsetPt: Float,
            alignment: Layout.Alignment,
            lineMult: Float,
            header: String?,
            spaceBefore: Float = 0f,
            spaceAfter: Float = 0f,
            justify: Boolean = false
        ) {
            cursorY += spaceBefore
            val layout = buildLayout(text, paint, widthPt.roundToInt().coerceAtLeast(60), alignment, lineMult, justify)
            var lineIdx = 0
            while (lineIdx < layout.lineCount) {
                val lineTop = layout.getLineTop(lineIdx)
                val lineBottom = layout.getLineBottom(lineIdx)
                val lineH = (lineBottom - lineTop).toFloat()
                if (cursorY + lineH > design.contentBottomPt) {
                    startPage(header = header, numbered = true)
                }
                val page = currentPage ?: startPage(header = header, numbered = true)
                val x = leftMargin(pageNumber) + xOffsetPt
                page.canvas.save()
                page.canvas.clipRect(x - 2f, cursorY, x + widthPt + 2f, cursorY + lineH)
                page.canvas.translate(x, cursorY - lineTop)
                layout.draw(page.canvas)
                page.canvas.restore()
                cursorY += lineH
                lineIdx++
            }
            cursorY += spaceAfter
        }

        for (section in document.sections) {
            val outline = section.outline
            val header = if (design.isBook) outline.name else null

            when (val role = outline.role) {
                BookOutline.Section.Role.Part -> {
                    ensureRightHandPage(header = null, numbered = false)
                    val pPaint = TextPaint(bodyPaint).apply {
                        textSize = design.h1SizePt + 3f
                        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                    }
                    cursorY = pageH * 0.36f
                    drawSpanned(outline.name, pPaint, design.contentWidthPt, 0f, Layout.Alignment.ALIGN_CENTER, 1.3f, null)
                }
                is BookOutline.Section.Role.Page -> {
                    val pageHeading = outline.heading
                    if (pageHeading == null) {
                        ensureRightHandPage(header = null, numbered = false)
                        cursorY = pageH * 0.32f
                        val align = if (role.kind == PageKind.EPIGRAPH) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_CENTER
                        val pPaint = TextPaint(bodyPaint).apply {
                            typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                        }
                        for (block in section.blocks) {
                            renderBlock(block, pPaint, quotePaint, sceneTitlePaint, design, header = null, isFirst = true, fixedAlign = align, draw = ::drawSpanned)
                        }
                    } else {
                        ensureRightHandPage(header = header, numbered = true)
                        cursorY = design.topMarginPt + design.headingDropPt * 0.5f
                        val hPaint = TextPaint(bodyPaint).apply {
                            textSize = design.h1SizePt
                            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                        }
                        drawSpanned(pageHeading, hPaint, design.contentWidthPt, 0f, Layout.Alignment.ALIGN_NORMAL, 1.25f, header, spaceAfter = 20f)
                        var isFirst = true
                        for (block in section.blocks) {
                            isFirst = renderBlock(block, bodyPaint, quotePaint, sceneTitlePaint, design, header, isFirst, null, ::drawSpanned)
                        }
                    }
                }
                BookOutline.Section.Role.Chapter -> {
                    if (design.isBook) ensureRightHandPage(header = header, numbered = true)
                    else startPage(header = header, numbered = true)
                    cursorY = design.topMarginPt + design.headingDropPt * 0.6f
                    val hPaint = TextPaint(bodyPaint).apply {
                        textSize = if (outline.level == 1) design.h1SizePt else design.h2SizePt
                        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                    }
                    drawSpanned(outline.name, hPaint, design.contentWidthPt, 0f, Layout.Alignment.ALIGN_NORMAL, 1.25f, header, spaceAfter = 24f)
                    var isFirst = true
                    for (block in section.blocks) {
                        isFirst = renderBlock(block, bodyPaint, quotePaint, sceneTitlePaint, design, header, isFirst, null, ::drawSpanned)
                    }
                }
            }
        }

        finishCurrentPage()
        try {
            FileOutputStream(targetFile).use { pdf.writeTo(it) }
        } finally {
            pdf.close()
        }
    }

    private fun renderBlock(
        block: BookDocument.Block,
        bodyPaint: TextPaint,
        quotePaint: TextPaint,
        sceneTitlePaint: TextPaint,
        design: PrintDesign,
        header: String?,
        isFirst: Boolean,
        fixedAlign: Layout.Alignment?,
        draw: (CharSequence, TextPaint, Float, Float, Layout.Alignment, Float, String?, Float, Float, Boolean) -> Unit
    ): Boolean {
        val align = fixedAlign ?: Layout.Alignment.ALIGN_NORMAL
        return when (block) {
            is BookDocument.Block.ParagraphBlock -> {
                val spanned = inlinesToSpanned(block.inlines, indent = if (!isFirst && fixedAlign == null) "\u2003" else "")
                draw(spanned, bodyPaint, design.contentWidthPt, 0f, align, design.lineHeightFactor, header, 0f, if (design.isBook) 2f else 6f, design.isBook && fixedAlign == null)
                false
            }
            is BookDocument.Block.QuoteBlock -> {
                for (inner in block.blocks) {
                    if (inner is BookDocument.Block.ParagraphBlock) {
                        draw(
                            inlinesToSpanned(inner.inlines),
                            quotePaint,
                            design.contentWidthPt - design.quoteInsetPt * 2f,
                            design.quoteInsetPt,
                            Layout.Alignment.ALIGN_NORMAL,
                            design.lineHeightFactor * 0.95f,
                            header,
                            4f,
                            6f,
                            false
                        )
                    }
                }
                true
            }
            is BookDocument.Block.HeadingBlock -> {
                draw(inlinesToSpanned(block.inlines), sceneTitlePaint, design.contentWidthPt, 0f, Layout.Alignment.ALIGN_NORMAL, 1.3f, header, 14f, 8f, false)
                true
            }
            BookDocument.Block.SceneBreak -> {
                draw(design.sceneBreak, bodyPaint, design.contentWidthPt, 0f, Layout.Alignment.ALIGN_CENTER, 1.3f, header, 10f, 10f, false)
                true
            }
            is BookDocument.Block.CodeBlock -> {
                val codePaint = TextPaint(bodyPaint).apply {
                    typeface = Typeface.MONOSPACE
                    textSize = design.fontSizePt * 0.85f
                }
                draw(block.text, codePaint, design.contentWidthPt - 16f, 8f, Layout.Alignment.ALIGN_NORMAL, 1.3f, header, 6f, 8f, false)
                true
            }
            is BookDocument.Block.ListBlock -> {
                val startNum = block.startNumber
                block.items.forEachIndexed { idx, item ->
                    val prefix = if (startNum != null) "${startNum + idx}. " else "• "
                    val text = item.filterIsInstance<BookDocument.Block.ParagraphBlock>().firstOrNull()?.inlines
                        ?.let { inlinesToSpanned(it, prefix) } ?: prefix
                    draw(text, bodyPaint, design.contentWidthPt - 14f, 14f, Layout.Alignment.ALIGN_NORMAL, design.lineHeightFactor, header, 0f, 3f, false)
                }
                true
            }
        }
    }

    private fun inlinesToSpanned(inlines: List<BookDocument.Inline>, indent: String = ""): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        if (indent.isNotEmpty()) sb.append(indent)
        for (inline in inlines) {
            when (inline) {
                BookDocument.Inline.LineBreak -> sb.append('\n')
                is BookDocument.Inline.CommentStart, is BookDocument.Inline.CommentEnd -> Unit
                is BookDocument.Inline.TextRun -> {
                    val start = sb.length
                    sb.append(inline.text)
                    val end = sb.length
                    if (end > start) {
                        val styleFlag = when {
                            inline.style.bold && inline.style.italic -> Typeface.BOLD_ITALIC
                            inline.style.bold -> Typeface.BOLD
                            inline.style.italic -> Typeface.ITALIC
                            else -> Typeface.NORMAL
                        }
                        if (styleFlag != Typeface.NORMAL) {
                            sb.setSpan(StyleSpan(styleFlag), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        if (inline.style.strike) {
                            sb.setSpan(StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        if (inline.style.code) {
                            sb.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                }
            }
        }
        return sb
    }

    private fun buildLayout(
        text: CharSequence,
        paint: TextPaint,
        widthPx: Int,
        alignment: Layout.Alignment,
        lineMult: Float,
        justify: Boolean = false
    ): StaticLayout {
        val builder = StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
            .setAlignment(alignment)
            .setLineSpacing(0f, lineMult)
            .setIncludePad(false)
        if (justify && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
        }
        return builder.build()
    }
}
