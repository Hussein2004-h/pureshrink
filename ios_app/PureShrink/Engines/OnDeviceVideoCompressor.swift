import AVFoundation
import Foundation

final class OnDeviceVideoCompressor {

    func compress(
        inputURL: URL,
        originalName: String,
        qualityMode: QualityMode,
        onProgress: @escaping @Sendable (Double, String) -> Void
    ) async throws -> CompressionResult {
        let start = Date()
        let outDir = try FileSizeFormatter.outputDirectory()
        let outName = FileSizeFormatter.compressedFileName(from: originalName, ext: "mp4")
        let outputURL = outDir.appendingPathComponent("\(UUID().uuidString)_\(outName)")

        let origSize = FileSizeFormatter.fileSize(at: inputURL)
        let asset = AVURLAsset(url: inputURL)

        onProgress(0.05, "جاري تحليل مسارات الفيديو...")

        let engineUsed: String
        if qualityMode == .trueLossless {
            onProgress(0.15, "إعادة تغليف الفيديو بدون إعادة ترميز...")
            try await exportWithPreset(
                asset: asset,
                preset: AVAssetExportPresetPassthrough,
                outputURL: outputURL,
                onProgress: onProgress
            )
            engineUsed = "ios-avfoundation-passthrough"
        } else {
            do {
                let ratio = (qualityMode == .ultraHevc) ? 0.34 : 0.46
                try await transcodeHEVC(
                    asset: asset,
                    outputURL: outputURL,
                    bitrateRatio: ratio,
                    onProgress: onProgress
                )
                engineUsed = "ios-videotoolbox-hevc"
            } catch {
                if FileManager.default.fileExists(atPath: outputURL.path) {
                    try? FileManager.default.removeItem(at: outputURL)
                }
                onProgress(0.15, "التحويل عبر محرك التصدير القياسي...")
                let fallbackPreset = AVAssetExportSession.allExportPresets().contains(AVAssetExportPresetHEVCHighestQuality)
                    ? AVAssetExportPresetHEVCHighestQuality
                    : AVAssetExportPresetHighestQuality
                try await exportWithPreset(
                    asset: asset,
                    preset: fallbackPreset,
                    outputURL: outputURL,
                    onProgress: onProgress
                )
                engineUsed = "ios-avexport-fallback"
            }
        }

        let compSize = FileSizeFormatter.fileSize(at: outputURL)
        let alreadyOptimized = compSize <= 0 || compSize >= origSize

        let finalURL: URL
        let finalSize: Int64
        if alreadyOptimized {
            try? FileManager.default.removeItem(at: outputURL)
            let copyURL = outDir.appendingPathComponent("\(UUID().uuidString)_\(outName)")
            try FileManager.default.copyItem(at: inputURL, to: copyURL)
            finalURL = copyURL
            finalSize = origSize
        } else {
            finalURL = outputURL
            finalSize = compSize
        }

        let savedPct: Double = (!alreadyOptimized && origSize > 0)
            ? Double(origSize - finalSize) / Double(origSize) * 100.0
            : 0.0

        onProgress(1.0, "اكتمل الضغط!")

        return CompressionResult(
            outputURL: finalURL,
            outputFileName: outName,
            kind: .video,
            originalSizeBytes: origSize,
            compressedSizeBytes: finalSize,
            savedPercent: savedPct,
            alreadyOptimized: alreadyOptimized,
            engineUsed: engineUsed,
            durationSeconds: Date().timeIntervalSince(start)
        )
    }

    private func exportWithPreset(
        asset: AVURLAsset,
        preset: String,
        outputURL: URL,
        onProgress: @escaping @Sendable (Double, String) -> Void
    ) async throws {
        guard let session = AVAssetExportSession(asset: asset, presetName: preset) else {
            throw NSError(domain: "PureShrink", code: -1, userInfo: [NSLocalizedDescriptionKey: "تعذر تهيئة مصدر الفيديو"])
        }
        session.outputURL = outputURL
        session.outputFileType = .mp4
        session.shouldOptimizeForNetworkUse = true

        let pollTask = Task {
            while !Task.isCancelled {
                let p = Double(session.progress)
                onProgress(0.15 + p * 0.82, "جاري معالجة الفيديو (\(Int(p * 100))%)...")
                try? await Task.sleep(nanoseconds: 250_000_000)
            }
        }

        await session.export()
        pollTask.cancel()

        if session.status != .completed {
            throw session.error ?? NSError(domain: "PureShrink", code: -2, userInfo: [NSLocalizedDescriptionKey: "فشل تصدير الفيديو"])
        }
    }

    private func transcodeHEVC(
        asset: AVURLAsset,
        outputURL: URL,
        bitrateRatio: Double,
        onProgress: @escaping @Sendable (Double, String) -> Void
    ) async throws {
        let videoTracks = try await asset.loadTracks(withMediaType: .video)
        guard let videoTrack = videoTracks.first else {
            throw NSError(domain: "PureShrink", code: -3, userInfo: [NSLocalizedDescriptionKey: "الملف لا يحتوي على مسار فيديو"])
        }

        let audioTracks = try await asset.loadTracks(withMediaType: .audio)
        let naturalSize = try await videoTrack.load(.naturalSize)
        let preferredTransform = try await videoTrack.load(.preferredTransform)
        let estimatedBitrate = try await videoTrack.load(.estimatedDataRate)
        let duration = try await asset.load(.duration)
        let durationSeconds = max(CMTimeGetSeconds(duration), 0.1)

        let reader = try AVAssetReader(asset: asset)
        let writer = try AVAssetWriter(outputURL: outputURL, fileType: .mp4)
        writer.shouldOptimizeForNetworkUse = true

        // Video reader output (BGRA/YUV uncompressed frames for hardware HEVC encoder)
        let videoReaderSettings: [String: Any] = [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
        ]
        let videoReaderOutput = AVAssetReaderTrackOutput(track: videoTrack, outputSettings: videoReaderSettings)
        videoReaderOutput.alwaysCopiesSampleData = false
        guard reader.canAdd(videoReaderOutput) else {
            throw NSError(domain: "PureShrink", code: -4, userInfo: [NSLocalizedDescriptionKey: "تعذر قراءة مسار الفيديو"])
        }
        reader.add(videoReaderOutput)

        let sourceBps = Double(estimatedBitrate)
        let targetBps: Int
        if sourceBps > 1_800_000 {
            targetBps = max(Int(sourceBps * bitrateRatio), 1_400_000)
        } else {
            targetBps = max(Int(sourceBps * 0.85), 900_000)
        }

        let videoWriterSettings: [String: Any] = [
            AVVideoCodecKey: AVVideoCodecType.hevc,
            AVVideoWidthKey: Int(abs(naturalSize.width)),
            AVVideoHeightKey: Int(abs(naturalSize.height)),
            AVVideoCompressionPropertiesKey: [
                AVVideoAverageBitRateKey: targetBps
            ]
        ]

        let videoWriterInput = AVAssetWriterInput(mediaType: .video, outputSettings: videoWriterSettings)
        videoWriterInput.expectsMediaDataInRealTime = false
        videoWriterInput.transform = preferredTransform
        guard writer.canAdd(videoWriterInput) else {
            throw NSError(domain: "PureShrink", code: -5, userInfo: [NSLocalizedDescriptionKey: "ترميز HEVC غير مدعوم لهذا التنسيق"])
        }
        writer.add(videoWriterInput)

        // Audio passthrough (lossless copy of audio track)
        var audioReaderOutput: AVAssetReaderTrackOutput?
        var audioWriterInput: AVAssetWriterInput?
        if let audioTrack = audioTracks.first {
            let aOut = AVAssetReaderTrackOutput(track: audioTrack, outputSettings: nil)
            aOut.alwaysCopiesSampleData = false
            let aIn = AVAssetWriterInput(mediaType: .audio, outputSettings: nil)
            aIn.expectsMediaDataInRealTime = false
            if reader.canAdd(aOut) && writer.canAdd(aIn) {
                reader.add(aOut)
                writer.add(aIn)
                audioReaderOutput = aOut
                audioWriterInput = aIn
            }
        }

        guard reader.startReading() else {
            throw reader.error ?? NSError(domain: "PureShrink", code: -6, userInfo: [NSLocalizedDescriptionKey: "فشل بدء قراءة الفيديو"])
        }
        guard writer.startWriting() else {
            throw writer.error ?? NSError(domain: "PureShrink", code: -7, userInfo: [NSLocalizedDescriptionKey: "فشل بدء كتابة الفيديو"])
        }
        writer.startSession(atSourceTime: .zero)

        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            let videoQueue = DispatchQueue(label: "com.pureshrink.videoQueue")
            let audioQueue = DispatchQueue(label: "com.pureshrink.audioQueue")
            let group = DispatchGroup()

            group.enter()
            videoWriterInput.requestMediaDataWhenReady(on: videoQueue) {
                while videoWriterInput.isReadyForMoreMediaData {
                    if let sample = videoReaderOutput.copyNextSampleBuffer() {
                        let pts = CMTimeGetSeconds(CMSampleBufferGetPresentationTimeStamp(sample))
                        let ratio = min(max(pts / durationSeconds, 0.0), 0.99)
                        onProgress(0.10 + ratio * 0.86, "جاري ضغط الفيديو HEVC (\(Int(ratio * 100))%)...")
                        videoWriterInput.append(sample)
                    } else {
                        videoWriterInput.markAsFinished()
                        group.leave()
                        break
                    }
                }
            }

            if let aOut = audioReaderOutput, let aIn = audioWriterInput {
                group.enter()
                aIn.requestMediaDataWhenReady(on: audioQueue) {
                    while aIn.isReadyForMoreMediaData {
                        if let sample = aOut.copyNextSampleBuffer() {
                            aIn.append(sample)
                        } else {
                            aIn.markAsFinished()
                            group.leave()
                            break
                        }
                    }
                }
            }

            group.notify(queue: DispatchQueue.global(qos: .userInitiated)) {
                if reader.status == .failed {
                    writer.cancelWriting()
                    continuation.resume(throwing: reader.error ?? NSError(domain: "PureShrink", code: -8))
                    return
                }
                writer.finishWriting {
                    if writer.status == .completed {
                        continuation.resume()
                    } else {
                        continuation.resume(throwing: writer.error ?? NSError(domain: "PureShrink", code: -9))
                    }
                }
            }
        }
    }
}
