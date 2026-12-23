import NeriCore
import SwiftUI

/// 第一次打开时的几步。每一步都能跳过，之后在设置里都能再改
struct WelcomeView: View {
    private enum Step: Int, CaseIterable { case hello, look, accounts, playback }

    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent
    @State private var step = Step.hello
    @State private var goesForward = true
    @State private var login: LoginSite?
    @State private var addsServer = false
    @State private var addsSync = false
    /// 折叠屏的外屏又矮又宽，第一页收紧一点才放得下
    @State private var isShort = false

    var body: some View {
        NavigationStack {
            ScrollView {
                content
                    .frame(maxWidth: 520)
                    .padding(.horizontal, 24)
                    .padding(.top, step == .hello && !isShort ? 30 : 8)
                    .padding(.bottom, 24)
                    .frame(maxWidth: .infinity)
                    .id(step)
                    .transition(.push(from: goesForward ? .trailing : .leading))
            }
            .scrollBounceBehavior(.basedOnSize)
            // 平板上第一页的内容只占一半高，居中才不会头重脚轻
            .defaultScrollAnchor(step == .hello ? .center : .top, for: .alignment)
            .onGeometryChange(for: Bool.self) { $0.size.height < 660 } action: { isShort = $0 }
            .background(Color(.systemGroupedBackground))
            .safeAreaInset(edge: .bottom) { footer }
            .toolbar {
                if step != .hello {
                    ToolbarItem(placement: .cancellationAction) { Button("上一步", systemImage: "chevron.left") { go(-1) } }
                }
                ToolbarItem(placement: .confirmationAction) { Button("跳过") { app.settings.hasOnboarded = true } }
            }
        }
        .interactiveDismissDisabled()
        .haptic(.selection, trigger: step)
        .sheet(item: $login) { SignInSheet(site: $0) }
        .sheet(isPresented: $addsServer) { ServerLoginView() }
        .sheet(isPresented: $addsSync) { NavigationStack { SyncPage() } }
    }

    private var footer: some View {
        VStack(spacing: 14) {
            HStack(spacing: 7) {
                ForEach(Step.allCases, id: \.rawValue) { item in
                    Capsule().fill(item == step ? AnyShapeStyle(.tint) : AnyShapeStyle(.fill.secondary)).frame(width: item == step ? 22 : 7, height: 7)
                }
            }
            .accessibilityHidden(true)
            Button { go(1) } label: {
                Text(step == .playback ? "开始听歌" : "继续").font(.headline).foregroundStyle(onAccent).frame(maxWidth: 420).frame(height: 52).frame(maxWidth: 420)
                    .background(.tint, in: .capsule)
            }
            .buttonStyle(.pressable(0.97))
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity)
        // 内容比屏幕长时从按钮下面滑过去，垫一层底色才不会和字叠在一起
        .background {
            let color = Color(.systemGroupedBackground)
            LinearGradient(stops: [.init(color: color.opacity(0), location: 0), .init(color: color, location: 0.22)], startPoint: .top, endPoint: .bottom).padding(.top, -24).ignoresSafeArea()
        }
    }

    private func go(_ offset: Int) {
        guard let next = Step(rawValue: step.rawValue + offset) else { return app.settings.hasOnboarded = true }
        goesForward = offset > 0
        withAnimation(Motion.gentle) { step = next }
    }

    @ViewBuilder
    private var content: some View {
        switch step {
        case .hello: hello
        case .look: look
        case .accounts: accounts
        case .playback: playback
        }
    }

    private var hello: some View {
        let icon: CGFloat = isShort ? 68 : 104
        return VStack(spacing: isShort ? 22 : 34) {
            VStack(spacing: isShort ? 12 : 18) {
                Image("IconClassic").resizable().frame(width: icon, height: icon).clipShape(.rect(cornerRadius: icon * 0.23, style: .continuous)).shadow(color: .black.opacity(0.18), radius: 18, y: 8)
                Text("欢迎来到音理音理").font(isShort ? .title.weight(.bold) : .largeTitle.weight(.bold)).multilineTextAlignment(.center)
            }
            VStack(alignment: .leading, spacing: isShort ? 14 : 24) {
                point("square.stack.3d.up", "几个平台，一个播放器", "网易云音乐、哔哩哔哩、YouTube Music 和你自己的音乐服务器，都能放进同一张歌单。")
                point("quote.bubble", "逐字歌词", "跟着唱的每个字亮起来，还能看翻译、调快慢、做成图片分享。")
                point("arrow.triangle.2.circlepath", "换设备也接得上", "歌单、收藏和听歌记录跟安卓、电脑版保持一致，数据存在你自己的网盘或仓库里。")
            }
        }
    }

    private func point(_ symbol: String, _ title: LocalizedStringKey, _ detail: LocalizedStringKey) -> some View {
        HStack(alignment: .top, spacing: 16) {
            Image(systemName: symbol).font(.title2).foregroundStyle(.tint).frame(width: 34)
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.headline)
                Text(detail).font(.subheadline).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func page(_ title: LocalizedStringKey, _ detail: LocalizedStringKey, @ViewBuilder body: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 22) {
            VStack(alignment: .leading, spacing: 6) {
                Text(title).font(.title.weight(.bold))
                Text(detail).font(.subheadline).foregroundStyle(.secondary)
            }
            body()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func card(@ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 14) { content() }
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: 22, style: .continuous))
    }

    private var look: some View {
        @Bindable var settings = app.settings
        return page("选个喜欢的样子", "点一下马上就能看到效果。") {
            card {
                Picker("深浅色", selection: $settings.appearance) { ForEach(AppearanceChoice.allCases) { Text($0.title).tag($0) } }.pickerStyle(.segmented)
                AccentPicker()
            }
            card {
                Text("应用图标").font(.headline)
                AppIconPicker()
            }
        }
    }

    private var accounts: some View {
        page("连上你常用的", "不登录也能用，只是有些歌听不全，看不到自己的歌单。") {
            card {
                account(.netease, info: app.accounts.netease, site: .netease)
                Divider()
                account(.bilibili, info: app.accounts.bilibili, site: .bilibili)
                Divider()
                account(.youtube, info: app.accounts.youtube, site: .youtube)
                Divider()
                row("server.rack", "音乐服务器", app.accounts.servers.isEmpty ? "添加" : "已连接") { addsServer = true }
            }
            card {
                row("arrow.triangle.2.circlepath", "多设备同步", app.syncConnections.isEmpty ? "设置" : "已连接") { addsSync = true }
            }
            Text("登录信息只存在这台设备的钥匙串里。").font(.footnote).foregroundStyle(.secondary)
        }
    }

    private func account(_ platform: Platform, info: AccountInfo?, site: LoginSite) -> some View {
        Button { if info == nil { login = site } } label: {
            HStack(spacing: 12) {
                CoverImage(reference: info?.avatarUrl, size: 32, cornerRadius: 16, symbol: "person")
                Text(platform.displayName).foregroundStyle(Color.primary)
                Spacer()
                if let info { Text(info.name).foregroundStyle(.secondary) } else { Text("登录").foregroundStyle(.tint) }
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }

    private func row(_ symbol: String, _ title: LocalizedStringKey, _ status: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                Image(systemName: symbol).foregroundStyle(.tint).frame(width: 32)
                Text(title).foregroundStyle(Color.primary)
                Spacer()
                Text(status).foregroundStyle(.tint)
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }

    private var playback: some View {
        @Bindable var settings = app.settings
        return page("听歌的习惯", "先按这样来，之后在设置的“播放”和“歌词”里可以细调。") {
            card {
                Toggle(isOn: .init(get: { settings.playback.findsLocalSource && settings.playback.findsBiliSource }, set: {
                    settings.playback.findsLocalSource = $0
                    settings.playback.findsBiliSource = $0
                    app.applyPlayback(reload: false)
                })) { detail("放不了的歌自动换源", "原来的平台放不了时，改放本机或哔哩哔哩上的同一首，播放页会写明换了哪里。") }
                Divider()
                Toggle(isOn: $settings.lyrics.showsTranslation) { detail("显示歌词翻译", "外语歌在原文下面多一行中文。") }
                Divider()
                Toggle(isOn: $settings.lyrics.showsLiveActivity) { detail("锁屏和灵动岛歌词", "不打开应用也能看到正在唱的一句。") }
                Divider()
                Toggle(isOn: $settings.download.autoFavorites) { detail("自动下载喜欢的音乐", "点了喜欢的歌，连着 Wi‑Fi 时自己存下来。") }
            }
        }
    }

    private func detail(_ title: LocalizedStringKey, _ text: LocalizedStringKey) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(title)
            Text(text).font(.footnote).foregroundStyle(.secondary)
        }
    }
}
