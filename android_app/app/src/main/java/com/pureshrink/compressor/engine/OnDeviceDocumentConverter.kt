package com.pureshrink.compressor.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.pureshrink.compressor.model.CompressionResult
import com.pureshrink.compressor.util.FileHelper
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.min

class OnDeviceDocumentConverter(private val context: Context) {

    suspend fun pdfToWord(
        inputUri: Uri,
        originalName: String,
        originalSizeHint: Long,
        onProgress: (Float, String) -> Unit
    ): CompressionResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val outDir = FileHelper.getOutputDir(context)
        val tempPdf = File(outDir, "p2w_${System.currentTimeMillis()}.pdf")
        val outName = FileHelper.buildCompressedName(originalName, "docx").replace("_compressed.docx", ".docx")
        val outFile = File(outDir, outName)

        onProgress(0.08f, "جاري قراءة ملف PDF...")
        FileHelper.copyUriToTempFile(context, inputUri, tempPdf)
        val origSize = if (tempPdf.length() > 0) tempPdf.length() else originalSizeHint

        try {
            val pagesText = mutableListOf<String>()
            val imagePages = mutableMapOf<Int, ByteArray>()

            PDDocument.load(tempPdf).use { doc ->
                val stripper = PDFTextStripper()
                val total = max(doc.numberOfPages, 1)
                for (p in 1..doc.numberOfPages) {
                    stripper.startPage = p
                    stripper.endPage = p
                    val txt = stripper.getText(doc).trim()
                    pagesText.add(txt)
                    onProgress(0.10f + (p.toFloat() / total.toFloat()) * 0.45f, "استخراج الصفحة $p من $total...")
                }
            }

            // Render image-only pages if any
            if (pagesText.any { it.isBlank() }) {
                ParcelFileDescriptor.open(tempPdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        for (idx in pagesText.indices) {
                            if (pagesText[idx].isBlank() && idx < renderer.pageCount) {
                                renderer.openPage(idx).use { page ->
                                    val targetW = 1240
                                    val targetH = max((page.height.toFloat() / page.width.toFloat() * targetW).toInt(), 1)
                                    val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                                    bmp.eraseColor(Color.WHITE)
                                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    val bos = ByteArrayOutputStream()
                                    bmp.compress(Bitmap.CompressFormat.PNG, 90, bos)
                                    bmp.recycle()
                                    imagePages[idx] = bos.toByteArray()
                                }
                            }
                        }
                    }
                }
            }

            onProgress(0.75f, "إنشاء ملف Word (.docx)...")
            writeDocxArchive(outFile, pagesText, imagePages)
            onProgress(1.0f, "تم التحويل إلى Word!")

            CompressionResult(
                outputFile = outFile,
                outputFileName = outName,
                mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                originalSizeBytes = origSize,
                compressedSizeBytes = outFile.length(),
                savedPercent = 0.0,
                alreadyOptimized = false,
                engineUsed = "android-pdfbox-docx",
                durationMs = System.currentTimeMillis() - startMs,
                isCompressionResult = false
            )
        } finally {
            tempPdf.delete()
        }
    }

    suspend fun wordToPdf(
        inputUri: Uri,
        originalName: String,
        originalSizeHint: Long,
        onProgress: (Float, String) -> Unit
    ): CompressionResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val outDir = FileHelper.getOutputDir(context)
        val tempDocx = File(outDir, "w2p_${System.currentTimeMillis()}.docx")
        val outName = FileHelper.buildCompressedName(originalName, "pdf").replace("_compressed.pdf", ".pdf")
        val outFile = File(outDir, outName)

        onProgress(0.10f, "جاري قراءة مستند Word...")
        FileHelper.copyUriToTempFile(context, inputUri, tempDocx)
        val origSize = if (tempDocx.length() > 0) tempDocx.length() else originalSizeHint

        try {
            var documentXml = ""
            val mediaImages = mutableListOf<ByteArray>()
            ZipInputStream(tempDocx.inputStream()).use { zis ->
                var entry: ZipEntry?
                while (zis.nextEntry.also { entry = it } != null) {
                    val name = entry!!.name
                    when {
                        name == "word/document.xml" -> documentXml = zis.readBytes().toString(Charsets.UTF_8)
                        name.startsWith("word/media/") && !entry!!.isDirectory -> mediaImages.add(zis.readBytes())
                    }
                }
            }
            require(documentXml.isNotBlank()) { "الملف ليس مستند DOCX صالحاً" }

            onProgress(0.45f, "تنسيق النصوص وإنشاء صفحات PDF...")
            val paragraphs = extractParagraphsFromXml(documentXml, paragraphTag = "p", textTag = "t")
            renderTextAndImagesToPdf(paragraphs, mediaImages, outFile)
            onProgress(1.0f, "تم التحويل إلى PDF!")

            CompressionResult(
                outputFile = outFile,
                outputFileName = outName,
                mimeType = "application/pdf",
                originalSizeBytes = origSize,
                compressedSizeBytes = outFile.length(),
                savedPercent = 0.0,
                alreadyOptimized = false,
                engineUsed = "android-docx-pdfdocument",
                durationMs = System.currentTimeMillis() - startMs,
                isCompressionResult = false
            )
        } finally {
            tempDocx.delete()
        }
    }

    suspend fun pptxToPdf(
        inputUri: Uri,
        originalName: String,
        originalSizeHint: Long,
        onProgress: (Float, String) -> Unit
    ): CompressionResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val outDir = FileHelper.getOutputDir(context)
        val tempPptx = File(outDir, "ppt2p_${System.currentTimeMillis()}.pptx")
        val outName = FileHelper.buildCompressedName(originalName, "pdf").replace("_compressed.pdf", ".pdf")
        val outFile = File(outDir, outName)

        onProgress(0.10f, "جاري قراءة شرائح PowerPoint...")
        FileHelper.copyUriToTempFile(context, inputUri, tempPptx)
        val origSize = if (tempPptx.length() > 0) tempPptx.length() else originalSizeHint

        try {
            val slidesMap = sortedMapOf<Int, String>()
            val mediaMap = mutableMapOf<String, ByteArray>()
            val slideRels = mutableMapOf<Int, List<String>>()

            ZipInputStream(tempPptx.inputStream()).use { zis ->
                var entry: ZipEntry?
                while (zis.nextEntry.also { entry = it } != null) {
                    val name = entry!!.name
                    val slideMatch = Regex("""^ppt/slides/slide(\d+)\.xml$""").matchEntire(name)
                    val relMatch = Regex("""^ppt/slides/_rels/slide(\d+)\.xml\.rels$""").matchEntire(name)
                    when {
                        slideMatch != null -> {
                            val idx = slideMatch.groupValues[1].toInt()
                            slidesMap[idx] = zis.readBytes().toString(Charsets.UTF_8)
                        }
                        relMatch != null -> {
                            val idx = relMatch.groupValues[1].toInt()
                            val xml = zis.readBytes().toString(Charsets.UTF_8)
                            val imgs = Regex("""Target="\.\./media/([^"]+)"""")
                                .findAll(xml)
                                .map { it.groupValues[1] }
                                .toList()
                            slideRels[idx] = imgs
                        }
                        name.startsWith("ppt/media/") && !entry!!.isDirectory -> {
                            mediaMap[name.removePrefix("ppt/media/")] = zis.readBytes()
                        }
                    }
                }
            }
            require(slidesMap.isNotEmpty()) { "لم يتم العثور على شرائح داخل ملف PowerPoint" }

            val pdfDoc = PdfDocument()
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F172A")
                textSize = 22f
                isFakeBoldText = true
            }
            val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1E293B")
                textSize = 15f
            }
            val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

            try {
                val entries = slidesMap.entries.toList()
                for ((pageNum, entryItem) in entries.withIndex()) {
                    val slideIdx = entryItem.key
                    onProgress(
                        0.20f + ((pageNum + 1).toFloat() / entries.size.toFloat()) * 0.72f,
                        "تحويل الشريحة ${pageNum + 1} من ${entries.size}..."
                    )
                    val paras = extractParagraphsFromXml(entryItem.value, paragraphTag = "p", textTag = "t")
                    val slideImgs = slideRels[slideIdx].orEmpty().mapNotNull { mediaMap[it] }

                    val pageW = 960
                    val pageH = 540
                    val page = pdfDoc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum + 1).create())
                    val canvas = page.canvas
                    canvas.drawColor(Color.parseColor("#F8FAFC"))

                    val hasImg = slideImgs.isNotEmpty()
                    val textWidth = if (hasImg) (pageW * 0.52f).toInt() else (pageW - 80)
                    var curY = 42f

                    for ((pIdx, txt) in paras.withIndex()) {
                        val tp = if (pIdx == 0) titlePaint else bodyPaint
                        val layout = StaticLayout.Builder.obtain(txt, 0, txt.length, tp, textWidth)
                            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                            .setLineSpacing(4f, 1.15f)
                            .build()
                        if (curY + layout.height > pageH - 36f) break
                        canvas.save()
                        canvas.translate(40f, curY)
                        layout.draw(canvas)
                        canvas.restore()
                        curY += layout.height + if (pIdx == 0) 18f else 10f
                    }

                    if (hasImg) {
                        val bmp = BitmapFactory.decodeByteArray(slideImgs[0], 0, slideImgs[0].size)
                        if (bmp != null) {
                            val boxLeft = pageW * 0.58f
                            val boxTop = 48f
                            val boxW = pageW - boxLeft - 40f
                            val boxH = pageH - 96f
                            val scale = min(boxW / bmp.width.toFloat(), boxH / bmp.height.toFloat())
                            val dw = bmp.width * scale
                            val dh = bmp.height * scale
                            canvas.drawBitmap(
                                bmp,
                                null,
                                RectF(boxLeft, boxTop, boxLeft + dw, boxTop + dh),
                                imgPaint
                            )
                            bmp.recycle()
                        }
                    }
                    pdfDoc.finishPage(page)
                }

                FileOutputStream(outFile).use { pdfDoc.writeTo(it) }
            } finally {
                pdfDoc.close()
            }

            onProgress(1.0f, "تم التحويل إلى PDF!")
            CompressionResult(
                outputFile = outFile,
                outputFileName = outName,
                mimeType = "application/pdf",
                originalSizeBytes = origSize,
                compressedSizeBytes = outFile.length(),
                savedPercent = 0.0,
                alreadyOptimized = false,
                engineUsed = "android-pptx-pdfdocument",
                durationMs = System.currentTimeMillis() - startMs,
                isCompressionResult = false
            )
        } finally {
            tempPptx.delete()
        }
    }

    suspend fun pdfToPptx(
        inputUri: Uri,
        originalName: String,
        originalSizeHint: Long,
        onProgress: (Float, String) -> Unit
    ): CompressionResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val outDir = FileHelper.getOutputDir(context)
        val tempPdf = File(outDir, "p2ppt_${System.currentTimeMillis()}.pdf")
        val outName = FileHelper.buildCompressedName(originalName, "pptx").replace("_compressed.pptx", ".pptx")
        val outFile = File(outDir, outName)

        onProgress(0.08f, "جاري قراءة صفحات PDF...")
        FileHelper.copyUriToTempFile(context, inputUri, tempPdf)
        val origSize = if (tempPdf.length() > 0) tempPdf.length() else originalSizeHint

        try {
            val slideImages = mutableListOf<Triple<Int, Int, ByteArray>>()
            ParcelFileDescriptor.open(tempPdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val count = max(renderer.pageCount, 1)
                    for (i in 0 until renderer.pageCount) {
                        onProgress(0.10f + ((i + 1).toFloat() / count.toFloat()) * 0.65f, "تجهيز الشريحة ${i + 1} من $count...")
                        renderer.openPage(i).use { page ->
                            val targetW = 1440
                            val targetH = max((page.height.toFloat() / page.width.toFloat() * targetW).toInt(), 1)
                            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val bos = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.PNG, 92, bos)
                            bmp.recycle()
                            slideImages.add(Triple(targetW, targetH, bos.toByteArray()))
                        }
                    }
                }
            }
            require(slideImages.isNotEmpty()) { "ملف PDF لا يحتوي على صفحات" }

            onProgress(0.85f, "تجميع ملف PowerPoint (.pptx)...")
            writePptxArchive(outFile, slideImages)
            onProgress(1.0f, "تم التحويل إلى PowerPoint!")

            CompressionResult(
                outputFile = outFile,
                outputFileName = outName,
                mimeType = "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                originalSizeBytes = origSize,
                compressedSizeBytes = outFile.length(),
                savedPercent = 0.0,
                alreadyOptimized = false,
                engineUsed = "android-pdfrenderer-pptx",
                durationMs = System.currentTimeMillis() - startMs,
                isCompressionResult = false
            )
        } finally {
            tempPdf.delete()
        }
    }

    private fun extractParagraphsFromXml(xml: String, paragraphTag: String, textTag: String): List<String> {
        val result = mutableListOf<String>()
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
        val parser = factory.newPullParser().apply { setInput(StringReader(xml)) }
        var inPara = false
        var inText = false
        val sb = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        paragraphTag -> {
                            inPara = true
                            sb.setLength(0)
                        }
                        textTag -> if (inPara) inText = true
                        "br" -> if (inPara) sb.append('\n')
                    }
                }
                XmlPullParser.TEXT -> if (inPara && inText) sb.append(parser.text)
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        textTag -> inText = false
                        paragraphTag -> {
                            val line = sb.toString().trim()
                            if (line.isNotEmpty()) result.add(line)
                            inPara = false
                        }
                    }
                }
            }
            event = parser.next()
        }
        return result
    }

    private fun renderTextAndImagesToPdf(paragraphs: List<String>, images: List<ByteArray>, outFile: File) {
        val pdfDoc = PdfDocument()
        val pageW = 595
        val pageH = 842
        val margin = 42f
        val contentW = (pageW - margin * 2).toInt()
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111827")
            textSize = 13f
        }
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        try {
            var pageIdx = 1
            var page = pdfDoc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageIdx).create())
            var canvas = page.canvas
            canvas.drawColor(Color.WHITE)
            var curY = margin

            for (para in paragraphs) {
                val layout = StaticLayout.Builder.obtain(para, 0, para.length, paint, contentW)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(3f, 1.2f)
                    .build()
                if (curY + layout.height > pageH - margin) {
                    pdfDoc.finishPage(page)
                    pageIdx++
                    page = pdfDoc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageIdx).create())
                    canvas = page.canvas
                    canvas.drawColor(Color.WHITE)
                    curY = margin
                }
                canvas.save()
                canvas.translate(margin, curY)
                layout.draw(canvas)
                canvas.restore()
                curY += layout.height + 10f
            }

            for (imgBytes in images) {
                val bmp = BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.size) ?: continue
                val maxW = pageW - margin * 2f
                val maxH = pageH - margin * 2f
                val scale = min(maxW / bmp.width.toFloat(), min(maxH / bmp.height.toFloat(), 1f))
                val dw = bmp.width * scale
                val dh = bmp.height * scale
                if (curY + dh > pageH - margin) {
                    pdfDoc.finishPage(page)
                    pageIdx++
                    page = pdfDoc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageIdx).create())
                    canvas = page.canvas
                    canvas.drawColor(Color.WHITE)
                    curY = margin
                }
                canvas.drawBitmap(bmp, null, RectF(margin, curY, margin + dw, curY + dh), imgPaint)
                curY += dh + 12f
                bmp.recycle()
            }

            pdfDoc.finishPage(page)
            FileOutputStream(outFile).use { pdfDoc.writeTo(it) }
        } finally {
            pdfDoc.close()
        }
    }

    private fun writeDocxArchive(outFile: File, pagesText: List<String>, imagePages: Map<Int, ByteArray>) {
        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            fun putText(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            putText(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Default Extension="png" ContentType="image/png"/>
                  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                </Types>""".trimIndent()
            )

            putText(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                </Relationships>""".trimIndent()
            )

            val docRels = StringBuilder(
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">"""
            )
            val bodyXml = StringBuilder()

            for ((idx, txt) in pagesText.withIndex()) {
                if (idx > 0) {
                    bodyXml.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
                }
                if (txt.isNotBlank()) {
                    for (line in txt.lines()) {
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty()) {
                            val esc = xmlEscape(trimmed)
                            bodyXml.append("<w:p><w:r><w:t xml:space=\"preserve\">$esc</w:t></w:r></w:p>")
                        }
                    }
                } else {
                    val imgBytes = imagePages[idx]
                    if (imgBytes != null) {
                        val rId = "rImg$idx"
                        val imgName = "media/page_$idx.png"
                        docRels.append(
                            """<Relationship Id="$rId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="$imgName"/>"""
                        )
                        zos.putNextEntry(ZipEntry("word/$imgName"))
                        zos.write(imgBytes)
                        zos.closeEntry()

                        val cx = 5669280L // ~6.2 in
                        val cy = 7900000L
                        bodyXml.append(
                            """<w:p><w:r><w:drawing><wp:inline xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"><wp:extent cx="$cx" cy="$cy"/><wp:docPr id="${idx + 1}" name="Page$idx"/><a:graphic xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:nvPicPr><pic:cNvPr id="${idx + 1}" name="Page$idx"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed="$rId" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"""
                        )
                    }
                }
            }

            docRels.append("</Relationships>")
            putText("word/_rels/document.xml.rels", docRels.toString())

            val documentXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                $bodyXml
                <w:sectPr/>
              </w:body>
            </w:document>""".trimIndent()
            putText("word/document.xml", documentXml)
        }
    }

    private fun writePptxArchive(outFile: File, slideImages: List<Triple<Int, Int, ByteArray>>) {
        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            fun putText(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            val slideW = 12192000L // 13.333 in in EMU
            val slideH = 6858000L  // 7.5 in in EMU

            val ct = StringBuilder(
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Default Extension="png" ContentType="image/png"/>
                  <Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>
                  <Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>
                  <Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>
                  <Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>"""
            )
            for (i in 1..slideImages.size) {
                ct.append("""<Override PartName="/ppt/slides/slide$i.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")
            }
            ct.append("</Types>")
            putText("[Content_Types].xml", ct.toString())

            putText(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
                </Relationships>""".trimIndent()
            )

            val presRels = StringBuilder(
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rIdMaster" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>"""
            )
            val sldIdLst = StringBuilder()
            for (i in 1..slideImages.size) {
                presRels.append("""<Relationship Id="rSlide$i" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide$i.xml"/>""")
                sldIdLst.append("""<p:sldId id="${255 + i}" r:id="rSlide$i"/>""")
            }
            presRels.append("</Relationships>")
            putText("ppt/_rels/presentation.xml.rels", presRels.toString())

            putText(
                "ppt/presentation.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                  <p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rIdMaster"/></p:sldMasterIdLst>
                  <p:sldIdLst>$sldIdLst</p:sldIdLst>
                  <p:sldSz cx="$slideW" cy="$slideH"/>
                  <p:notesSz cx="6858000" cy="9144000"/>
                </p:presentation>""".trimIndent()
            )

            putText(
                "ppt/slideMasters/_rels/slideMaster1.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/>
                </Relationships>""".trimIndent()
            )
            putText(
                "ppt/slideMasters/slideMaster1.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                  <p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>
                  <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>
                  <p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst>
                </p:sldMaster>""".trimIndent()
            )
            putText(
                "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
                </Relationships>""".trimIndent()
            )
            putText(
                "ppt/slideLayouts/slideLayout1.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank">
                  <p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>
                </p:sldLayout>""".trimIndent()
            )
            putText(
                "ppt/theme/theme1.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="PureShrink">
                  <a:themeElements>
                    <a:clrScheme name="Office"><a:dk1><a:sysClr val="windowText" lastClr="000000"/></a:dk1><a:lt1><a:sysClr val="window" lastClr="FFFFFF"/></a:lt1><a:dk2><a:srgbClr val="1F497D"/></a:dk2><a:lt2><a:srgbClr val="EEECE1"/></a:lt2><a:accent1><a:srgbClr val="10B981"/></a:accent1><a:accent2><a:srgbClr val="38BDF8"/></a:accent2><a:accent3><a:srgbClr val="9BBB59"/></a:accent3><a:accent4><a:srgbClr val="8064A2"/></a:accent4><a:accent5><a:srgbClr val="4BACC6"/></a:accent5><a:accent6><a:srgbClr val="F79646"/></a:accent6><a:hlink><a:srgbClr val="0000FF"/></a:hlink><a:folHlink><a:srgbClr val="800080"/></a:folHlink></a:clrScheme>
                    <a:fontScheme name="Office"><a:majorFont><a:latin typeface="Calibri"/></a:majorFont><a:minorFont><a:latin typeface="Calibri"/></a:minorFont></a:fontScheme>
                    <a:fmtScheme name="Office"><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst><a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst><a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst></a:fmtScheme>
                  </a:themeElements>
                </a:theme>""".trimIndent()
            )

            for ((idx, triple) in slideImages.withIndex()) {
                val n = idx + 1
                val (iw, ih, bytes) = triple
                zos.putNextEntry(ZipEntry("ppt/media/image$n.png"))
                zos.write(bytes)
                zos.closeEntry()

                val scale = min(slideW.toDouble() / iw.toDouble(), slideH.toDouble() / ih.toDouble())
                val cx = (iw * scale).toLong()
                val cy = (ih * scale).toLong()
                val x = (slideW - cx) / 2L
                val y = (slideH - cy) / 2L

                putText(
                    "ppt/slides/_rels/slide$n.xml.rels",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
                      <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/image$n.png"/>
                    </Relationships>""".trimIndent()
                )
                putText(
                    "ppt/slides/slide$n.xml",
                    """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                      <p:cSld>
                        <p:spTree>
                          <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
                          <p:grpSpPr/>
                          <p:pic>
                            <p:nvPicPr><p:cNvPr id="2" name="Page$n"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>
                            <p:blipFill><a:blip r:embed="rId2"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>
                            <p:spPr><a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>
                          </p:pic>
                        </p:spTree>
                      </p:cSld>
                    </p:sld>""".trimIndent()
                )
            }
        }
    }

    private fun xmlEscape(text: String): String {
        return text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }
}
