package com.pureshrink.compressor.engine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.pureshrink.compressor.model.CompressionResult
import com.pureshrink.compressor.model.QualityMode
import com.pureshrink.compressor.util.FileHelper
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.zip.DeflaterOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

class OnDevicePdfCompressor(private val context: Context) {

    suspend fun compress(
        inputUri: Uri,
        originalName: String,
        originalSizeHint: Long,
        qualityMode: QualityMode,
        onProgress: (Float, String) -> Unit
    ): CompressionResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val outDir = FileHelper.getOutputDir(context)
        val inputCopy = File(outDir, "src_pdf_${System.currentTimeMillis()}.pdf")
        val outName = FileHelper.buildCompressedName(originalName, "pdf")
        val outputFile = File(outDir, outName)

        onProgress(0.05f, "جاري قراءة ملف PDF...")
        FileHelper.copyUriToTempFile(context, inputUri, inputCopy)
        val actualOrigSize = if (inputCopy.length() > 0) inputCopy.length() else originalSizeHint

        try {
            PDDocument.load(inputCopy).use { doc ->
                doc.isAllSecurityToBeRemoved = false

                // 1. Clean bloated XMP metadata & page thumbnails losslessly
                onProgress(0.18f, "تنظيف البيانات الزائدة وتوحيد الجداول...")
                doc.documentCatalog.metadata = null

                val totalPages = max(doc.numberOfPages, 1)
                val seenImageHashes = HashMap<String, PDImageXObject>()
                val optimizeImages = qualityMode != QualityMode.TRUE_LOSSLESS

                for (pageIndex in 0 until doc.numberOfPages) {
                    val page = doc.getPage(pageIndex)
                    page.cosObject.removeItem(COSName.THUMB)

                    // Ensure page content stream is Flate-compressed
                    compressPageStreams(page.cosObject)

                    page.resources?.let { resources ->
                        processResources(
                            doc = doc,
                            resources = resources,
                            seenImageHashes = seenImageHashes,
                            optimizeImages = optimizeImages,
                            visitedForms = HashSet()
                        )
                    }

                    val p = 0.20f + ((pageIndex + 1).toFloat() / totalPages.toFloat()) * 0.65f
                    onProgress(p, "معالجة الصفحة ${pageIndex + 1} من $totalPages...")
                }

                // 2. Deflate any remaining uncompressed COSStreams across the PDF
                onProgress(0.88f, "ضغط البنية الداخلية للمستند (Flate)...")
                for (cosObj in doc.document.objects) {
                    val base = cosObj.`object`
                    if (base is COSStream) {
                        ensureFlateCompressed(base)
                    }
                }

                onProgress(0.95f, "حفظ الملف النهائي...")
                doc.save(outputFile)
            }

            val compSize = outputFile.length()
            val alreadyOptimized = compSize <= 0L || compSize >= actualOrigSize
            val finalFile = if (alreadyOptimized) {
                inputCopy.copyTo(outputFile, overwrite = true)
                outputFile
            } else {
                outputFile
            }

            val finalSize = finalFile.length()
            val savedPct = if (!alreadyOptimized && actualOrigSize > 0) {
                (actualOrigSize - finalSize).toDouble() / actualOrigSize * 100.0
            } else {
                0.0
            }

            val engineName = if (qualityMode == QualityMode.TRUE_LOSSLESS) {
                "android-pdfbox-lossless"
            } else {
                "android-pdfbox-visually-lossless"
            }

            CompressionResult(
                outputFile = finalFile,
                outputFileName = outName,
                mimeType = "application/pdf",
                originalSizeBytes = actualOrigSize,
                compressedSizeBytes = finalSize,
                savedPercent = savedPct,
                alreadyOptimized = alreadyOptimized,
                engineUsed = engineName,
                durationMs = System.currentTimeMillis() - startMs
            )
        } finally {
            inputCopy.delete()
        }
    }

    private fun processResources(
        doc: PDDocument,
        resources: PDResources,
        seenImageHashes: HashMap<String, PDImageXObject>,
        optimizeImages: Boolean,
        visitedForms: HashSet<COSBase>
    ) {
        val xObjectNames = resources.xObjectNames?.toList().orEmpty()
        for (name in xObjectNames) {
            val xObject = try {
                resources.getXObject(name)
            } catch (_: Exception) {
                null
            } ?: continue

            when (xObject) {
                is PDFormXObject -> {
                    if (visitedForms.add(xObject.cosObject)) {
                        xObject.resources?.let { nested ->
                            processResources(doc, nested, seenImageHashes, optimizeImages, visitedForms)
                        }
                    }
                }
                is PDImageXObject -> {
                    val origLen = xObject.cosObject.length
                    // Deduplicate identical images losslessly
                    val hash = hashCosStream(xObject.cosObject)
                    if (hash != null) {
                        val existing = seenImageHashes[hash]
                        if (existing != null && existing.cosObject !== xObject.cosObject) {
                            resources.put(name, existing)
                            continue
                        }
                    }

                    var currentImage = xObject
                    if (optimizeImages && origLen > 35_000 && !xObject.isStencil && xObject.softMask == null) {
                        val optimized = tryOptimizeImage(doc, xObject, origLen)
                        if (optimized != null) {
                            resources.put(name, optimized)
                            currentImage = optimized
                        }
                    }

                    if (hash != null && !seenImageHashes.containsKey(hash)) {
                        seenImageHashes[hash] = currentImage
                    }
                }
            }
        }
    }

    private fun tryOptimizeImage(
        doc: PDDocument,
        xObject: PDImageXObject,
        origStreamLen: Long
    ): PDImageXObject? {
        var bitmap: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            bitmap = xObject.image ?: return null
            val maxDim = 2000
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return null

            val targetBitmap = if (max(w, h) > maxDim) {
                val scale = maxDim.toFloat() / max(w, h).toFloat()
                val nw = max((w * scale).roundToInt(), 1)
                val nh = max((h * scale).roundToInt(), 1)
                scaled = Bitmap.createScaledBitmap(bitmap, nw, nh, true)
                scaled
            } else {
                bitmap
            }

            val candidate = JPEGFactory.createFromImage(doc, targetBitmap, 0.88f)
            if (candidate.cosObject.length < (origStreamLen * 0.88).toLong()) {
                candidate
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            if (scaled != null && scaled !== bitmap && !scaled.isRecycled) {
                scaled.recycle()
            }
            if (bitmap != null && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun compressPageStreams(cosObj: com.tom_roush.pdfbox.cos.COSDictionary) {
        val contents = cosObj.getDictionaryObject(COSName.CONTENTS)
        if (contents is COSStream) {
            ensureFlateCompressed(contents)
        }
    }

    private fun ensureFlateCompressed(stream: COSStream) {
        try {
            if (stream.filters != null) return
            val rawBytes = stream.createInputStream().use { it.readBytes() }
            if (rawBytes.size < 128) return
            stream.createOutputStream(COSName.FLATE_DECODE).use { out ->
                DeflaterOutputStream(out).use { deflater ->
                    deflater.write(rawBytes)
                }
            }
        } catch (_: Throwable) {
            // Skip protected or special streams safely
        }
    }

    private fun hashCosStream(stream: COSStream): String? {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            stream.createRawInputStream().use { input ->
                val buf = ByteArray(16 * 1024)
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    digest.update(buf, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Throwable) {
            null
        }
    }
}
