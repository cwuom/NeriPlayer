import CoreImage.CIFilterBuiltins
import NeriCore
import SwiftUI

extension QrState: @retroactive @unchecked Sendable {}

/// 显示一张登录二维码，扫了、确认了、过期了都自己往下走
struct QrLoginView: View {
    let site: LoginSite
    @Binding var isBusy: Bool
    let onDone: (AccountInfo) -> Void
    let useWeb: () -> Void
    @Environment(AppModel.self) private var app
    @State private var state = QrState(step: .loading, content: nil, isReplacement: false, isRetrying: false, failure: nil, account: nil)
    @State private var session: QrSignIn?
    @State private var watch: Subscription?
    @State private var code: UIImage?

    var body: some View {
        ScrollView {
            VStack(spacing: 22) {
                card
                VStack(spacing: 6) {
                    Text(status.title).font(.headline).contentTransition(.opacity)
                    Text(status.detail).font(.subheadline).foregroundStyle(.secondary)
                }
                .multilineTextAlignment(.center)
                .animation(Motion.gentle, value: state)
                actions
                Text("只有这一台设备时，用“网页”登录更方便。").font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
            .padding(.horizontal, 28)
            .padding(.vertical, 26)
            .frame(maxWidth: 460)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .haptic(.success, trigger: state.step == .scanned)
        .onAppear(perform: begin)
        .onDisappear {
            watch?.cancel()
            session?.close()
        }
        .onChange(of: state) { _, state in
            isBusy = state.step == .signingIn
            if let content = state.content { code = QrPicture.draw(content) }
            if let account = state.account { onDone(account) }
        }
    }

    /// 二维码永远是白底黑码，深色模式下反过来很多扫码器认不出
    private var card: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 28, style: .continuous).fill(.white).shadow(color: .black.opacity(0.08), radius: 18, y: 8)
            if let code {
                Image(uiImage: code).interpolation(.none).resizable().padding(22)
                    .blur(radius: isUsable ? 0 : 9)
                    .opacity(isUsable ? 1 : 0.35)
                    .accessibilityLabel("登录二维码")
            }
            if let badge {
                Image(systemName: badge).font(.system(size: 54, weight: .medium)).foregroundStyle(.tint).transition(.scale(scale: 0.7).combined(with: .opacity))
            } else if code == nil || state.step == .loading || state.step == .signingIn {
                ProgressView().controlSize(.large).tint(.gray)
            }
        }
        .frame(width: 248, height: 248)
        .animation(Motion.gentle, value: state.step)
    }

    private var isUsable: Bool { state.step == .waiting }

    private var badge: String? {
        switch state.step {
        case .scanned: "checkmark.circle.fill"
        case .expired: "clock.arrow.circlepath"
        case .rejected: "hand.raised.fill"
        case .failed: "exclamationmark.triangle.fill"
        default: nil
        }
    }

    private var status: (title: LocalizedStringKey, detail: LocalizedStringKey) {
        let app = site == .netease ? String(localized: "网易云音乐") : String(localized: "哔哩哔哩")
        return switch state.step {
        case .waiting where state.isRetrying: ("网络不太稳，正在重试", "这张码还能用，不用重新扫")
        case .waiting: ("用手机上的\(app)扫一扫", state.isReplacement ? "上一张过期了，已经换成新的" : "扫完在手机上点确认就好")
        case .scanned: ("已扫码", "请在手机上点确认")
        case .signingIn, .done: ("正在登录…", "马上就好")
        case .expired: ("二维码过期了", "换一张新的再扫")
        case .rejected: ("\(app)这次不让扫码登录", "换成网页登录就行")
        case .failed: ("没有成功", LocalizedStringKey(String(localized: (state.failure ?? .unknown).text)))
        default: ("正在生成二维码…", "稍等一下")
        }
    }

    @ViewBuilder
    private var actions: some View {
        switch state.step {
        case .expired: Button("换一张", systemImage: "arrow.clockwise") { session?.start() }.buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
        case .failed: Button("重试", systemImage: "arrow.clockwise") { session?.start() }.buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
        case .rejected: Button("用网页登录", action: useWeb).buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
        default:
            if let code, isUsable {
                let picture = Image(uiImage: code)
                ShareLink(item: picture, preview: SharePreview("登录二维码", image: picture)) { Label("发到别的设备上扫", systemImage: "square.and.arrow.up") }
                    .buttonStyle(.bordered).buttonBorderShape(.capsule)
            }
        }
    }

    private func begin() {
        guard session == nil else { return }
        let session = app.core.qrSignIn(platform: site.platform)
        self.session = session
        watch = session.observe { next in MainActor.assumeIsolated { withAnimation(Motion.gentle) { state = next } } }
        session.start()
    }
}

enum QrPicture {
    /// 每个小方块放大成 12 个像素，四周留出扫码器要的白边
    static func draw(_ content: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(content.utf8)
        filter.correctionLevel = "M"
        guard let small = filter.outputImage else { return nil }
        let scaled = small.transformed(by: .init(scaleX: 12, y: 12))
        let framed = scaled.composited(over: CIImage(color: .white).cropped(to: scaled.extent.insetBy(dx: -24, dy: -24)))
        return CIContext().createCGImage(framed, from: framed.extent).map { UIImage(cgImage: $0) }
    }
}

/// 从电脑浏览器里复制过来的登录信息
struct PasteLoginView: View {
    let site: LoginSite
    @Binding var isBusy: Bool
    let onDone: (AccountInfo) -> Void
    @Environment(AppModel.self) private var app
    @State private var text = ""
    @State private var failure: LocalizedStringResource?
    @FocusState private var isFocused: Bool

    var body: some View {
        Form {
            Section {
                TextField(text: $text, prompt: Text(verbatim: example), axis: .vertical) { Text(verbatim: "Cookie") }
                    .lineLimit(5...10)
                    .font(.callout.monospaced())
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .focused($isFocused)
                PasteButton(payloadType: String.self) { items in
                    guard let first = items.first else { return }
                    Task { @MainActor in text = first }
                }
                .labelStyle(.titleAndIcon)
                .buttonBorderShape(.capsule)
            } footer: {
                Text(site == .youtube ? "在电脑浏览器的无痕窗口里登录 music.youtube.com，把 Cookie 或请求头复制过来，然后直接关掉那个窗口，不要点退出登录。" : "在电脑浏览器里登录后，把 Cookie 复制过来。Cookie 原文、请求头和扩展导出的 JSON 都认。")
            }
            if let failure { Label(String(localized: failure), systemImage: "exclamationmark.triangle").foregroundStyle(.red) }
            Section {
                Button(action: signIn) {
                    HStack {
                        Text(isBusy ? "正在登录…" : "登录").fontWeight(.semibold)
                        if isBusy { ProgressView().padding(.leading, 6) }
                    }
                    .frame(maxWidth: .infinity)
                }
                .disabled(isBusy || text.trimmed.isEmpty)
            } footer: { Text("Cookie 等于你的登录身份，不要发给别人。它只存在这台设备的钥匙串里。") }
        }
        .onChange(of: text) { failure = nil }
    }

    private var example: String {
        switch site {
        case .netease: "MUSIC_U=…; __csrf=…"
        case .bilibili: "SESSDATA=…; bili_jct=…"
        case .youtube: "SAPISID=…; __Secure-3PSID=…"
        }
    }

    private func signIn() {
        isBusy = true
        isFocused = false
        failure = nil
        Task {
            defer { isBusy = false }
            do {
                onDone(try await app.core.signInWithText(platform: site.platform, text: text))
            } catch {
                guard !error.isCancellation else { return }
                failure = explain(error.kind)
            }
        }
    }

    private func explain(_ kind: ErrorKind) -> LocalizedStringResource {
        switch kind {
        case .badCredentials: "没找到登录信息，里面要有 \(site.sessionCookie)"
        case .loginRequired: "平台不认这份登录，可能已经失效，请重新复制"
        default: kind.text
        }
    }
}
