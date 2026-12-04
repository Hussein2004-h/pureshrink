package com.pureshrink.compressor.model

import java.io.File

enum class AppTool(
    val titleAr: String,
    val hintAr: String,
    val actionLabelAr: String,
    val acceptMimes: Array<String>
) {
    COMPRESS_VIDEO(
        "ضغط فيديو",
        "تقليص الحجم مع حفظ الوضوح",
        "ابدأ ضغط الفيديو",
        arrayOf("video/*")
    ),
    COMPRESS_PDF(
        "ضغط PDF",
        "تصغير حجم الملزمة والكتاب",
        "ابدأ ضغط الـ PDF",
        arrayOf("application/pdf")
    ),
    IMAGES_TO_PDF(
        "صور ← PDF",
        "تجميع وترتيب الصور بملف واحد",
        "إنشاء ملف PDF مرتب",
        arrayOf("image/*")
    ),
    PDF_TO_WORD(
        "PDF ← Word",
        "تحويل لمستند قابل للتعديل",
        "تحويل إلى Word",
        arrayOf("application/pdf")
    ),
    WORD_TO_PDF(
        "Word ← PDF",
        "تحويل البحث والتقرير إلى PDF",
        "تحويل إلى PDF",
        arrayOf("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    ),
    PPTX_TO_PDF(
        "PowerPoint ← PDF",
        "تحويل السلايدات إلى PDF",
        "تحويل إلى PDF",
        arrayOf("application/vnd.openxmlformats-officedocument.presentationml.presentation")
    ),
    PDF_TO_PPTX(
        "PDF ← PowerPoint",
        "تحويل الصفحات إلى شرائح عرض",
        "تحويل إلى PowerPoint",
        arrayOf("application/pdf")
    );

    val isCompression: Boolean
        get() = this == COMPRESS_VIDEO || this == COMPRESS_PDF
}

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

data class SelectedImageItem(
    val uriString: String,
    val name: String,
    val sizeBytes: Long,
    val rotationDeg: Int = 0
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
    val durationMs: Long,
    val isCompressionResult: Boolean = true
)

sealed class CompressionUiState {
    data object Idle : CompressionUiState()
    data class Running(val progress: Float, val statusMessage: String) : CompressionUiState()
    data class Success(val result: CompressionResult) : CompressionUiState()
    data class Error(val message: String) : CompressionUiState()
}
