package com.pureshrink.compressor.engine

import android.content.Context
import android.net.Uri
import com.pureshrink.compressor.model.CompressionResult
import com.pureshrink.compressor.model.MediaKind
import com.pureshrink.compressor.model.QualityMode
import com.pureshrink.compressor.util.FileHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

class ServerCompressionClient(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.MINUTES)
        .readTimeout(20, TimeUnit.MINUTES)
        .build()

    suspend fun testHealth(serverBaseUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = serverBaseUrl.trim().trimEnd('/')
            val request = Request.Builder()
                .url("$cleanBase/api/health")
                .get()
                .build()

            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                val ip = json.optString("local_ip", "")
                val ffmpegOk = json.optBoolean("ffmpeg_available", false)
                "متصل بالسيرفر بنجاح (FFmpeg: ${if (ffmpegOk) "جاهز" else "غير متوفر"}${if (ip.isNotBlank()) " • $ip" else ""})"
            }
        }
    }

    suspend fun compress(
        serverBaseUrl: String,
        inputUri: Uri,
        originalName: String,
        originalSizeHint: Long,
        kind: MediaKind,
        qualityMode: QualityMode,
        onProgress: (Float, String) -> Unit
    ): CompressionResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val cleanBase = serverBaseUrl.trim().trimEnd('/')
        val outDir = FileHelper.getOutputDir(context)
        val ext = if (kind == MediaKind.VIDEO) "mp4" else "pdf"
        val tempInput = File(outDir, "upload_${System.currentTimeMillis()}.$ext")
        val outName = FileHelper.buildCompressedName(originalName, ext)
        val outputFile = File(outDir, outName)

        onProgress(0.04f, "تجهيز الملف للرفع...")
        FileHelper.copyUriToTempFile(context, inputUri, tempInput)
        val actualOrigSize = if (tempInput.length() > 0) tempInput.length() else originalSizeHint

        try {
            val endpoint = if (kind == MediaKind.VIDEO) {
                "$cleanBase/api/compress/video"
            } else {
                "$cleanBase/api/compress/pdf"
            }
            val apiMode = if (kind == MediaKind.VIDEO) {
                qualityMode.videoApiMode
            } else {
                qualityMode.pdfApiMode
            }
            val mimeType = if (kind == MediaKind.VIDEO) "video/mp4" else "application/pdf"

            val fileBody = ProgressFileRequestBody(
                file = tempInput,
                mediaType = mimeType.toMediaType()
            ) { bytesWritten, totalBytes ->
                val ratio = if (totalBytes > 0) bytesWritten.toFloat() / totalBytes.toFloat() else 0f
                onProgress(0.05f + ratio * 0.45f, "جاري الرفع للسيرفر (${(ratio * 100).toInt()}%)...")
            }

            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("mode", apiMode)
                .addFormDataPart("file", originalName, fileBody)
                .build()

            val request = Request.Builder()
                .url(endpoint)
                .post(multipart)
                .build()

            onProgress(0.52f, "السيرفر يعالج الملف بأقصى جودة...")
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty()
                    error("فشل السيرفر (${resp.code}): $err")
                }

                onProgress(0.85f, "جاري تحميل الملف المضغوط...")
                val respBody = resp.body ?: error("استجابة فارغة من السيرفر")
                FileOutputStream(outputFile).use { out ->
                    respBody.byteStream().use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                }

                val compSize = resp.header("X-Compressed-Size")?.toLongOrNull() ?: outputFile.length()
                val savedPct = resp.header("X-Saved-Percent")?.toDoubleOrNull()
                    ?: if (actualOrigSize > 0 && compSize < actualOrigSize) {
                        (actualOrigSize - compSize).toDouble() / actualOrigSize * 100.0
                    } else 0.0
                val alreadyOptimized = resp.header("X-Already-Optimized") == "true"
                val engineUsed = resp.header("X-Engine-Used") ?: "server-hybrid"

                onProgress(1.0f, "تم الضغط بنجاح!")
                CompressionResult(
                    outputFile = outputFile,
                    outputFileName = outName,
                    mimeType = mimeType,
                    originalSizeBytes = actualOrigSize,
                    compressedSizeBytes = outputFile.length(),
                    savedPercent = savedPct,
                    alreadyOptimized = alreadyOptimized,
                    engineUsed = engineUsed,
                    durationMs = System.currentTimeMillis() - startMs
                )
            }
        } finally {
            tempInput.delete()
        }
    }

    private class ProgressFileRequestBody(
        private val file: File,
        private val mediaType: MediaType,
        private val onWrite: (Long, Long) -> Unit
    ) : RequestBody() {
        override fun contentType(): MediaType = mediaType
        override fun contentLength(): Long = file.length()

        override fun writeTo(sink: BufferedSink) {
            val total = file.length()
            val buf = ByteArray(64 * 1024)
            var uploaded = 0L
            FileInputStream(file).use { input ->
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    sink.write(buf, 0, read)
                    uploaded += read
                    onWrite(uploaded, total)
                }
            }
        }
    }
}
