package com.pureshrink.compressor.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.pureshrink.compressor.model.CompressionResult
import com.pureshrink.compressor.model.QualityMode
import com.pureshrink.compressor.util.FileHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

class OnDeviceVideoCompressor(private val context: Context) {

    suspend fun compress(
        inputUri: Uri,
        originalName: String,
        originalSizeHint: Long,
        qualityMode: QualityMode,
        onProgress: (Float, String) -> Unit
    ): CompressionResult {
        val startMs = System.currentTimeMillis()
        val outDir = FileHelper.getOutputDir(context)
        val inputCopy = File(outDir, "src_${System.currentTimeMillis()}.mp4")
        val outName = FileHelper.buildCompressedName(originalName, "mp4")
        val outputFile = File(outDir, outName)

        withContext(Dispatchers.IO) {
            onProgress(0.05f, "جاري تجهيز ملف الفيديو...")
            FileHelper.copyUriToTempFile(context, inputUri, inputCopy)
        }

        val actualOrigSize = if (inputCopy.length() > 0) inputCopy.length() else originalSizeHint

        return try {
            val engineLabel: String = if (qualityMode == QualityMode.TRUE_LOSSLESS) {
                onProgress(0.20f, "إعادة تغليف الفيديو بدون إعادة ترميز (Lossless Remux)...")
                withContext(Dispatchers.IO) {
                    remuxLossless(inputCopy, outputFile, onProgress)
                }
                "android-mediamuxer-remux"
            } else {
                val sourceBitrate = readVideoBitrate(inputCopy)
                val targetRatio = if (qualityMode == QualityMode.ULTRA_HEVC) 0.34 else 0.48
                val targetBitrate = if (sourceBitrate > 1_800_000) {
                    max((sourceBitrate * targetRatio).toInt(), 1_400_000)
                } else {
                    0
                }

                try {
                    transcodeWithTransformer(
                        inputFile = inputCopy,
                        outputFile = outputFile,
                        videoMimeType = MimeTypes.VIDEO_H265,
                        targetBitrate = targetBitrate,
                        onProgress = onProgress
                    )
                    "android-media3-hevc"
                } catch (_: Throwable) {
                    if (outputFile.exists()) outputFile.delete()
                    onProgress(0.10f, "التحويل إلى ترميز H.264 عالي الكفاءة...")
                    transcodeWithTransformer(
                        inputFile = inputCopy,
                        outputFile = outputFile,
                        videoMimeType = MimeTypes.VIDEO_H264,
                        targetBitrate = if (targetBitrate > 0) (targetBitrate * 1.25).toInt() else 0,
                        onProgress = onProgress
                    )
                    "android-media3-h264"
                }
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

            CompressionResult(
                outputFile = finalFile,
                outputFileName = outName,
                mimeType = "video/mp4",
                originalSizeBytes = actualOrigSize,
                compressedSizeBytes = finalSize,
                savedPercent = savedPct,
                alreadyOptimized = alreadyOptimized,
                engineUsed = engineLabel,
                durationMs = System.currentTimeMillis() - startMs
            )
        } finally {
            inputCopy.delete()
        }
    }

    private fun readVideoBitrate(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun remuxLossless(
        inputFile: File,
        outputFile: File,
        onProgress: (Float, String) -> Unit
    ) {
        if (outputFile.exists()) outputFile.delete()
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(inputFile.absolutePath)
            val trackCount = extractor.trackCount
            val indexMap = HashMap<Int, Int>(trackCount)
            var durationUs = 0L

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            for (i in 0 until trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    val dstIndex = muxer.addTrack(format)
                    indexMap[i] = dstIndex
                    if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        val d = format.getLong(MediaFormat.KEY_DURATION)
                        if (d > durationUs) durationUs = d
                    }
                }
            }

            if (indexMap.isEmpty()) {
                error("لم يتم العثور على مسارات فيديو أو صوت صالحة")
            }

            muxer.start()
            val buffer = ByteBuffer.allocate(1024 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()

            while (true) {
                bufferInfo.offset = 0
                bufferInfo.size = extractor.readSampleData(buffer, 0)
                if (bufferInfo.size < 0) break

                bufferInfo.presentationTimeUs = extractor.sampleTime
                @Suppress("WrongConstant")
                bufferInfo.flags = extractor.sampleFlags
                val trackIndex = extractor.sampleTrackIndex
                val dstTrack = indexMap[trackIndex]
                if (dstTrack != null) {
                    muxer.writeSampleData(dstTrack, buffer, bufferInfo)
                }

                if (durationUs > 0) {
                    val ratio = (bufferInfo.presentationTimeUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f)
                    onProgress(0.20f + ratio * 0.75f, "جاري إعادة التغليف بدون فقدان...")
                }
                extractor.advance()
            }
            muxer.stop()
        } finally {
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun transcodeWithTransformer(
        inputFile: File,
        outputFile: File,
        videoMimeType: String,
        targetBitrate: Int,
        onProgress: (Float, String) -> Unit
    ) {
        if (outputFile.exists()) outputFile.delete()

        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val handler = Handler(Looper.getMainLooper())
                val encoderSettingsBuilder = VideoEncoderSettings.Builder()
                if (targetBitrate > 0) {
                    encoderSettingsBuilder.setBitrate(targetBitrate)
                }

                val encoderFactory = DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(encoderSettingsBuilder.build())
                    .setEnableFallback(true)
                    .build()

                var transformerRef: Transformer? = null
                val progressHolder = ProgressHolder()

                val progressRunnable = object : Runnable {
                    override fun run() {
                        val t = transformerRef ?: return
                        val state = t.getProgress(progressHolder)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            val pct = (progressHolder.progress / 100f).coerceIn(0f, 0.99f)
                            onProgress(0.10f + pct * 0.88f, "جاري ضغط الفيديو (${progressHolder.progress}%)...")
                        }
                        if (cont.isActive) {
                            handler.postDelayed(this, 300)
                        }
                    }
                }

                val listener = object : Transformer.Listener {
                    override fun onCompleted(composition: androidx.media3.transformer.Composition, exportResult: ExportResult) {
                        handler.removeCallbacks(progressRunnable)
                        if (cont.isActive) {
                            onProgress(1.0f, "اكتمل الضغط!")
                            cont.resume(Unit)
                        }
                    }

                    override fun onError(
                        composition: androidx.media3.transformer.Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        handler.removeCallbacks(progressRunnable)
                        if (cont.isActive) {
                            cont.resumeWithException(exportException)
                        }
                    }
                }

                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(videoMimeType)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoderFactory)
                    .addListener(listener)
                    .build()

                transformerRef = transformer
                val mediaItem = MediaItem.fromUri(Uri.fromFile(inputFile))
                transformer.start(mediaItem, outputFile.absolutePath)
                handler.postDelayed(progressRunnable, 300)

                cont.invokeOnCancellation {
                    handler.removeCallbacks(progressRunnable)
                    transformer.cancel()
                }
            }
        }
    }
}
