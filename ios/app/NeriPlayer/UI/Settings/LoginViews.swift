import NeriCore
import SwiftUI
import WebKit

enum LoginSite: String, Identifiable {
    case netease, bilibili, youtube
    var id: String { rawValue }

    var platform: Platform {
        switch self {
        case .netease: .netease
        case .bilibili: .bilibili
        case .youtube: .youtube
        }
    }

    var url: URL {
        switch self {
        case .netease: URL(string: "https://music.163.com/m/login")!
        case .bilibili: URL(string: "https://passport.bilibili.com/login")!
        case .youtube: URL(string: "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F")!
        }
    }

    init?(_ platform: Platform) {
        switch platform {
        case .netease: self = .netease
        case .bilibili: self = .bilibili
        case .youtube: self = .youtube
        default: return nil
        }
    }

    var domain: String {
        switch self {
        case .netease: "163.com"
        case .bilibili: "bilibili.com"
        case .youtube: "youtube.com"
        }
    }

    /// 出现这个 Cookie 就说明登录成功了
    var sessionCookie: String {
        switch self {
        case .netease: "MUSIC_U"
        case .bilibili: "SESSDATA"
        case .youtube: "SAPISID"
        }
    }

    var title: LocalizedStringKey {
        switch self {
        case .netease: "登录网易云音乐"
        case .bilibili: "登录哔哩哔哩"
        case .youtube: "登录 YouTube Music"
        }
    }

    var ways: [LoginWay] {
        switch self {
        case .netease: [.web, .code, .phone, .paste]
        case .bilibili: [.web, .code, .paste]
        case .youtube: [.web, .paste]
        }
    }
}

enum LoginWay: String {
    case web, code, phone, paste

    var title: LocalizedStringKey {
        switch self {
        case .web: "网页"
        case .code: "扫码"
        case .phone: "手机号"
        case .paste: "粘贴 Cookie"
        }
    }
}

/// 登录一个平台。几种办法随时可以换，登录成功自己收起
struct SignInSheet: View {
    let site: LoginSite
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var way: LoginWay
    @State private var isBusy = false

    init(site: LoginSite) {
        self.site = site
        // 平板旁边多半有手机，扫码最快；手机上只有一块屏幕，先开网页
        let prefersCode = UIDevice.current.userInterfaceIdiom == .pad && site.ways.contains(.code)
        _way = State(initialValue: prefersCode ? .code : .web)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("登录方式", selection: $way) { ForEach(site.ways, id: \.self) { Text($0.title).tag($0) } }
                    .pickerStyle(.segmented)
                    .padding(.horizontal, 20)
                    .padding(.vertical, 10)
                    .disabled(isBusy)
                switch way {
                case .web: WebLoginView(site: site, isBusy: $isBusy, onDone: welcome)
                case .code: QrLoginView(site: site, isBusy: $isBusy, onDone: welcome) { way = .web }
                case .phone: PhoneLoginView(isBusy: $isBusy, onDone: welcome) { way = .code }
                case .paste: PasteLoginView(site: site, isBusy: $isBusy, onDone: welcome)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .background(Color(.systemGroupedBackground))
            .navigationTitle(site.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
        }
        .interactiveDismissDisabled(isBusy)
        // 平板上网页是电脑版，默认的小窗口放不下
        .presentationSizing(.page)
        // 取消以后平台才回答的，不能再把账号换掉
        .onDisappear { app.core.abandonSignIn(platform: site.platform) }
    }

    private func welcome(_ info: AccountInfo) {
        app.show("欢迎，\(info.name)", symbol: "hand.wave")
        dismiss()
    }
}

/// 直接打开平台官方登录页，密码只输给平台；登录成功后取走会话 Cookie
private struct WebLoginView: View {
    let site: LoginSite
    @Binding var isBusy: Bool
    let onDone: (AccountInfo) -> Void
    @Environment(AppModel.self) private var app
    @State private var page = PageState.opening
    @State private var attempt = 0
    /// 网页里已经登录成功，只是向平台确认时出了错；留着 Cookie，重试不用再登录一遍
    @State private var unfinished: (cookies: [String: String], reason: ErrorKind)?

    var body: some View {
        LoginWebView(site: site, page: $page, onCookies: signIn)
            .id(attempt)
            .ignoresSafeArea(edges: .bottom)
            .safeAreaInset(edge: .bottom) {
                if let unfinished {
                    HStack(spacing: 12) {
                        Label(String(localized: unfinished.reason.text), systemImage: unfinished.reason.symbol).font(.subheadline)
                        Spacer(minLength: 0)
                        Button("重试") { signIn(unfinished.cookies) }.fontWeight(.semibold).oneLine()
                    }
                    .padding(16)
                    .background(.regularMaterial, in: .rect(cornerRadius: 16, style: .continuous))
                    .padding(12)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .overlay {
                if page == .failed {
                    FailureView(kind: .offline) {
                        page = .opening
                        attempt += 1
                    }
                    .background(Color(.systemGroupedBackground))
                } else if page == .opening || isBusy {
                    ProgressView(isBusy ? "正在登录…" : "正在打开登录页…").padding(24).background(.regularMaterial, in: .rect(cornerRadius: 16))
                }
            }
    }

    private func signIn(_ cookies: [String: String]) {
        guard !isBusy else { return }
        isBusy = true
        withAnimation(Motion.gentle) { unfinished = nil }
        Task {
            defer { isBusy = false }
            do {
                onDone(try await app.core.signIn(platform: site.platform, cookies: cookies))
            } catch {
                guard !error.isCancellation else { return }
                withAnimation(Motion.gentle) { unfinished = (cookies, error.kind) }
            }
        }
    }
}

private enum PageState { case opening, shown, failed }

private struct LoginWebView: UIViewRepresentable {
    let site: LoginSite
    @Binding var page: PageState
    let onCookies: ([String: String]) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        // 用完即弃的会话，退出登录后不会在网页里留着旧账号
        configuration.websiteDataStore = .nonPersistent()
        configuration.websiteDataStore.proxyConfigurations = NetworkRoute.proxies
        if site == .youtube {
            // 谷歌只认写全了名字的浏览器，系统网页控件默认的标识少一截
            configuration.applicationNameForUserAgent = "Version/18.0 Mobile/15E148 Safari/604.1"
            configuration.defaultWebpagePreferences.preferredContentMode = .mobile
        }
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.navigationDelegate = context.coordinator
        view.allowsBackForwardNavigationGestures = true
        configuration.websiteDataStore.httpCookieStore.add(context.coordinator)
        view.load(URLRequest(url: site.url))
        return view
    }

    func updateUIView(_ view: WKWebView, context: Context) {}

    static func dismantleUIView(_ view: WKWebView, coordinator: Coordinator) {
        view.configuration.websiteDataStore.httpCookieStore.remove(coordinator)
        view.stopLoading()
    }

    final class Coordinator: NSObject, WKNavigationDelegate, WKHTTPCookieStoreObserver {
        private let parent: LoginWebView
        /// 平台会连着写好几次 Cookie，同一个会话只提交一次
        private var submitted: String?
        /// 谷歌登录要跳好几个网站，回到音乐页时 Cookie 才写全
        private var isBack = false

        init(_ parent: LoginWebView) { self.parent = parent }

        func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) { parent.page = .shown }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            isBack = webView.url?.host() == "music.youtube.com"
            cookiesDidChange(in: webView.configuration.websiteDataStore.httpCookieStore)
        }

        func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: any Error) {
            // 已经在看的页面里跳转失败，留着原来那页；一开始就没打开才算失败
            if parent.page == .opening { parent.page = .failed }
        }

        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
            // 登录页会尝试拉起官方 App，留在网页里才拿得到登录结果
            guard let scheme = action.request.url?.scheme?.lowercased() else { return .cancel }
            return ["https", "http", "about", "data", "blob"].contains(scheme) ? .allow : .cancel
        }

        func cookiesDidChange(in store: WKHTTPCookieStore) {
            store.getAllCookies { [weak self] cookies in
                MainActor.assumeIsolated { self?.inspect(cookies, in: store) }
            }
        }

        private func inspect(_ cookies: [HTTPCookie], in store: WKHTTPCookieStore) {
            guard parent.site != .youtube || isBack else { return }
            guard let session = relevant(cookies)[parent.site.sessionCookie], !session.isEmpty, session != submitted else { return }
            submitted = session
            // 校验用的几个 Cookie 紧跟着才写入，等一下再重新读一遍，拿到完整的一份
            Task { [weak self] in
                try? await Task.sleep(for: .seconds(0.8))
                let latest = await store.allCookies()
                guard let self else { return }
                parent.onCookies(relevant(latest))
            }
        }

        private func relevant(_ cookies: [HTTPCookie]) -> [String: String] {
            let domain = parent.site.domain
            let own = cookies.filter { $0.domain == domain || $0.domain.hasSuffix("." + domain) }
            return Dictionary(own.map { ($0.name, $0.value) }, uniquingKeysWith: { $1 })
        }
    }
}
