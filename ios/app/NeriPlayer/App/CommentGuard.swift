import NeriCore
import WebKit

/// 网易云发评论、点赞和收藏歌单要带一段校验码，只有官网自己的脚本算得出来。
/// 用到时在后台开一个网页，照官网的步骤取一段，取完就关掉
final class CommentGuard: NSObject, NeteaseGuard {
    /// 歌单和评论的浏览器身份不同，各开各的网页，歌单那边卡住时评论不用跟着等
    private var pages: [String: WatchPage] = [:]
    /// 一段校验码只能用一次，同时要好几段时排队取，同一种身份一次只开一个网页
    private var waiting: [(userAgent: String?, done: (String?) -> Void)] = []

    nonisolated func token(userAgent: String?, done: @escaping (String?) -> Void) {
        nonisolated(unsafe) let done = done
        Task { @MainActor [weak self] in
            guard let self else { return done(nil) }
            waiting.append((userAgent, done))
            next()
        }
    }

    private func next() {
        guard let free = waiting.firstIndex(where: { pages[$0.userAgent ?? ""] == nil }) else { return }
        let (userAgent, done) = waiting.remove(at: free)
        let key = userAgent ?? ""
        pages[key] = WatchPage(userAgent: userAgent) { [weak self] value in
            self?.pages[key] = nil
            done(value)
            self?.next()
        }
    }
}

private final class WatchPage: NSObject, WKNavigationDelegate, WKScriptMessageHandler {
    private static let name = "neri"
    /// 官网评论用的产品编号和业务编号，和安卓一样
    private static let script = """
    (function() {
      function send(value) { window.webkit.messageHandlers.neri.postMessage(value || ''); }
      var tag = document.createElement('script');
      tag.src = 'https://acstatic-dun.126.net/tool.min.js';
      tag.onerror = function() { send(''); };
      tag.onload = function() {
        try {
          initWatchman({ productNumber: 'YD00000558929251', onload: function(instance) {
            instance.getToken('bd5d2f973ef74cd2a61325a412ae54d9', send);
          }, onerror: function() { send(''); } });
        } catch (error) { send(''); }
      };
      document.head.appendChild(tag);
    })();
    """

    private let view: WKWebView
    private var done: ((String?) -> Void)?
    private var deadline: Task<Void, Never>?

    init(userAgent: String?, done: @escaping (String?) -> Void) {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.websiteDataStore.proxyConfigurations = NetworkRoute.proxies
        view = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 640), configuration: configuration)
        self.done = done
        super.init()
        view.customUserAgent = userAgent
        view.navigationDelegate = self
        configuration.userContentController.add(self, name: Self.name)
        view.load(URLRequest(url: URL(string: "https://music.163.com/")!))
        deadline = Task { [weak self] in
            try? await Task.sleep(for: .seconds(30))
            if !Task.isCancelled { self?.finish(nil) }
        }
    }

    func finish(_ token: String?) {
        guard let done else { return }
        self.done = nil
        deadline?.cancel()
        view.stopLoading()
        view.configuration.userContentController.removeScriptMessageHandler(forName: Self.name)
        AppLog.app.info("comment check: \(token == nil ? "none" : "ready", privacy: .public)")
        done(token)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { webView.evaluateJavaScript(Self.script) }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: any Error) { finish(nil) }

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        let token = message.body as? String ?? ""
        finish(token.isEmpty ? nil : token)
    }
}
