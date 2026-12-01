package com.pureshrink.compressor.model

import java.io.File

enum class MediaKind(val labelAr: String, val mimeFilter: String) {
    VIDEO("فيديو", "video/*"),
    PDF("ملف PDF", "application/pdf")
}

enum class ExecutionEngine(val labelAr: String, val subtitleAr: String) {
    ON_DEVICE(
        "على الجهاز (محلي)",
        "سريع، بدون إنترنت، وبخصوصية كاملة على هاتفك"
    ),
    SERVER_HYBRID(
        "عبر السيرفر (أقوى ضغط)",
        "يستخدم libx265 و PyMuPDF لأعلى نسبة تقليص مع حفظ الجودة"
    )
}

enum class QualityMode(
    val labelAr: String,
    val descriptionAr: String,
    val videoApiMode: String,
    val pdfApiMode: String
) {
    VISUALLY_LOSSLESS(
        "نفس الجودة للعين (موصى به)",
        "أقوى تقليص للحجم (40%–80%) بدون أي فرق ملحوظ بالعين",
        "visually_lossless",
        "visually_lossless"
    ),
    TRUE_LOSSLESS(
        "بدون مساس بالبيانات (Lossless)",
        "للـ PDF: تنظيف وضغط 100% بدون تغيير الصور • للفيديو: إعادة تغليف سريعة",
        "remux_lossless",
        "true_lossless"
    ),
    ULTRA_HEVC(
        "ضغط فائق HEVC (للسيرفر/المساحة)",
        "ضغط أعمق للفيديوهات الكبيرة مع الحفاظ على وضوح ممتاز",
        "ultra_hevc",
        "visually_lossless"
    )
}

data class SelectedFileInfo(
    val uriString: String,
    val name: String,
    val sizeBytes: Long,
    val kind: MediaKind
)

data class CompressionResult(
    val outputFile: File,
    val outputFileName: String,
    val mimeType: String,
    val originalSizeBytes: Long,
    val compressedSizeBytes: Long,
    val savedPercent: Double,
    val alreadyOptimized: Boolean,
    val engineUsed: String,
    val durationMs: Long
)

sealed class CompressionUiState {
    data object Idle : CompressionUiState()
    data class Running(val progress: Float, val statusMessage: String) : CompressionUiState()
    data class Success(val result: CompressionResult) : CompressionUiState()
    data class Error(val message: String) : CompressionUiState()
}
