import SwiftUI
import UIKit
import WebKit

struct WebWrapperView: View {
    let serverUrl: String
    @AppStorage("last_web_version") private var lastWebVersion: String = ""

    @State private var reloadToken = UUID()
    @State private var availableUpdateVersion: String?
    @State private var isLoading = true
    @State private var loadError: String?
    @State private var shareFileURL: URL?

    private let cyan = Color(red: 0.220, green: 0.741, blue: 0.973)
    private let emerald = Color(red: 0.063, green: 0.725, blue: 0.506)

    var body: some View {
        VStack(spacing: 0) {
            if let newVer = availableUpdateVersion {
                HStack(spacing: 10) {
                    Image(systemName: "arrow.triangle.2.circlepath.circle.fill")
                        .foregroundColor(cyan)
                    Text("يتوفر تحديث جديد للويب (\(newVer))")
                        .font(.caption.weight(.semibold))
                        .foregroundColor(.white)
                    Spacer()
                    Button("حدّث الآن") {
                        lastWebVersion = newVer
                        availableUpdateVersion = nil
                        reloadToken = UUID()
                    }
                    .font(.caption.bold())
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(emerald)
                    .foregroundColor(.black)
                    .cornerRadius(8)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 9)
                .background(Color(red: 0.08, green: 0.14, blue: 0.24))
            }

            ZStack {
                PureShrinkWebView(
                    urlString: cleanBaseUrl,
                    reloadToken: reloadToken,
                    isLoading: $isLoading,
                    loadError: $loadError,
                    onNativeSave: { fileURL in
                        shareFileURL = fileURL
                    }
                )

                if isLoading {
                    ProgressView("جاري تحميل النسخة الحية...")
                        .padding(16)
                        .background(.ultraThinMaterial)
                        .cornerRadius(12)
                }

                if let err = loadError {
                    VStack(spacing: 12) {
                        Image(systemName: "wifi.exclamationmark")
                            .font(.largeTitle)
                            .foregroundColor(.orange)
                        Text("تعذر فتح نسخة الويب")
                            .font(.headline)
                        Text(err)
                            .font(.caption)
                            .foregroundColor(.secondary)
                            .multilineTextAlignment(.center)
                        Button("إعادة المحاولة") {
                            loadError = nil
                            reloadToken = UUID()
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(emerald)
                    }
                    .padding(24)
                    .background(Color(red: 0.075, green: 0.106, blue: 0.180))
                    .cornerRadius(16)
                    .padding()
                }
            }
        }
        .task(id: serverUrl) {
            await checkWebVersion()
        }
        .sheet(item: Binding(
            get: { shareFileURL.map { IdentifiableURL(url: $0) } },
            set: { if $0 == nil { shareFileURL = nil } }
        )) { item in
            ActivityShareSheet(activityItems: [item.url])
        }
    }

    private var cleanBaseUrl: String {
        serverUrl.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    }

    func checkWebVersion() async {
        guard let url = URL(string: "\(cleanBaseUrl)/api/version?t=\(Int(Date().timeIntervalSince1970))") else {
            return
        }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalAndRemoteCacheData, timeoutInterval: 10)
        req.setValue("no-cache", forHTTPHeaderField: "Cache-Control")
        do {
            let (data, resp) = try await URLSession.shared.data(for: req)
            guard let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode) else { return }
            if let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let remoteVer = json["version"] as? String {
                if lastWebVersion.isEmpty {
                    lastWebVersion = remoteVer
                } else if remoteVer != lastWebVersion {
                    availableUpdateVersion = remoteVer
                }
            }
        } catch {
            // Ignore silent check errors when offline
        }
    }
}

private struct IdentifiableURL: Identifiable {
    let id = UUID()
    let url: URL
}

private struct ActivityShareSheet: UIViewControllerRepresentable {
    let activityItems: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: activityItems, applicationActivities: nil)
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

private struct PureShrinkWebView: UIViewRepresentable {
    let urlString: String
    let reloadToken: UUID
    @Binding var isLoading: Bool
    @Binding var loadError: String?
    let onNativeSave: (URL) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(isLoading: $isLoading, loadError: $loadError, onNativeSave: onNativeSave)
    }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.websiteDataStore = .nonPersistent()
        config.userContentController.add(context.coordinator, name: "nativeSave")

        let webView = WKWebView(frame: .zero, configuration: config)
        webView.navigationDelegate = context.coordinator
        webView.isOpaque = false
        webView.backgroundColor = UIColor(red: 0.035, green: 0.055, blue: 0.102, alpha: 1.0)
        webView.scrollView.backgroundColor = webView.backgroundColor
        context.coordinator.lastToken = reloadToken
        context.coordinator.load(urlString: urlString, in: webView)
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {
        if context.coordinator.lastToken != reloadToken || context.coordinator.lastUrl != urlString {
            context.coordinator.lastToken = reloadToken
            context.coordinator.load(urlString: urlString, in: uiView)
        }
    }

    final class Coordinator: NSObject, WKNavigationDelegate, WKScriptMessageHandler {
        @Binding var isLoading: Bool
        @Binding var loadError: String?
        let onNativeSave: (URL) -> Void
        var lastToken = UUID()
        var lastUrl = ""

        init(
            isLoading: Binding<Bool>,
            loadError: Binding<String?>,
            onNativeSave: @escaping (URL) -> Void
        ) {
            _isLoading = isLoading
            _loadError = loadError
            self.onNativeSave = onNativeSave
        }

        func load(urlString: String, in webView: WKWebView) {
            lastUrl = urlString
            guard let url = URL(string: "\(urlString)/?v=\(Int(Date().timeIntervalSince1970))") else {
                loadError = "رابط السيرفر غير صالح: \(urlString)"
                isLoading = false
                return
            }
            isLoading = true
            loadError = nil
            let request = URLRequest(
                url: url,
                cachePolicy: .reloadIgnoringLocalAndRemoteCacheData,
                timeoutInterval: 20
            )
            webView.load(request)
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            isLoading = false
            loadError = nil
        }

        func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
            isLoading = false
            loadError = error.localizedDescription
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
            isLoading = false
            loadError = error.localizedDescription
        }

        func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
            guard message.name == "nativeSave",
                  let body = message.body as? [String: Any],
                  let filename = body["filename"] as? String,
                  let dataUrl = body["dataUrl"] as? String,
                  let commaIdx = dataUrl.firstIndex(of: ",") else {
                return
            }
            let base64Str = String(dataUrl[dataUrl.index(after: commaIdx)...])
            guard let data = Data(base64Encoded: base64Str) else { return }
            let dest = FileManager.default.temporaryDirectory.appendingPathComponent(filename)
            do {
                try data.write(to: dest, options: .atomic)
                DispatchQueue.main.async {
                    self.onNativeSave(dest)
                }
            } catch {
                // Ignore write error
            }
        }
    }
}
