import SwiftUI
import WebKit

struct DashboardWebView: UIViewRepresentable {
    let transport: BLETransport
    let isP4: Bool

    func makeCoordinator() -> Coordinator { Coordinator(transport: transport) }

    func makeUIView(context: Context) -> WKWebView {
        let controller = WKUserContentController()
        controller.add(context.coordinator, name: "bleFetch")
        controller.addUserScript(WKUserScript(
            source: Self.bridgeScript,
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true))
        let configuration = WKWebViewConfiguration()
        configuration.userContentController = controller
        let webView = WKWebView(frame: .zero, configuration: configuration)
        context.coordinator.webView = webView
        let resource = isP4 ? "p4_dashboard" : "dashboard"
        if let url = Bundle.main.url(forResource: resource, withExtension: "html") {
            webView.loadFileURL(url, allowingReadAccessTo: url.deletingLastPathComponent())
            context.coordinator.loadedP4 = isP4
        }
        return webView
    }

    func updateUIView(_ webView: WKWebView, context: Context) {
        guard context.coordinator.loadedP4 != isP4 else { return }
        let resource = isP4 ? "p4_dashboard" : "dashboard"
        guard let url = Bundle.main.url(forResource: resource, withExtension: "html") else { return }
        context.coordinator.loadedP4 = isP4
        webView.loadFileURL(url, allowingReadAccessTo: url.deletingLastPathComponent())
    }

    final class Coordinator: NSObject, WKScriptMessageHandler {
        let transport: BLETransport
        weak var webView: WKWebView?
        var loadedP4 = false

        init(transport: BLETransport) { self.transport = transport }

        func userContentController(_ userContentController: WKUserContentController,
                                   didReceive message: WKScriptMessage) {
            guard message.name == "bleFetch",
                  let object = message.body as? [String: Any],
                  let callbackID = object["id"] as? String,
                  let path = object["path"] as? String,
                  let method = object["method"] as? String,
                  path.hasPrefix("/api/") else { return }
            let body = Data((object["body"] as? String ?? "").utf8)
            Task { @MainActor in
                do {
                    let (status, data) = try await transport.request(
                        method: method, path: path, body: body)
                    resolve(callbackID, status: status, data: data, error: nil)
                } catch {
                    resolve(callbackID, status: 503, data: Data(),
                            error: error.localizedDescription)
                }
            }
        }

        private func resolve(_ id: String, status: Int, data: Data, error: String?) {
            let body64 = data.base64EncodedString()
            let error64 = Data((error ?? "").utf8).base64EncodedString()
            let script = "window.__t2canResolve('\(id)',\(status),'\(body64)','\(error64)')"
            webView?.evaluateJavaScript(script)
        }
    }

    private static let bridgeScript = #"""
    (() => {
      const pending = new Map();
      let lastRequest = Promise.resolve();
      let queued = 0;
      const decode = value => new TextDecoder().decode(Uint8Array.from(atob(value), c => c.charCodeAt(0)));
      window.__t2canResolve = (id, status, body64, error64) => {
        const item = pending.get(id); if (!item) return; pending.delete(id);
        const error = decode(error64);
        if (error) { item.reject(new TypeError(error)); return; }
        item.resolve(new Response(decode(body64), {status, headers:{'Content-Type':'application/json'}}));
      };
      const nativeFetch = window.fetch;
      window.fetch = (input, init = {}) => {
        const url = new URL(typeof input === 'string' ? input : input.url, location.href);
        if (!url.pathname.startsWith('/api/')) return nativeFetch(input, init);
        const id = `${Date.now()}-${Math.random()}`;
        const method = (init.method || (input.method ?? 'GET')).toUpperCase();
        let body = init.body ?? '';
        if (body instanceof URLSearchParams) body = body.toString();
        if (typeof body !== 'string') return Promise.reject(new TypeError('BLE 暂不支持此请求体'));
        if (queued >= 64) return Promise.reject(new TypeError('蓝牙请求队列已满'));
        queued++;
        const request = lastRequest.then(() => new Promise((resolve, reject) => {
          pending.set(id, {resolve, reject});
          window.webkit.messageHandlers.bleFetch.postMessage({id, method, path:url.pathname + url.search, body});
        }));
        lastRequest = request.catch(() => {}).finally(() => { queued--; });
        return request;
      };
    })();
    """#
}

