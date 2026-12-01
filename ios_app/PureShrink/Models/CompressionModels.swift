import Foundation

enum MediaKind: String, CaseIterable, Identifiable {
    case video
    case pdf

    var id: String { rawValue }

    var labelAr: String {
        switch self {
        case .video: return "فيديو"
        case .pdf: return "ملف PDF"
        }
    }
}

enum ExecutionEngine: String, CaseIterable, Identifiable {
    case onDevice
    case serverHybrid

    var id: String { rawValue }

    var labelAr: String {
        switch self {
        case .onDevice: return "على الجهاز (محلي)"
        case .serverHybrid: return "عبر السيرفر (أقوى ضغط)"
        }
    }

    var subtitleAr: String {
        switch self {
        case .onDevice:
            return "سريع، بدون إنترنت، وبخصوصية كاملة عبر مسرّع Apple"
        case .serverHybrid:
            return "يستخدم libx265 و PyMuPDF لأعلى نسبة تقليص مع حفظ الجودة"
        }
    }
}

enum QualityMode: String, CaseIterable, Identifiable {
    case visuallyLossless
    case trueLossless
    case ultraHevc

    var id: String { rawValue }

    var labelAr: String {
        switch self {
        case .visuallyLossless: return "نفس الجودة للعين (موصى به)"
        case .trueLossless: return "بدون مساس بالبيانات (Lossless)"
        case .ultraHevc: return "ضغط فائق HEVC (للمساحة)"
        }
    }

    var descriptionAr: String {
        switch self {
        case .visuallyLossless:
            return "أقوى تقليص للحجم (40%–80%) بدون أي فرق ملحوظ بالعين"
        case .trueLossless:
            return "للـ PDF: تنظيف وضغط بدون تغيير الصور • للفيديو: إعادة تغليف سريعة"
        case .ultraHevc:
            return "ضغط أعمق للفيديوهات الكبيرة مع الحفاظ على وضوح ممتاز"
        }
    }

    var videoApiMode: String {
        switch self {
        case .visuallyLossless: return "visually_lossless"
        case .trueLossless: return "remux_lossless"
        case .ultraHevc: return "ultra_hevc"
        }
    }

    var pdfApiMode: String {
        switch self {
        case .trueLossless: return "true_lossless"
        case .visuallyLossless, .ultraHevc: return "visually_lossless"
        }
    }
}

struct SelectedFileInfo: Equatable {
    let localURL: URL
    let name: String
    let sizeBytes: Int64
    let kind: MediaKind
}

struct CompressionResult: Equatable {
    let outputURL: URL
    let outputFileName: String
    let kind: MediaKind
    let originalSizeBytes: Int64
    let compressedSizeBytes: Int64
    let savedPercent: Double
    let alreadyOptimized: Bool
    let engineUsed: String
    let durationSeconds: Double
}

enum CompressionUiState: Equatable {
    case idle
    case running(progress: Double, message: String)
    case success(CompressionResult)
    case error(String)
}

enum FileSizeFormatter {
    static func format(_ bytes: Int64) -> String {
        guard bytes > 0 else { return "0 B" }
        let kb = 1024.0
        let mb = kb * 1024.0
        let gb = mb * 1024.0
        let b = Double(bytes)
        if b >= gb {
            return String(format: "%.2f GB", b / gb)
        } else if b >= mb {
            return String(format: "%.2f MB", b / mb)
        } else if b >= kb {
            return String(format: "%.1f KB", b / kb)
        } else {
            return "\(bytes) B"
        }
    }

    static func fileSize(at url: URL) -> Int64 {
        let vals = try? url.resourceValues(forKeys: [.fileSizeKey])
        return Int64(vals?.fileSize ?? 0)
    }

    static func compressedFileName(from originalName: String, ext: String) -> String {
        let stem = (originalName as NSString).deletingPathExtension
        let safeStem = stem.isEmpty ? "file" : stem
        return "\(safeStem)_compressed.\(ext)"
    }

    static func outputDirectory() throws -> URL {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("PureShrinkOutput", isDirectory: true)
        if !FileManager.default.fileExists(atPath: dir.path) {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        }
        return dir
    }
}
