import CoreGraphics
import Foundation
import PDFKit
import UIKit

final class OnDevicePdfCompressor {

    func compress(
        inputURL: URL,
        originalName: String,
        qualityMode: QualityMode,
        onProgress: @escaping @Sendable (Double, String) -> Void
    ) async throws -> CompressionResult {
        try await Task.detached(priority: .userInitiated) {
            let start = Date()
            let outDir = try FileSizeFormatter.outputDirectory()
            let outName = FileSizeFormatter.compressedFileName(from: originalName, ext: "pdf")
            let origSize = FileSizeFormatter.fileSize(at: inputURL)

            onProgress(0.08, "جاري قراءة ملف PDF...")
            guard let pdfDoc = PDFDocument(url: inputURL) else {
                throw NSError(domain: "PureShrink", code: -10, userInfo: [NSLocalizedDescriptionKey: "تعذر فتح ملف PDF"])
            }

            let losslessURL = outDir.appendingPathComponent("\(UUID().uuidString)_lossless_\(outName)")
            try self.writeLosslessPDF(pdfDoc: pdfDoc, to: losslessURL, onProgress: onProgress)

            var bestURL = losslessURL
            var bestSize = FileSizeFormatter.fileSize(at: losslessURL)
            var engineUsed = "ios-coregraphics-lossless"

            if qualityMode != .trueLossless {
                let visualURL = outDir.appendingPathComponent("\(UUID().uuidString)_visual_\(outName)")
                try self.writeVisuallyLosslessPDF(pdfDoc: pdfDoc, to: visualURL, onProgress: onProgress)
                let visualSize = FileSizeFormatter.fileSize(at: visualURL)
                if visualSize > 0 && (bestSize == 0 || visualSize < bestSize) {
                    try? FileManager.default.removeItem(at: bestURL)
                    bestURL = visualURL
                    bestSize = visualSize
                    engineUsed = "ios-pdfkit-smart-hybrid"
                } else {
                    try? FileManager.default.removeItem(at: visualURL)
                }
            }

            let alreadyOptimized = bestSize <= 0 || bestSize >= origSize
            let finalURL: URL
            let finalSize: Int64
            if alreadyOptimized {
                try? FileManager.default.removeItem(at: bestURL)
                let copyURL = outDir.appendingPathComponent("\(UUID().uuidString)_\(outName)")
                try FileManager.default.copyItem(at: inputURL, to: copyURL)
                finalURL = copyURL
                finalSize = origSize
            } else {
                let renamedURL = outDir.appendingPathComponent("\(UUID().uuidString)_\(outName)")
                try FileManager.default.moveItem(at: bestURL, to: renamedURL)
                finalURL = renamedURL
                finalSize = bestSize
            }

            let savedPct: Double = (!alreadyOptimized && origSize > 0)
                ? Double(origSize - finalSize) / Double(origSize) * 100.0
                : 0.0

            onProgress(1.0, "اكتمل ضغط الـ PDF!")

            return CompressionResult(
                outputURL: finalURL,
                outputFileName: outName,
                kind: .pdf,
                originalSizeBytes: origSize,
                compressedSizeBytes: finalSize,
                savedPercent: savedPct,
                alreadyOptimized: alreadyOptimized,
                engineUsed: engineUsed,
                durationSeconds: Date().timeIntervalSince(start)
            )
        }.value
    }

    private func writeLosslessPDF(
        pdfDoc: PDFDocument,
        to destinationURL: URL,
        onProgress: @escaping @Sendable (Double, String) -> Void
    ) throws {
        let pageCount = max(pdfDoc.pageCount, 1)
        let firstBounds = pdfDoc.page(at: 0)?.bounds(for: .mediaBox) ?? CGRect(x: 0, y: 0, width: 612, height: 792)
        var mediaBox = firstBounds

        guard let consumer = CGDataConsumer(url: destinationURL as CFURL),
              let ctx = CGContext(consumer: consumer, mediaBox: &mediaBox, nil) else {
            throw NSError(domain: "PureShrink", code: -11, userInfo: [NSLocalizedDescriptionKey: "تعذر إنشاء سياق PDF"])
        }

        for index in 0..<pdfDoc.pageCount {
            guard let page = pdfDoc.page(at: index), let cgPage = page.pageRef else { continue }
            var box = page.bounds(for: .mediaBox)
            let boxData = Data(bytes: &box, count: MemoryLayout<CGRect>.size) as CFData
            let pageInfo = [kCGPDFContextMediaBox: boxData] as CFDictionary
            ctx.beginPDFPage(pageInfo)
            ctx.drawPDFPage(cgPage)
            ctx.endPDFPage()

            let p = 0.10 + (Double(index + 1) / Double(pageCount)) * 0.40
            onProgress(p, "تنظيف وضغط الصفحة \(index + 1) من \(pageCount)...")
        }
        ctx.closePDF()
    }

    private func writeVisuallyLosslessPDF(
        pdfDoc: PDFDocument,
        to destinationURL: URL,
        onProgress: @escaping @Sendable (Double, String) -> Void
    ) throws {
        let pageCount = max(pdfDoc.pageCount, 1)
        let firstBounds = pdfDoc.page(at: 0)?.bounds(for: .mediaBox) ?? CGRect(x: 0, y: 0, width: 612, height: 792)
        var mediaBox = firstBounds

        guard let consumer = CGDataConsumer(url: destinationURL as CFURL),
              let ctx = CGContext(consumer: consumer, mediaBox: &mediaBox, nil) else {
            throw NSError(domain: "PureShrink", code: -12, userInfo: [NSLocalizedDescriptionKey: "تعذر إنشاء سياق PDF"])
        }

        for index in 0..<pdfDoc.pageCount {
            guard let page = pdfDoc.page(at: index), let cgPage = page.pageRef else { continue }
            var box = page.bounds(for: .mediaBox)
            let boxData = Data(bytes: &box, count: MemoryLayout<CGRect>.size) as CFData
            let pageInfo = [kCGPDFContextMediaBox: boxData] as CFDictionary

            let hasSelectableText = !(page.string?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true)
            ctx.beginPDFPage(pageInfo)

            if hasSelectableText {
                // Keep vector text 100% sharp
                ctx.drawPDFPage(cgPage)
            } else {
                // Scanned/image-only page: render cleanly at capped resolution and encode high-quality JPEG
                let maxDim: CGFloat = 1800.0
                let longest = max(box.width, box.height)
                let scale = min(2.0, maxDim / max(longest, 1.0))
                let renderSize = CGSize(width: max(box.width * scale, 1), height: max(box.height * scale, 1))

                let renderer = UIGraphicsImageRenderer(size: renderSize)
                let renderedImg = renderer.image { renderCtx in
                    UIColor.white.setFill()
                    renderCtx.fill(CGRect(origin: .zero, size: renderSize))
                    renderCtx.cgContext.translateBy(x: 0, y: renderSize.height)
                    renderCtx.cgContext.scaleBy(x: scale, y: -scale)
                    renderCtx.cgContext.drawPDFPage(cgPage)
                }

                if let jpegData = renderedImg.jpegData(compressionQuality: 0.85),
                   let provider = CGDataProvider(data: jpegData as CFData),
                   let cgImage = CGImage(
                       jpegDataProviderSource: provider,
                       decode: nil,
                       shouldInterpolate: true,
                       intent: .defaultIntent
                   ) {
                    ctx.draw(cgImage, in: CGRect(origin: .zero, size: box.size))
                } else {
                    ctx.drawPDFPage(cgPage)
                }
            }

            ctx.endPDFPage()
            let p = 0.50 + (Double(index + 1) / Double(pageCount)) * 0.45
            onProgress(p, "تحسين صفحات الصور (\(index + 1)/\(pageCount))...")
        }
        ctx.closePDF()
    }
}
