import NeriCore
import SwiftUI
import WebKit

private enum ModLoginWay: String {
    case web, form, code

    var title: LocalizedStringKey {
        switch self {
        case .web: "网页"
        case .form: "填写"
        case .code: "扫码"
        }
    }
}

struct ModSignInRequest: Identifiable { let id: String }

/// 登录模组音源。填表、网页和扫码由模组决定提供哪几种，都有时由用户挑
struct ModSignInSheet: View {
    let mod: ModInfo
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var way: ModLoginWay?
    @State private var isBusy = false
    @State private var failure: LocalizedStringResource?

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if let login = mod.login {
                    if ways(login).count > 1 {
                        Picker("登录方式", selection: .init(get: { chosen(login) }, set: { way = $0; failure = nil })) { ForEach(ways(login), id: \.self) { Text($0.title).tag($0) } }
                            .pickerStyle(.segmented).padding(.horizontal, 20).padding(.vertical, 10).disabled(isBusy)
                    }
                    switch chosen(login) {
                    case .web: ModWebLogin(mod: mod, isBusy: $isBusy, finish: finish)
                    case .form: ModFormLogin(mod: mod, login: login, isBusy: isBusy, failure: failure, submit: submit)
                    case .code: ModCodeLogin(mod: mod, onDone: welcome)
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .background(Color(.systemGroupedBackground))
            .overlay(alignment: .bottom) {
                if let failure, let login = mod.login, chosen(login) == .web {
                    Label(String(localized: failure), systemImage: "exclamationmark.triangle").font(.subheadline).foregroundStyle(.red).padding(14)
                        .background(.regularMaterial, in: .rect(cornerRadius: 14, style: .continuous)).padding(12)
                }
            }
            .navigationTitle("登录\(mod.login?.sourceName ?? mod.name)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() }.disabled(isBusy) } }
        }
        .interactiveDismissDisabled(isBusy)
        .presentationSizing(.page)
    }

    /// 一台手机扫不了自己屏幕上的码，所以扫码排在最后；平板旁边多半有手机，先给码
    private func ways(_ login: ModLogin) -> [ModLoginWay] {
        [login.webAddress != nil ? .web : nil, login.hasForm ? .form : nil, login.hasCode ? .code : nil].compactMap { $0 }
    }

    private func chosen(_ login: ModLogin) -> ModLoginWay { way ?? ways(login).first ?? .form }

    private func submit(_ values: [String: String]) { run { try await app.mods.core.logins.signIn(id: mod.id, values: values) } }

    private func finish(_ cookies: [String: String], _ url: String, _ agent: String) {
        run { try await app.mods.core.logins.finishWeb(id: mod.id, cookies: cookies, url: url, userAgent: agent) }
    }

    private func run(_ work: @escaping () async throws -> Void) {
        guard !isBusy else { return }
        isBusy = true
        failure = nil
        Task {
            defer { isBusy = false }
            do {
                try await work()
                welcome()
            } catch {
                guard !error.isCancellation else { return }
                failure = error.modTrouble.map(Self.explain) ?? error.kind.text
            }
        }
    }

    static func explain(_ trouble: ModTrouble) -> LocalizedStringResource { trouble.known ?? "登录失败：\(trouble.detail)" }

    private func welcome() {
        app.show("登录好了", symbol: "hand.wave")
        dismiss()
    }
}

private struct ModFormLogin: View {
    let mod: ModInfo
    let login: ModLogin
    let isBusy: Bool
    let failure: LocalizedStringResource?
    let submit: ([String: String]) -> Void
    /// 只放在内存里，密码不会写进系统保存的页面状态
    @State private var values: [String: String] = [:]

    var body: some View {
        Form {
            Section {
                ForEach(login.inputs, id: \.key) { input in
                    let text = Binding(get: { values[input.key] ?? "" }, set: { values[input.key] = $0 })
                    let prompt = Text(verbatim: input.placeholder.isEmpty ? input.title : input.placeholder)
                    if input.kind == "password" {
                        SecureField(text: text, prompt: prompt) { Text(verbatim: input.title) }.textContentType(.password)
                    } else {
                        TextField(text: text, prompt: prompt) { Text(verbatim: input.title) }.keyboardType(input.kind == "server" ? .URL : .default)
                    }
                }
            } header: { if !login.hint.isEmpty { Text(verbatim: login.hint).textCase(nil) } } footer: {
                Text("你填写的内容会直接交给模组「\(mod.name)」，请确认你信任它的作者")
            }
            if let failure { Label(String(localized: failure), systemImage: "exclamationmark.triangle").foregroundStyle(.red) }
            Section {
                Button {
                    // 没填的也要交出去，脚本里读到的才是空字符串
                    submit(Dictionary(uniqueKeysWithValues: login.inputs.map { ($0.key, values[$0.key] ?? "") }))
                } label: {
                    HStack {
                        Text(isBusy ? "正在登录…" : "登录").fontWeight(.semibold)
                        if isBusy { ProgressView().padding(.leading, 6) }
                    }
                    .frame(maxWidth: .infinity)
                }
                .disabled(isBusy)
            }
        }
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
    }
}

private struct ModCodeLogin: View {
    let mod: ModInfo
    let onDone: () -> Void
    @Environment(AppModel.self) private var app
    @State private var state: ModCodeState?
    @State private var picture: UIImage?

    var body: some View {
        ScrollView {
            VStack(spacing: 20) {
                ZStack {
                    RoundedRectangle(cornerRadius: 28, style: .continuous).fill(.white)
                    if let picture {
                        Image(uiImage: picture).interpolation(.none).resizable().padding(22).opacity(state?.stage == .waiting ? 1 : 0.2).accessibilityLabel("登录二维码")
                    } else if state?.stage != .failed { ProgressView().controlSize(.large).tint(.gray) }
                }
                .frame(width: 248, height: 248)
                status.font(.headline).multilineTextAlignment(.center)
                if let hint = state?.hint, !hint.isEmpty { Text(verbatim: hint).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center) }
                if state?.stage == .expired || state?.stage == .failed {
                    Button("换一张", systemImage: "arrow.clockwise", action: begin).buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
                }
                Text("登录以后，模组「\(mod.name)」可以使用你的账号，请确认你信任它的作者").font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
            .padding(26)
            .frame(maxWidth: 460)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .onAppear(perform: begin)
        .onDisappear { app.mods.core.logins.stopCode() }
    }

    private var status: Text {
        switch state?.stage {
        case .waiting: Text("用对应的手机应用扫码")
        case .scanned: Text("已扫码，请在手机上确认")
        case .expired: Text("二维码已过期")
        case .done: Text("马上就好")
        case .failed: Text(state?.trouble.map(ModSignInSheet.explain) ?? ErrorKind.unknown.text)
        default: Text("正在生成二维码…")
        }
    }

    private func begin() {
        state = nil
        picture = nil
        app.mods.core.logins.showCode(id: mod.id) { next in
            MainActor.assumeIsolated {
                if next.text != state?.text, !next.text.isEmpty { picture = QrPicture.draw(next.text) }
                withAnimation(Motion.gentle) { state = next }
                if next.stage == .done { onDone() }
            }
        }
    }
}

/// 模组给的登录网页。标题下面一直写着正在看哪个网站，账号密码只有那个网站看得到
private struct ModWebLogin: View {
    let mod: ModInfo
    @Binding var isBusy: Bool
    let finish: ([String: String], String, String) -> Void
    @Environment(AppModel.self) private var app
    @State private var host = ""
    @State private var reader: ModWebReader?
    /// 登录页一开始就没有打开
    @State private var failure: ErrorKind?

    var body: some View {
        if let page = app.mods.core.logins.webPage(id: mod.id) {
            VStack(spacing: 0) {
                VStack(spacing: 4) {
                    Label { Text(verbatim: host.isEmpty ? page.url : host).lineLimit(1).truncationMode(.head) } icon: { Image(systemName: "lock") }.font(.footnote.weight(.medium))
                    Text(page.finishesByItself ? "在打开的网页上登录，完成后会自动回到这里" : "在打开的网页上登录，完成后点右上角的「完成」").font(.caption).foregroundStyle(.secondary)
                    Text("登录以后，模组「\(mod.name)」可以使用你的账号，请确认你信任它的作者").font(.caption).foregroundStyle(.secondary)
                }
                .multilineTextAlignment(.center)
                .padding(.horizontal, 20)
                .padding(.vertical, 8)
                ModWebView(page: page, host: $host, reader: $reader, finish: finish, trouble: show).ignoresSafeArea(edges: .bottom)
                    .overlay {
                        if let failure {
                            FailureView(kind: failure) {
                                self.failure = nil
                                reader?.reload()
                            }
                            .background(Color(.systemGroupedBackground))
                        }
                    }
            }
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    if isBusy { ProgressView() } else {
                        Button("完成") {
                            Task { if await reader?.deliver() != true { app.show("还没有读到登录信息，登录好以后再点完成", symbol: "person.crop.circle.badge.exclamationmark") } }
                        }
                    }
                }
            }
            // 交上去没有成功，网页里再登录一次时还要接着自动交
            .onChange(of: isBusy) { if !isBusy { reader?.reopen() } }
        } else {
            ContentUnavailableView("模组没有声明要访问这个登录页，或者你没有允许它联网", systemImage: "globe")
        }
    }

    /// 已经打开过网页时原来那一页还在，只提示一下
    private func show(_ kind: ErrorKind, _ isBlank: Bool) {
        if isBlank { failure = kind } else { app.show(kind.text, symbol: kind.symbol) }
    }
}

private struct ModWebView: UIViewRepresentable {
    let page: ModWebPage
    @Binding var host: String
    @Binding var reader: ModWebReader?
    let finish: ([String: String], String, String) -> Void
    let trouble: (ErrorKind, Bool) -> Void

    func makeCoordinator() -> ModWebReader { ModWebReader(page: page, finish: finish, trouble: trouble) { host = $0 } }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        // 用完即弃，上一个模组留下的登录状态不会带进来，这一次的也不会留下
        configuration.websiteDataStore = .nonPersistent()
        // 不少网站看到内嵌浏览器的标记就不让登录
        configuration.applicationNameForUserAgent = "Version/18.0 Mobile/15E148 Safari/604.1"
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.navigationDelegate = context.coordinator
        view.allowsBackForwardNavigationGestures = true
        let coordinator = context.coordinator
        coordinator.view = view
        Task {
            reader = coordinator
            await coordinator.open()
        }
        return view
    }

    func updateUIView(_ view: WKWebView, context: Context) {}

    static func dismantleUIView(_ view: WKWebView, coordinator: ModWebReader) {
        coordinator.stop()
        view.stopLoading()
    }
}

/// 看着网页走，凑齐 Cookie 就交出去。能打开哪些网址、哪些 Cookie 能交给模组，都由核心里和安卓同一套规则决定
final class ModWebReader: NSObject, WKNavigationDelegate, WKHTTPCookieStoreObserver {
    fileprivate weak var view: WKWebView?
    private let page: ModWebPage
    private let finish: ([String: String], String, String) -> Void
    private let trouble: (ErrorKind, Bool) -> Void
    private let onHost: (String) -> Void
    private var visited: [String] = []
    /// 一个地址只换一次，网站非要跳回明文时停在原来的网页，不会来回跳
    private var secured: Set<String> = []
    private var isDelivered = false
    /// 最近一次交上去的登录信息，和没有登录成功的那一份。没换新的、网页也没有往前走，再交一遍还是不行
    private var sent: [String: String] = [:]
    private var refused: [String: String]?

    init(page: ModWebPage, finish: @escaping ([String: String], String, String) -> Void, trouble: @escaping (ErrorKind, Bool) -> Void, onHost: @escaping (String) -> Void) {
        self.page = page
        self.finish = finish
        self.trouble = trouble
        self.onHost = onHost
    }

    fileprivate func open() async {
        guard let view, let url = URL(string: page.url) else { return }
        if !page.mayUseLocalNetwork, let rules = await Self.localRules() { view.configuration.userContentController.add(rules) }
        view.configuration.websiteDataStore.httpCookieStore.add(self)
        view.load(URLRequest(url: url))
    }

    fileprivate func reload() {
        guard let view, let url = URL(string: page.url) else { return }
        // 上次改用 https 没连上的地址，重新来过时还要再试
        secured = []
        view.load(URLRequest(url: url))
    }

    fileprivate func reopen() {
        guard isDelivered else { return }
        (isDelivered, refused) = (false, sent)
        // 等结果的时候可能已经重新登录好了
        Task { await check() }
    }

    fileprivate func stop() { view?.configuration.websiteDataStore.httpCookieStore.remove(self) }

    /// 用户点了完成。一个能交的 Cookie 都没有时返回 false
    func deliver() async -> Bool {
        let cookies = await readable()
        guard !cookies.isEmpty, let view else { return false }
        isDelivered = true
        sent = page.proof(cookies: cookies)
        let agent = try? await view.evaluateJavaScript("navigator.userAgent") as? String
        finish(cookies, view.url?.absoluteString ?? page.url, agent ?? "")
        return true
    }

    private func readable() async -> [String: String] {
        guard let store = view?.configuration.websiteDataStore.httpCookieStore else { return [:] }
        let all = await store.allCookies().map { WebCookie(name: $0.name, value: $0.value, domain: $0.domain, path: $0.path) }
        return page.readable(visited: visited, all: all)
    }

    private func check() async {
        guard await isReady() else { return }
        // 同一批 Cookie 是连着写的，等一下再读，拿到完整的一份
        try? await Task.sleep(for: .seconds(0.8))
        if await isReady() { _ = await deliver() }
    }

    private func isReady() async -> Bool {
        guard page.finishesByItself, !isDelivered else { return false }
        let cookies = await readable()
        return !isDelivered && page.isDone(cookies: cookies) && page.proof(cookies: cookies) != refused
    }

    func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) {
        guard let url = webView.url, let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return }
        // 只用来找 Cookie。有的 Cookie 限定在某个路径下，所以路径也要记，问号后面的用不着
        if let scheme = parts.scheme, let host = parts.host {
            visited.append("\(scheme)://\(host)\(parts.port.map { ":\($0)" } ?? "")\(parts.percentEncodedPath)")
            visited = Array(visited.suffix(50))
        }
        onHost(url.host() ?? "")
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        refused = nil
        Task { await check() }
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: any Error) { complain(error) }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: any Error) { complain(error) }

    /// 换了地址、被上面的规则拦下都会走到这里，那些不算出错
    private func complain(_ error: any Error) {
        guard let kind = Self.trouble(error) else { return }
        trouble(kind, visited.isEmpty)
    }

    static func trouble(_ error: any Error) -> ErrorKind? {
        guard let error = error as? URLError else { return nil }
        return switch error.code {
        case .cancelled, .userCancelledAuthentication: nil
        case .timedOut: .timeout
        default: .offline
        }
    }

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
        guard let url = action.request.url else { return .cancel }
        // 网页里嵌的框架只拦这台设备和局域网
        if action.targetFrame?.isMainFrame == false { return page.mayReach(host: url.host() ?? "") ? .allow : .cancel }
        if page.mayOpen(address: url.absoluteString) {
            // 新窗口里的登录页留在原处打开
            if action.targetFrame == nil { webView.load(action.request); return .cancel }
            return .allow
        }
        if let safe = page.secured(address: url.absoluteString), secured.insert(safe).inserted, let next = URL(string: safe) { webView.load(URLRequest(url: next)) }
        return .cancel
    }

    func cookiesDidChange(in store: WKHTTPCookieStore) { Task { await check() } }

    /// 没有局域网权限的模组，网页里的图片和脚本也不能指向这台设备和路由器
    private static func localRules() async -> WKContentRuleList? {
        let hosts = [
            "localhost", "[^/:]*\\\\.localhost", "[^/:]*\\\\.local", "127\\\\.[0-9.]+", "10\\\\.[0-9.]+", "0\\\\.[0-9.]+", "192\\\\.168\\\\.[0-9.]+", "169\\\\.254\\\\.[0-9.]+",
            "172\\\\.1[6-9]\\\\.[0-9.]+", "172\\\\.2[0-9]\\\\.[0-9.]+", "172\\\\.3[01]\\\\.[0-9.]+", "100\\\\.[6-9][0-9]\\\\.[0-9.]+", "100\\\\.1[01][0-9]\\\\.[0-9.]+", "100\\\\.12[0-7]\\\\.[0-9.]+",
            "\\\\[::1?\\\\]", "\\\\[::ffff:[^\\\\]]*\\\\]", "\\\\[f[cd][^\\\\]]*\\\\]", "\\\\[fe[89ab][^\\\\]]*\\\\]"
        ]
        let rules = hosts.flatMap { host in
            ["[:/]", "$"].map { end in "{\"trigger\":{\"url-filter\":\"^[a-z]+://([^/@]*@)?\(host)\(end)\"},\"action\":{\"type\":\"block\"}}" }
        }
        return try? await WKContentRuleListStore.default().compileContentRuleList(forIdentifier: "mod-login", encodedContentRuleList: "[\(rules.joined(separator: ","))]")
    }
}
