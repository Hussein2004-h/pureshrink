package com.pureshrink.compressor.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import com.pureshrink.compressor.model.CompressionResult
import com.pureshrink.compressor.model.SelectedImageItem
import com.pureshrink.compressor.util.FileHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

class OnDeviceImagesToPdfConverter(private val context: Context) {

    suspend fun convert(
        images: List<SelectedImageItem>,
        onProgress: (Float, String) -> Unit
    ): CompressionResult = withContext(Dispatchers.IO) {
        require(images.isNotEmpty()) { "يرجى اختيار صورة واحدة على الأقل" }
        val startMs = System.currentTimeMillis()
        val outDir = FileHelper.getOutputDir(context)
        val outName = "PureShrink_Images_${System.currentTimeMillis() / 1000}.pdf"
        val outFile = File(outDir, outName)

        val pdfDoc = PdfDocument()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        var totalOrigBytes = 0L

        try {
            val total = images.size
            for ((index, item) in images.withIndex()) {
                totalOrigBytes += item.sizeBytes
                onProgress(
                    0.08f + ((index + 1).toFloat() / total.toFloat()) * 0.84f,
                    "ترتيب وتعديل الصورة ${index + 1} من $total..."
                )

                val uri = Uri.parse(item.uriString)
                val exifDeg = readExifRotation(uri)
                val totalDeg = (exifDeg + item.rotationDeg) % 360

                val decoded = decodeSampledBitmap(uri, 2200)
                    ?: continue

                val oriented = if (totalDeg != 0) {
                    val m = Matrix().apply { postRotate(totalDeg.toFloat()) }
                    val rotBmp = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
                    if (rotBmp !== decoded) decoded.recycle()
                    rotBmp
                } else {
                    decoded
                }

                // Match A4 portrait or landscape to image orientation so it sits upright cleanly
                val isLandscape = oriented.width > oriented.height
                val pageW = if (isLandscape) 842 else 595
                val pageH = if (isLandscape) 595 else 842
                val margin = 20f

                val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, index + 1).create()
                val page = pdfDoc.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)

                val availW = pageW - margin * 2f
                val availH = pageH - margin * 2f
                val scale = min(availW / oriented.width.toFloat(), availH / oriented.height.toFloat())
                val drawW = oriented.width * scale
                val drawH = oriented.height * scale
                val left = (pageW - drawW) / 2f
                val top = (pageH - drawH) / 2f

                canvas.drawBitmap(
                    oriented,
                    null,
                    RectF(left, top, left + drawW, top + drawH),
                    paint
                )
                pdfDoc.finishPage(page)
                oriented.recycle()
            }

            onProgress(0.95f, "حفظ ملف PDF النهائي...")
            FileOutputStream(outFile).use { out ->
                pdfDoc.writeTo(out)
            }
        } finally {
            pdfDoc.close()
        }

        CompressionResult(
            outputFile = outFile,
            outputFileName = outName,
            mimeType = "application/pdf",
            originalSizeBytes = totalOrigBytes,
            compressedSizeBytes = outFile.length(),
            savedPercent = 0.0,
            alreadyOptimized = false,
            engineUsed = "android-exif-pdfdocument",
            durationMs = System.currentTimeMillis() - startMs,
            isCompressionResult = false
        )
    }

    private fun readExifRotation(uri: Uri): Int {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (_: Throwable) {
            0
        }
    }

    private fun decodeSampledBitmap(uri: Uri, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { s ->
            BitmapFactory.decodeStream(s, null, bounds)
        }
        val rawMax = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (rawMax / sample > maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use { s ->
            BitmapFactory.decodeStream(s, null, opts)
        }
    }
}
