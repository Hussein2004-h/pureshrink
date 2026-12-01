import Photos
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

struct ContentView: View {
    @AppStorage("server_url") private var serverUrl: String = "http://10.109.171.177:8787"
    @AppStorage("use_live_web_mode") private var useLiveWebMode: Bool = true

    @State private var mediaKind: MediaKind = .video
    @State private var executionEngine: ExecutionEngine = .onDevice
    @State private var qualityMode: QualityMode = .visuallyLossless
    @State private var selectedFile: SelectedFileInfo?
    @State private var uiState: CompressionUiState = .idle

    @State private var showFileImporter = false
    @State private var selectedPhotoItem: PhotosPickerItem?
    @State private var showServerSheet = false
    @State private var activeTask: Task<Void, Never>?
    @State private var saveToastMessage: String?

    private let videoCompressor = OnDeviceVideoCompressor()
    private let pdfCompressor = OnDevicePdfCompressor()
    private let serverClient = ServerCompressionClient()

    private let bgDark = Color(red: 0.035, green: 0.055, blue: 0.102)
    private let cardDark = Color(red: 0.075, green: 0.106, blue: 0.180)
    private let cardBorder = Color(red: 0.137, green: 0.188, blue: 0.298)
    private let emerald = Color(red: 0.063, green: 0.725, blue: 0.506)
    private let cyan = Color(red: 0.220, green: 0.741, blue: 0.973)
    private let textMuted = Color(red: 0.580, green: 0.639, blue: 0.722)

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("الوضع", selection: $useLiveWebMode) {
                    Text("النسخة الحية (تحديث تلقائي)").tag(true)
                    Text("محلي (بدون إنترنت)").tag(false)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
                .background(bgDark)

                if useLiveWebMode {
                    WebWrapperView(serverUrl: serverUrl)
                } else {
                    ScrollView {
                        VStack(spacing: 16) {
                            mediaKindPicker
                            filePickerCard
                            engineSection
                            qualitySection
                            compressButton
                            statusSection
                        }
                        .padding(16)
                    }
                    .background(bgDark.ignoresSafeArea())
                }
            }
            .background(bgDark.ignoresSafeArea())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) {
                    HStack(spacing: 8) {
                        Image(systemName: "arrow.down.right.and.arrow.up.left")
                            .foregroundColor(emerald)
                            .font(.headline)
                        VStack(spacing: 1) {
                            Text("PureShrink")
                                .font(.headline.bold())
                            Text("ضغط هجين مع حفظ الجودة")
                                .font(.caption2)
                                .foregroundColor(textMuted)
                        }
                    }
                }
                ToolbarItem(placement: .topBarLeading) {
                    Button {
                        showServerSheet = true
                    } label: {
                        Image(systemName: "gearshape.fill")
                            .foregroundColor(cyan)
                    }
                }
            }
            .fileImporter(
                isPresented: $showFileImporter,
                allowedContentTypes: mediaKind == .video ? [.movie, .mpeg4Movie, .quickTimeMovie] : [.pdf],
                allowsMultipleSelection: false
            ) { result in
                handleFileImport(result)
            }
            .onChange(of: selectedPhotoItem) { newItem in
                guard let newItem else { return }
                Task { await loadVideoFromPhotos(newItem) }
            }
            .sheet(isPresented: $showServerSheet) {
                ServerSettingsSheet(serverUrl: $serverUrl, client: serverClient)
                    .environment(\.layoutDirection, .rightToLeft)
            }
            .alert("تنبيه", isPresented: Binding(
                get: { saveToastMessage != nil },
                set: { if !$0 { saveToastMessage = nil } }
            )) {
                Button("حسناً", role: .cancel) { saveToastMessage = nil }
            } message: {
                Text(saveToastMessage ?? "")
            }
        }
    }

    private var isRunning: Bool {
        if case .running = uiState { return true }
        return false
    }

    private var mediaKindPicker: some View {
        HStack(spacing: 10) {
            ForEach(MediaKind.allCases) { kind in
                let selected = mediaKind == kind
                Button {
                    guard !isRunning else { return }
                    if mediaKind != kind {
                        mediaKind = kind
                        selectedFile = nil
                        uiState = .idle
                        if kind == .pdf && qualityMode == .ultraHevc {
                            qualityMode = .visuallyLossless
                        }
                    }
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: kind == .video ? "video.fill" : "doc.richtext.fill")
                        Text(kind.labelAr).fontWeight(.semibold)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 13)
                    .foregroundColor(selected ? .white : textMuted)
                    .background(selected ? emerald.opacity(0.18) : cardDark)
                    .overlay(
                        RoundedRectangle(cornerRadius: 14)
                            .stroke(selected ? emerald : cardBorder, lineWidth: 1.5)
                    )
                    .cornerRadius(14)
                }
            }
        }
    }

    private var filePickerCard: some View {
        VStack(spacing: 10) {
            HStack(spacing: 12) {
                ZStack {
                    RoundedRectangle(cornerRadius: 12)
                        .fill(cyan.opacity(0.15))
                        .frame(width: 48, height: 48)
                    Image(systemName: "folder.fill")
                        .foregroundColor(cyan)
                        .font(.title3)
                }
                VStack(alignment: .leading, spacing: 3) {
                    Text(selectedFile?.name ?? "اختر \(mediaKind.labelAr) للضغط")
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(1)
                    Text(selectedFile.map { "الحجم الأصلي: \(FileSizeFormatter.format($0.sizeBytes))" } ?? "اختر من تطبيق الملفات أو ألبوم الصور")
                        .font(.caption)
                        .foregroundColor(textMuted)
                }
                Spacer()
            }

            HStack(spacing: 10) {
                Button {
                    showFileImporter = true
                } label: {
                    Label("من الملفات", systemImage: "folder")
                        .font(.caption.weight(.semibold))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .background(cyan.opacity(0.16))
                        .foregroundColor(cyan)
                        .cornerRadius(10)
                }
                .disabled(isRunning)

                if mediaKind == .video {
                    PhotosPicker(
                        selection: $selectedPhotoItem,
                        matching: .videos
                    ) {
                        Label("من ألبوم الصور", systemImage: "photo.on.rectangle")
                            .font(.caption.weight(.semibold))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .background(emerald.opacity(0.16))
                            .foregroundColor(emerald)
                            .cornerRadius(10)
                    }
                    .disabled(isRunning)
                }
            }
        }
        .padding(14)
        .background(cardDark)
        .overlay(
            RoundedRectangle(cornerRadius: 16)
                .stroke(selectedFile != nil ? cyan.opacity(0.55) : cardBorder, lineWidth: 1)
        )
        .cornerRadius(16)
    }

    private var engineSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("مكان المعالجة (الوضع الهجين)")
                .font(.caption.weight(.semibold))
                .foregroundColor(textMuted)

            ForEach(ExecutionEngine.allCases) { engine in
                let selected = executionEngine == engine
                let subtitle = engine == .serverHybrid ? "\(engine.subtitleAr)\nالسيرفر: \(serverUrl)" : engine.subtitleAr
                optionCard(
                    title: engine.labelAr,
                    subtitle: subtitle,
                    icon: engine == .onDevice ? "iphone" : "icloud.and.arrow.up",
                    selected: selected,
                    accent: cyan
                ) {
                    executionEngine = engine
                }
            }
        }
    }

    private var qualitySection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("مستوى الضغط والجودة")
                .font(.caption.weight(.semibold))
                .foregroundColor(textMuted)

            let modes = QualityMode.allCases.filter { mediaKind == .video || $0 != .ultraHevc }
            ForEach(modes) { mode in
                optionCard(
                    title: mode.labelAr,
                    subtitle: mode.descriptionAr,
                    icon: nil,
                    selected: qualityMode == mode,
                    accent: emerald
                ) {
                    qualityMode = mode
                }
            }
        }
    }

    private var compressButton: some View {
        Button {
            startCompression()
        } label: {
            HStack(spacing: 8) {
                Image(systemName: "arrow.down.circle.fill")
                Text(isRunning ? "جاري الضغط..." : "ابدأ الضغط الآن")
                    .fontWeight(.bold)
            }
            .frame(maxWidth: .infinity)
            .frame(height: 52)
            .background(selectedFile != nil && !isRunning ? emerald : Color.gray.opacity(0.25))
            .foregroundColor(selectedFile != nil && !isRunning ? Color.black : textMuted)
            .cornerRadius(14)
        }
        .disabled(selectedFile == nil || isRunning)
    }

    @ViewBuilder
    private var statusSection: some View {
        switch uiState {
        case .idle:
            EmptyView()
        case let .running(progress, message):
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text(message).font(.caption)
                    Spacer()
                    Text("\(Int(progress * 100))%")
                        .font(.caption.bold())
                        .foregroundColor(emerald)
                }
                ProgressView(value: progress, total: 1.0)
                    .tint(emerald)
                HStack {
                    Spacer()
                    Button("إلغاء", role: .destructive) {
                        activeTask?.cancel()
                        uiState = .idle
                    }
                    .font(.caption.weight(.semibold))
                }
            }
            .padding(14)
            .background(cardDark)
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(cardBorder, lineWidth: 1))
            .cornerRadius(14)

        case let .error(message):
            HStack(spacing: 10) {
                Image(systemName: "exclamationmark.triangle.fill")
                    .foregroundColor(.red)
                Text(message)
                    .font(.caption)
                    .foregroundColor(Color(red: 1.0, green: 0.8, blue: 0.8))
                Spacer()
            }
            .padding(14)
            .background(Color(red: 0.18, green: 0.08, blue: 0.10))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(Color.red.opacity(0.45), lineWidth: 1))
            .cornerRadius(14)

        case let .success(res):
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundColor(emerald)
                    Text(res.alreadyOptimized
                         ? "الملف مضغوط مسبقاً بأفضل حجم ممكن"
                         : String(format: "تم توفير %.1f%% من المساحة!", res.savedPercent))
                    .font(.headline.bold())
                }

                HStack {
                    statColumn("الحجم الأصلي", FileSizeFormatter.format(res.originalSizeBytes), .white)
                    Spacer()
                    statColumn("الحجم الجديد", FileSizeFormatter.format(res.compressedSizeBytes), emerald)
                    Spacer()
                    statColumn("الوقت", String(format: "%.1f ث", res.durationSeconds), .white)
                }

                Text("المحرك: \(res.engineUsed)")
                    .font(.caption2)
                    .foregroundColor(textMuted)

                HStack(spacing: 10) {
                    ShareLink(item: res.outputURL) {
                        Label("مشاركة / حفظ", systemImage: "square.and.arrow.up")
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .background(emerald.opacity(0.2))
                            .foregroundColor(emerald)
                            .cornerRadius(10)
                    }

                    if res.kind == .video {
                        Button {
                            saveVideoToPhotos(res.outputURL)
                        } label: {
                            Label("حفظ بالصور", systemImage: "photo.badge.plus")
                                .font(.subheadline.weight(.semibold))
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 10)
                                .background(cyan.opacity(0.18))
                                .foregroundColor(cyan)
                                .cornerRadius(10)
                        }
                    }
                }
            }
            .padding(16)
            .background(cardDark)
            .overlay(RoundedRectangle(cornerRadius: 16).stroke(emerald.opacity(0.75), lineWidth: 1.5))
            .cornerRadius(16)
        }
    }

    private func optionCard(
        title: String,
        subtitle: String,
        icon: String?,
        selected: Bool,
        accent: Color,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                if let icon {
                    Image(systemName: icon)
                        .foregroundColor(selected ? accent : textMuted)
                        .font(.title3)
                }
                VStack(alignment: .leading, spacing: 3) {
                    Text(title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(.white)
                    Text(subtitle)
                        .font(.caption)
                        .foregroundColor(textMuted)
                        .multilineTextAlignment(.leading)
                }
                Spacer()
            }
            .padding(13)
            .background(selected ? accent.opacity(0.12) : cardDark)
            .overlay(
                RoundedRectangle(cornerRadius: 14)
                    .stroke(selected ? accent : cardBorder, lineWidth: 1.2)
            )
            .cornerRadius(14)
        }
        .disabled(isRunning)
    }

    private func statColumn(_ label: String, _ value: String, _ color: Color) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption2).foregroundColor(textMuted)
            Text(value).font(.subheadline.bold()).foregroundColor(color)
        }
    }

    private func startCompression() {
        guard let file = selectedFile else { return }
        activeTask?.cancel()
        activeTask = Task {
            uiState = .running(progress: 0.02, message: "بدء العملية...")
            do {
                let result: CompressionResult
                if executionEngine == .serverHybrid {
                    result = try await serverClient.compress(
                        serverBaseUrl: serverUrl,
                        inputURL: file.localURL,
                        originalName: file.name,
                        kind: file.kind,
                        qualityMode: qualityMode
                    ) { p, msg in
                        Task { @MainActor in
                            uiState = .running(progress: p, message: msg)
                        }
                    }
                } else if file.kind == .video {
                    result = try await videoCompressor.compress(
                        inputURL: file.localURL,
                        originalName: file.name,
                        qualityMode: qualityMode
                    ) { p, msg in
                        Task { @MainActor in
                            uiState = .running(progress: p, message: msg)
                        }
                    }
                } else {
                    result = try await pdfCompressor.compress(
                        inputURL: file.localURL,
                        originalName: file.name,
                        qualityMode: qualityMode
                    ) { p, msg in
                        Task { @MainActor in
                            uiState = .running(progress: p, message: msg)
                        }
                    }
                }
                if !Task.isCancelled {
                    uiState = .success(result)
                }
            } catch {
                if !Task.isCancelled {
                    uiState = .error(error.localizedMessageIfAny)
                }
            }
        }
    }

    private func handleFileImport(_ result: Result<[URL], Error>) {
        switch result {
        case let .success(urls):
            guard let src = urls.first else { return }
            let accessed = src.startAccessingSecurityScopedResource()
            defer { if accessed { src.stopAccessingSecurityScopedResource() } }
            do {
                let dir = FileManager.default.temporaryDirectory.appendingPathComponent("PureShrinkInput", isDirectory: true)
                try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                let dest = dir.appendingPathComponent("\(UUID().uuidString)_\(src.lastPathComponent)")
                try FileManager.default.copyItem(at: src, to: dest)
                selectedFile = SelectedFileInfo(
                    localURL: dest,
                    name: src.lastPathComponent,
                    sizeBytes: FileSizeFormatter.fileSize(at: dest),
                    kind: mediaKind
                )
                uiState = .idle
            } catch {
                uiState = .error("تعذر نسخ الملف المختار: \(error.localizedDescription)")
            }
        case let .failure(err):
            uiState = .error(err.localizedDescription)
        }
    }

    private func loadVideoFromPhotos(_ item: PhotosPickerItem) async {
        do {
            guard let data = try await item.loadTransferable(type: Data.self) else {
                uiState = .error("تعذر تحميل الفيديو من ألبوم الصور")
                return
            }
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent("PureShrinkInput", isDirectory: true)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            let name = "video_\(Int(Date().timeIntervalSince1970)).mp4"
            let dest = dir.appendingPathComponent(name)
            try data.write(to: dest, options: .atomic)
            selectedFile = SelectedFileInfo(
                localURL: dest,
                name: name,
                sizeBytes: FileSizeFormatter.fileSize(at: dest),
                kind: .video
            )
            uiState = .idle
        } catch {
            uiState = .error("فشل استيراد الفيديو: \(error.localizedDescription)")
        }
    }

    private func saveVideoToPhotos(_ url: URL) {
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { status in
            guard status == .authorized || status == .limited else {
                DispatchQueue.main.async {
                    saveToastMessage = "يرجى السماح بصلاحية حفظ الفيديو في ألبوم الصور من الإعدادات."
                }
                return
            }
            PHPhotoLibrary.shared().performChanges({
                PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: url)
            }) { ok, err in
                DispatchQueue.main.async {
                    if ok {
                        saveToastMessage = "تم حفظ الفيديو المضغوط في ألبوم الصور بنجاح."
                    } else {
                        saveToastMessage = "فشل الحفظ: \(err?.localizedDescription ?? "خطأ غير معروف")"
                    }
                }
            }
        }
    }
}

private struct ServerSettingsSheet: View {
    @Binding var serverUrl: String
    let client: ServerCompressionClient
    @Environment(\.dismiss) private var dismiss

    @State private var draftUrl: String = ""
    @State private var testStatus: String?
    @State private var testing = false

    var body: some View {
        NavigationStack {
            Form {
                Section("عنوان سيرفر الكمبيوتر") {
                    Text("شغّل ملف run_server.bat على الكمبيوتر، ثم أدخل عنوان الـ IP الظاهر لك (على نفس شبكة Wi-Fi).")
                        .font(.caption)
                        .foregroundColor(.secondary)
                    TextField("http://192.168.1.100:8787", text: $draftUrl)
                        .keyboardType(.URL)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                }

                Section {
                    Button {
                        testing = true
                        testStatus = "جاري فحص الاتصال..."
                        Task {
                            let res = await client.testHealth(serverBaseUrl: draftUrl)
                            switch res {
                            case let .success(msg): testStatus = msg
                            case let .failure(err): testStatus = "فشل الاتصال: \(err.localizedDescription)"
                            }
                            testing = false
                        }
                    } label: {
                        Text("فحص الاتصال بالسيرفر")
                    }
                    .disabled(testing)

                    if let testStatus {
                        Text(testStatus)
                            .font(.caption)
                            .foregroundColor(testStatus.hasPrefix("متصل") ? .green : .red)
                    }
                }
            }
            .navigationTitle("إعدادات السيرفر")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("إلغاء") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("حفظ") {
                        serverUrl = draftUrl.trimmingCharacters(in: .whitespacesAndNewlines)
                            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
                        dismiss()
                    }
                }
            }
            .onAppear { draftUrl = serverUrl }
        }
    }
}

private extension Error {
    var localizedMessageIfAny: String {
        let msg = localizedDescription
        return msg.isEmpty ? "حدث خطأ غير متوقع" : msg
    }
}
