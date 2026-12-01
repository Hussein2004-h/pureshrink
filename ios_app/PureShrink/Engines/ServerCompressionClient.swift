import Foundation

final class ServerCompressionClient: NSObject, URLSessionTaskDelegate {

    private var uploadProgressHandler: ((Double, String) -> Void)?

    private lazy var session: URLSession = {
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 30
        cfg.timeoutIntervalForResource = 1200
        return URLSession(configuration: cfg, delegate: self, delegateQueue: nil)
    }()

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        didSendBodyData bytesSent: Int64,
        totalBytesSent: Int64,
        totalBytesExpectedToSend: Int64
    ) {
        guard totalBytesExpectedToSend > 0 else { return }
        let ratio = min(max(Double(totalBytesSent) / Double(totalBytesExpectedToSend), 0.0), 1.0)
        if ratio < 0.99 {
            uploadProgressHandler?(0.05 + ratio * 0.45, "جاري الرفع للسيرفر (\(Int(ratio * 100))%)...")
        } else {
            uploadProgressHandler?(0.55, "السيرفر يعالج الملف بأقصى جودة...")
        }
    }

    func testHealth(serverBaseUrl: String) async -> Result<String, Error> {
        do {
            let cleanBase = serverBaseUrl.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            guard let url = URL(string: "\(cleanBase)/api/health") else {
                throw NSError(domain: "PureShrink", code: -20, userInfo: [NSLocalizedDescriptionKey: "رابط السيرفر غير صالح"])
            }
            let (data, response) = try await session.data(from: url)
            guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
                throw NSError(domain: "PureShrink", code: -21, userInfo: [NSLocalizedDescriptionKey: "تعذر الاتصال بالسيرفر"])
            }
            let json = (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
            let ffmpegOk = (json["ffmpeg_available"] as? Bool) ?? false
            let ip = (json["local_ip"] as? String) ?? ""
            let suffix = ip.isEmpty ? "" : " • \(ip)"
            return .success("متصل بالسيرفر بنجاح (FFmpeg: \(ffmpegOk ? "جاهز" : "غير متوفر")\(suffix))")
        } catch {
            return .failure(error)
        }
    }

    func compress(
        serverBaseUrl: String,
        inputURL: URL,
        originalName: String,
        kind: MediaKind,
        qualityMode: QualityMode,
        onProgress: @escaping @Sendable (Double, String) -> Void
    ) async throws -> CompressionResult {
        let start = Date()
        let cleanBase = serverBaseUrl.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let endpointPath = (kind == .video) ? "/api/compress/video" : "/api/compress/pdf"
        guard let url = URL(string: "\(cleanBase)\(endpointPath)") else {
            throw NSError(domain: "PureShrink", code: -22, userInfo: [NSLocalizedDescriptionKey: "رابط السيرفر غير صالح"])
        }

        let origSize = FileSizeFormatter.fileSize(at: inputURL)
        let ext = (kind == .video) ? "mp4" : "pdf"
        let mimeType = (kind == .video) ? "video/mp4" : "application/pdf"
        let apiMode = (kind == .video) ? qualityMode.videoApiMode : qualityMode.pdfApiMode

        let boundary = "Boundary-\(UUID().uuidString)"
        let multipartFileURL = FileManager.default.temporaryDirectory.appendingPathComponent("req_\(UUID().uuidString).tmp")
        try buildMultipartFile(
            to: multipartFileURL,
            boundary: boundary,
            mode: apiMode,
            fileURL: inputURL,
            fileName: originalName,
            mimeType: mimeType
        )
        defer { try? FileManager.default.removeItem(at: multipartFileURL) }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")

        uploadProgressHandler = onProgress
        onProgress(0.04, "بدء الرفع للسيرفر...")

        let (data, response) = try await session.upload(for: request, fromFile: multipartFileURL)
        uploadProgressHandler = nil

        guard let http = response as? HTTPURLResponse else {
            throw NSError(domain: "PureShrink", code: -23, userInfo: [NSLocalizedDescriptionKey: "استجابة غير صالحة"])
        }
        guard (200...299).contains(http.statusCode) else {
            let errText = String(data: data, encoding: .utf8) ?? ""
            throw NSError(domain: "PureShrink", code: http.statusCode, userInfo: [NSLocalizedDescriptionKey: "فشل السيرفر (\(http.statusCode)): \(errText)"])
        }

        onProgress(0.92, "جاري حفظ الملف المضغوط...")
        let outDir = try FileSizeFormatter.outputDirectory()
        let outName = FileSizeFormatter.compressedFileName(from: originalName, ext: ext)
        let outputURL = outDir.appendingPathComponent("\(UUID().uuidString)_\(outName)")
        try data.write(to: outputURL, options: .atomic)

        let compSize = FileSizeFormatter.fileSize(at: outputURL)
        let headerOrig = headerString(http, "X-Original-Size").flatMap(Int64.init) ?? origSize
        let headerSaved = headerString(http, "X-Saved-Percent").flatMap(Double.init)
        let alreadyOptimized = headerString(http, "X-Already-Optimized") == "true"
        let engineUsed = headerString(http, "X-Engine-Used") ?? "server-hybrid"

        let savedPct = headerSaved ?? {
            if headerOrig > 0 && compSize < headerOrig {
                return Double(headerOrig - compSize) / Double(headerOrig) * 100.0
            }
            return 0.0
        }()

        onProgress(1.0, "تم الضغط بنجاح!")
        return CompressionResult(
            outputURL: outputURL,
            outputFileName: outName,
            kind: kind,
            originalSizeBytes: headerOrig,
            compressedSizeBytes: compSize,
            savedPercent: savedPct,
            alreadyOptimized: alreadyOptimized,
            engineUsed: engineUsed,
            durationSeconds: Date().timeIntervalSince(start)
        )
    }

    private func headerString(_ response: HTTPURLResponse, _ name: String) -> String? {
        for (k, v) in response.allHeaderFields {
            if let key = k as? String, key.caseInsensitiveCompare(name) == .orderedSame {
                return v as? String
            }
        }
        return nil
    }

    private func buildMultipartFile(
        to destination: URL,
        boundary: String,
        mode: String,
        fileURL: URL,
        fileName: String,
        mimeType: String
    ) throws {
        FileManager.default.createFile(atPath: destination.path, contents: nil)
        let handle = try FileHandle(forWritingTo: destination)
        defer { try? handle.close() }

        var preamble = Data()
        preamble.append("--\(boundary)\r\n".data(using: .utf8)!)
        preamble.append("Content-Disposition: form-data; name=\"mode\"\r\n\r\n".data(using: .utf8)!)
        preamble.append("\(mode)\r\n".data(using: .utf8)!)
        preamble.append("--\(boundary)\r\n".data(using: .utf8)!)
        preamble.append("Content-Disposition: form-data; name=\"file\"; filename=\"\(fileName)\"\r\n".data(using: .utf8)!)
        preamble.append("Content-Type: \(mimeType)\r\n\r\n".data(using: .utf8)!)
        try handle.write(contentsOf: preamble)

        let inputHandle = try FileHandle(forReadingFrom: fileURL)
        defer { try? inputHandle.close() }
        while true {
            let chunk = try inputHandle.read(upToCount: 256 * 1024) ?? Data()
            if chunk.isEmpty { break }
            try handle.write(contentsOf: chunk)
        }

        let epilogue = "\r\n--\(boundary)--\r\n".data(using: .utf8)!
        try handle.write(contentsOf: epilogue)
    }
}
