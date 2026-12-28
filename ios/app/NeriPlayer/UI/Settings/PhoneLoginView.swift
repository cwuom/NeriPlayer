import NeriCore
import SwiftUI

/// 用手机号登录网易云：短信验证码或密码
struct PhoneLoginView: View {
    @Binding var isBusy: Bool
    let onDone: (AccountInfo) -> Void
    /// 网络或账号要做安全验证时，换成扫码
    let scan: () -> Void

    private enum Field { case number, secret }

    @Environment(AppModel.self) private var app
    @State private var country = "86"
    @State private var number = ""
    @State private var usesPassword = false
    @State private var secret = ""
    @State private var asksToSend = false
    @State private var waits = CodeWaits.recent
    /// 倒计时走到哪了，每秒看一次
    @State private var now = Date.now
    @State private var isSending = false
    @State private var failure: Text?
    @State private var suggestsScan = false
    @FocusState private var field: Field?

    var body: some View {
        Form {
            Section {
                HStack(spacing: 10) {
                    Text(verbatim: "+").foregroundStyle(.secondary)
                    TextField("区号", text: $country).keyboardType(.numberPad).frame(width: 44).accessibilityLabel("区号")
                    Divider()
                    TextField("手机号", text: $number).keyboardType(.phonePad).textContentType(.telephoneNumber).focused($field, equals: .number)
                }
                Picker("登录方式", selection: $usesPassword) {
                    Text("验证码").tag(false)
                    Text("密码").tag(true)
                }
                .pickerStyle(.segmented)
                .listRowSeparator(.hidden)
                if usesPassword {
                    SecureField("密码", text: $secret).textContentType(.password).focused($field, equals: .secret).submitLabel(.go).onSubmit(signIn)
                } else {
                    HStack {
                        TextField("短信验证码", text: $secret).keyboardType(.numberPad).textContentType(.oneTimeCode).focused($field, equals: .secret)
                        Button { asksToSend = true } label: {
                            if isSending { ProgressView() } else if wait > 0 { Text(verbatim: "\(wait)").monospacedDigit().contentTransition(.numericText(countsDown: true)) } else { Text("发送验证码") }
                        }
                        .buttonStyle(.bordered)
                        .buttonBorderShape(.capsule)
                        .oneLine()
                        .disabled(isBusy || wait > 0 || number.trimmed.isEmpty)
                            .confirmationDialog("确认发送验证码？", isPresented: $asksToSend, titleVisibility: .visible) {
                                Button("发送验证码", action: sendCode)
                            } message: { Text("将发送验证码到 +\(country.trimmed) \(number.trimmed)") }
                    }
                }
            } footer: { Text("手机号和密码只发送给网易云音乐官方接口，本机不保存密码") }
            if let failure {
                Section {
                    Label { failure } icon: { Image(systemName: "exclamationmark.triangle") }.foregroundStyle(.red)
                    if suggestsScan { Button("改用扫码登录", systemImage: "qrcode", action: scan) }
                }
            }
            Section {
                SignInButton(isBusy: isBusy && !isSending, isReady: canSignIn, action: signIn)
            }
        }
        .animation(Motion.gentle, value: wait)
        .onChange(of: usesPassword) { secret = ""; failure = nil }
        // 填好的验证码是给原来那个号码的
        .onChange(of: target) { old, _ in if !usesPassword, waits.hasSent(to: old) { secret = "" } }
        // 平板的数字键盘是浮在旁边的一块，一进来就弹会盖住下面的选项
        .onAppear { if UIDevice.current.userInterfaceIdiom == .phone { field = .number } }
        .task(id: waits) {
            while waits.isCounting(at: now) {
                guard (try? await Task.sleep(for: .seconds(1))) != nil else { return }
                now = .now
            }
        }
    }

    /// 实际发给哪个号码。空格、横线和区号前的加号都不算，区号空着就是 86，和核心里认号码的办法一样
    private var target: String {
        let code = country.trimmed.drop { $0 == "+" }
        return "+\(code.isEmpty ? "86" : code) \(number.filter { !$0.isWhitespace && $0 != "-" })"
    }
    /// 这个号码还要等几秒才能再发一次验证码
    private var wait: Int { waits.left(for: target, at: now) }
    private var canSignIn: Bool { !isBusy && !number.trimmed.isEmpty && !secret.trimmed.isEmpty }

    private func sendCode() {
        let country = country, number = number, target = target
        isSending = true
        // 等的时候号码和登录方式都还能改，改了以后上一个号码的结果就不用说了
        run(isCurrent: { self.target == target && !self.usesPassword }) {
            let answer = try await $0.sendCode(countryCode: country, number: number)
            if answer.step == .codeSent {
                now = .now
                CodeWaits.recent.sent(to: target, at: now)
                waits = CodeWaits.recent
            }
            return answer
        }
    }

    private func signIn() {
        // 键盘上的“前往”也走这里，按钮点不了的时候它也不该管用
        guard canSignIn else { return }
        let usesPassword = usesPassword, secret = secret
        run { phone in
            usesPassword
                ? try await phone.signInWithPassword(countryCode: country, number: number, password: secret)
                : try await phone.signInWithCode(countryCode: country, number: number, code: secret)
        }
    }

    private func run(isCurrent: @escaping () -> Bool = { true }, _ request: @escaping (NeteasePhoneSignIn) async throws -> PhoneSignInAnswer) {
        isBusy = true
        failure = nil
        suggestsScan = false
        Task {
            defer { (isBusy, isSending) = (false, false) }
            do {
                let answer = try await request(app.core.neteasePhone)
                if isCurrent() { show(answer) }
            } catch { if isCurrent() { failure = Text(error.kind.text) } }
        }
    }

    private func show(_ answer: PhoneSignInAnswer) {
        switch answer.step {
        case .codeSent: field = .secret
        case .done:
            secret = ""
            if let account = answer.account { onDone(account) }
        case .badNumber: failure = Text("手机号无效")
        case .networkBlocked:
            failure = Text("网易云拦截了当前网络，常见于代理、VPN、海外或机房网络。请关闭代理或换用国内网络后重试，也可以改用扫码登录")
            suggestsScan = true
        case .needsVerification:
            failure = Text("这个账号要先通过网易云的安全验证，请改用扫码登录")
            suggestsScan = true
        default:
            // 网易云自己写的原因最清楚
            failure = answer.message.map { Text(verbatim: $0) } ?? Text("没有登录成功，请检查后再试")
        }
    }
}

/// 同一个号码隔一分钟才能再发一次验证码。换了号码不用跟着等，换回来接着等
nonisolated struct CodeWaits: Equatable {
    /// 换成扫码再换回来、关掉登录页再打开，都接着等
    @MainActor static var recent = CodeWaits()
    private var ends: [String: Date] = [:]

    mutating func sent(to number: String, at now: Date) { ends[number] = now.addingTimeInterval(60) }
    func left(for number: String, at now: Date) -> Int { ends[number].map { max(0, Int($0.timeIntervalSince(now).rounded(.up))) } ?? 0 }
    func hasSent(to number: String) -> Bool { ends[number] != nil }
    func isCounting(at now: Date) -> Bool { ends.values.contains { $0 > now } }
}

/// 登录表单底下的大按钮
struct SignInButton: View {
    let isBusy: Bool
    let isReady: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack {
                Text(isBusy ? "正在登录…" : "登录").fontWeight(.semibold)
                if isBusy { ProgressView().padding(.leading, 6) }
            }
            .frame(maxWidth: .infinity, minHeight: 34)
        }
        .buttonStyle(.borderedProminent)
        .buttonBorderShape(.capsule)
        .disabled(isBusy || !isReady)
        .listRowBackground(Color.clear)
        .listRowInsets(.init())
    }
}
