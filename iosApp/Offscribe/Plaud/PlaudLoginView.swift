import Shared
import SwiftUI
import WebKit

/// Plaud's own sign-in page (web.plaud.ai) in a web view with a private, non-persistent data store. Offscribe reads
/// only the `pld_ut` cookie the site sets after the login (like plaude-archiver's LoginWindow, [PA]); nothing is
/// typed into or read from the page. Navigation stays on plaud.ai and the sign-in providers Plaud offers. When the
/// view goes away, its cookies go with the data store.
struct PlaudLoginView: UIViewRepresentable {
    let onToken: @MainActor (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onToken: onToken) }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.navigationDelegate = context.coordinator
        context.coordinator.start(view)
        if let url = URL(string: PlaudKeySetup.Companion.shared.LOGIN_URL) { view.load(URLRequest(url: url)) }
        return view
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    static func dismantleUIView(_ uiView: WKWebView, coordinator: Coordinator) {
        coordinator.stop()
    }

    @MainActor
    final class Coordinator: NSObject, WKNavigationDelegate {
        private let onToken: @MainActor (String) -> Void
        private weak var view: WKWebView?
        private var timer: Task<Void, Never>?
        private var delivered = false

        init(onToken: @escaping @MainActor (String) -> Void) {
            self.onToken = onToken
        }

        func start(_ view: WKWebView) {
            self.view = view
            timer = Task { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(for: .milliseconds(1500))
                    await self?.checkCookies()
                }
            }
        }

        func stop() {
            timer?.cancel()
            timer = nil
        }

        func checkCookies() async {
            guard !delivered, let store = view?.configuration.websiteDataStore.httpCookieStore else { return }
            let cookies = await store.allCookies()
            guard !delivered,
                  let token = cookies.first(where: { $0.name == PlaudKeySetup.Companion.shared.TOKEN_COOKIE && !$0.value.isEmpty })?.value
            else { return }
            delivered = true
            stop()
            onToken(token)
        }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction) async -> WKNavigationActionPolicy {
            guard let url = navigationAction.request.url?.absoluteString else { return .cancel }
            return Self.isAllowed(url) ? .allow : .cancel
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            Task { await checkCookies() }
        }

        /// plaud.ai plus the sign-in providers its page links to; Google may refuse embedded views, e-mail login works.
        nonisolated static func isAllowed(_ url: String) -> Bool {
            PlaudKeySetup.Companion.shared.isAllowedUrl(url: url)
                || url.hasPrefix("https://accounts.google.com/")
                || url.hasPrefix("https://appleid.apple.com/")
                || url == "about:blank"
        }
    }
}
