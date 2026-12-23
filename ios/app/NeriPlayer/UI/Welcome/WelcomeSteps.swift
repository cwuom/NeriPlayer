import NeriCore
import SwiftUI

// MARK: 欢迎：语言和地区

struct HelloStep: View {
    @Environment(AppModel.self) private var app
    @Environment(\.openURL) private var openURL

    var body: some View {
        @Bindable var settings = app.settings
        VStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 18) {
                point("square.stack.3d.up", "几个平台，一个播放器", "网易云音乐、哔哩哔哩、YouTube Music 和你自己的音乐服务器，都能放进同一张歌单。")
                point("quote.bubble", "逐字歌词", "跟着唱的每个字亮起来，还能看翻译、调快慢、做成图片分享。")
                point("arrow.triangle.2.circlepath", "换设备也接得上", "歌单、收藏和听歌记录跟安卓、电脑版保持一致，数据存在你自己的网盘或仓库里。")
            }
            .padding(.horizontal, 6)
            WelcomeCard {
                Button { openURL(URL(string: UIApplication.openSettingsURLString)!) } label: {
                    WelcomeRow(symbol: "globe", title: Text("语言"), detail: Text("在系统设置里给 NeriPlayer 单独选语言")) {
                        Text(Locale.current.localizedString(forIdentifier: Bundle.main.preferredLocalizations.first ?? "") ?? "").foregroundStyle(.tint)
                    }
                }
                .buttonStyle(.plain)
                Divider()
                Menu {
                    Picker("使用地区", selection: $settings.content.region) {
                        Text("自动（\(name(ContentSettings.detectedInternational))）").tag(ContentSettings.Region.automatic)
                        Text("中国大陆").tag(ContentSettings.Region.mainland)
                        Text("海外").tag(ContentSettings.Region.international)
                    }
                } label: {
                    WelcomeRow(symbol: "map", title: Text("使用地区"), detail: Text("决定优先显示哪些平台")) {
                        HStack(spacing: 4) {
                            Text(name(settings.content.isInternational))
                            Image(systemName: "chevron.up.chevron.down").font(.caption2.weight(.semibold))
                        }
                        .foregroundStyle(.tint)
                    }
                }
                .buttonStyle(.plain)
            }
        }
        .onChange(of: settings.content) { app.core.content = settings.content.choices }
    }

    private func name(_ isInternational: Bool) -> String { isInternational ? String(localized: "海外") : String(localized: "中国大陆") }

    private func point(_ symbol: String, _ title: LocalizedStringKey, _ detail: LocalizedStringKey) -> some View {
        HStack(alignment: .top, spacing: 16) {
            Image(systemName: symbol).font(.title3).foregroundStyle(.tint).frame(width: 30)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.headline)
                Text(detail).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}

// MARK: 外观和动效

struct LookStep: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        VStack(spacing: 14) {
            WelcomeCard {
                Picker("深浅色", selection: $settings.appearance) { ForEach(AppearanceChoice.allCases) { Text($0.title).tag($0) } }.pickerStyle(.segmented)
                AccentPicker()
            }
            WelcomeCard(title: "播放页背景", detail: "流体最好看，封面主色最省电。低电量模式和“减弱动态效果”打开时，流体会停下来。") {
                BackgroundTiles()
                if settings.look.playerBackground == .flowing { Toggle("跟着音乐起伏", isOn: $settings.look.followsMusic).transition(.opacity) }
            }
            WelcomeCard { Toggle("触感反馈", isOn: $settings.look.usesHaptics) }
        }
        .animation(Motion.gentle, value: settings.look.playerBackground)
        .onChange(of: settings.look.followsMusic) { app.sound.reload() }
        .onChange(of: settings.look.playerBackground) { app.sound.reload() }
    }
}

/// 三种播放页背景的小样，点一下选中
struct BackgroundTiles: View {
    var body: some View {
        HStack(spacing: 10) {
            ForEach(PlayerBackgroundStyle.allCases) { style in BackgroundTile(style: style) }
        }
    }
}

private struct BackgroundTile: View {
    let style: PlayerBackgroundStyle
    @Environment(AppModel.self) private var app

    var body: some View {
        let isOn = app.settings.look.playerBackground == style, sample = PlayerSample.background
        Button { withAnimation(Motion.snappy) { app.settings.look.playerBackground = style } } label: {
            VStack(spacing: 8) {
                PlayerBackground(sample: sample, style: style)
                    .frame(height: 96)
                    .clipShape(.rect(cornerRadius: 16, style: .continuous))
                    .overlay { RoundedRectangle(cornerRadius: 16, style: .continuous).strokeBorder(.tint, lineWidth: 3).opacity(isOn ? 1 : 0) }
                    .overlay(alignment: .bottomTrailing) {
                        Image(systemName: "checkmark.circle.fill").symbolRenderingMode(.palette).foregroundStyle(app.settings.accent.onColor, .tint).font(.title3).padding(7)
                            .opacity(isOn ? 1 : 0).scaleEffect(isOn ? 1 : 0.5)
                    }
                Text(style.title).font(.footnote.weight(isOn ? .semibold : .regular)).foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary)).lineLimit(1).minimumScaleFactor(0.8)
            }
        }
        .buttonStyle(.pressable(0.96))
        .haptic(.selection, trigger: isOn) { _, isOn in isOn }
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

// MARK: 使用说明

struct PrivacyStep: View {
    let hasConsented: Bool
    @State private var showsStatement = false

    var body: some View {
        VStack(spacing: 14) {
            WelcomeCard {
                ForEach(Statement.summary) { point in
                    WelcomeRow(symbol: point.symbol, title: Text(point.title), detail: Text(point.detail)) {}
                    if point.id != Statement.summary.last?.id { Divider() }
                }
            }
            Button { showsStatement = true } label: {
                WelcomeCard {
                    WelcomeRow(symbol: "doc.text", title: Text("查看完整说明"), detail: Text("9 个章节，约 3 分钟读完")) {
                        Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                    }
                }
            }
            .buttonStyle(.pressable(0.98))
            if hasConsented { Label("已同意", systemImage: "checkmark.circle.fill").font(.subheadline.weight(.medium)).foregroundStyle(.tint) }
        }
        .sheet(isPresented: $showsStatement) {
            NavigationStack { StatementPage().toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { showsStatement = false } } } }
        }
    }
}

// MARK: 平台账号

struct AccountsStep: View {
    @Environment(AppModel.self) private var app
    @State private var login: LoginSite?
    @State private var managed: LoginSite?
    @State private var addsServer = false

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            WelcomeCard {
                ForEach(app.settings.content.streamingPlatforms.compactMap(LoginSite.init)) { site in
                    account(site)
                    Divider()
                }
                let servers = app.accounts.servers
                Button { addsServer = true } label: {
                    WelcomeRow(symbol: "server.rack", title: Text("音乐服务器"), detail: Text(servers.isEmpty ? String(localized: "支持 Navidrome 等兼容 Subsonic 的服务器") : servers.map(\.name).formatted(.list(type: .and)))) {
                        Text("添加").foregroundStyle(.tint)
                    }
                }
                .buttonStyle(.plain)
            }
            Text(app.settings.content.isInternational ? "不登录也能搜索和播放，之后也可以到设置里登录。" : "可以暂时不连接，之后也能在设置里登录或导入 Cookie").font(.footnote).foregroundStyle(.secondary)
            Text("登录信息只存在这台设备的钥匙串里。").font(.footnote).foregroundStyle(.secondary)
        }
        .animation(Motion.gentle, value: app.accounts)
        .sheet(item: $login) { SignInSheet(site: $0) }
        .sheet(item: $managed) { site in AccountSheet(site: site) { login = site } }
        .sheet(isPresented: $addsServer) { ServerLoginView() }
    }

    private func account(_ site: LoginSite) -> some View {
        let info = app.accounts[site]
        return Button { if info == nil { login = site } else { managed = site } } label: {
            HStack(spacing: 14) {
                CoverImage(reference: info?.avatarUrl, size: 36, cornerRadius: 18, symbol: "person")
                VStack(alignment: .leading, spacing: 2) {
                    Text(site.platform.displayName).foregroundStyle(Color.primary)
                    if let info { Text(info.name).font(.footnote).foregroundStyle(.secondary).lineLimit(1) }
                }
                Spacer()
                Text(info == nil ? "登录" : "管理").foregroundStyle(.tint)
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }
}

// MARK: 图标、文字大小和背景图

struct PersonalizeStep: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        VStack(spacing: 14) {
            WelcomeCard(title: "应用图标") { AppIconPicker() }
            WelcomeCard(title: "文字大小", detail: "只改这个应用里的文字，歌词字号在“歌词”里调。") {
                Picker("文字大小", selection: $settings.look.textSize) { ForEach(TextSize.allCases) { Text($0.title).tag($0) } }.pickerStyle(.segmented)
            }
            WelcomeCard(title: "背景图片", detail: "选图后，背景、模糊和透明度会立刻应用到整个引导页") { WallpaperControls() }
            WelcomeCard {
                Picker(selection: $settings.look.startPage) { ForEach(StartPage.allCases) { Text($0.title).tag($0) } } label: { Text("打开应用时先看") }
            }
        }
        .animation(Motion.gentle, value: app.wallpaper.image == nil)
    }
}

// MARK: 同步和备份

struct SyncStep: View {
    private enum Page: Identifiable { case sync, backup; var id: Self { self } }

    @Environment(AppModel.self) private var app
    @Namespace private var zoom
    @State private var page: Page?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            WelcomeCard {
                row(.github, "chevron.left.forwardslash.chevron.right", "GitHub 自动同步", "数据存在你自己的私有仓库里")
                Divider()
                row(.webdav, "externaldrive.connected.to.line.below", "WebDAV 自动同步", "坚果云、群晖、Nextcloud 等网盘都支持 WebDAV")
            }
            WelcomeCard {
                Button { page = .backup } label: {
                    WelcomeRow(symbol: "square.and.arrow.down", title: Text("从备份恢复"), detail: Text("和安卓端的歌单备份是同一种文件，两边可以互相导入。恢复时只会添加，不会删掉现在有的。")) {
                        Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                    }
                }
                .buttonStyle(.plain)
            }
            Text("GitHub 和 WebDAV 都是可选服务；配置完成后可以分别控制自动同步，数据仍由你自己掌控").font(.footnote).foregroundStyle(.secondary)
        }
        .sheet(item: $page) { page in
            NavigationStack {
                Group { if page == .sync { SyncPage() } else { BackupPage() } }
                    .navigationDestination(for: Route.self) { RouteView(route: $0, zoom: zoom) }
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { self.page = nil } } }
            }
        }
    }

    private func row(_ target: SyncTarget, _ symbol: String, _ title: LocalizedStringKey, _ detail: LocalizedStringKey) -> some View {
        let connection = app.syncConnections.first { $0.target == target }
        return Button { page = .sync } label: {
            WelcomeRow(symbol: symbol, title: Text(title), detail: connection.map { Text(verbatim: $0.title) } ?? Text(detail)) {
                Text(connection == nil ? "设置" : "已连接").foregroundStyle(.tint)
            }
        }
        .buttonStyle(.plain)
    }
}
