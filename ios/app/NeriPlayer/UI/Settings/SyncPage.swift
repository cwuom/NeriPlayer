import NeriCore
import SwiftUI

/// 和安卓、电脑版共用一份数据：歌单、收藏、播放历史和统计
struct SyncPage: View {
    @Environment(AppModel.self) private var app
    @State private var connecting: SyncTarget?
    @State private var disconnecting: SyncConnection?
    /// 从备份恢复来的仓库是公开的，还没问过用户
    @State private var asksPublic: SyncConnection?

    var body: some View {
        Form {
            section(.webdav)
            section(.github)
            if !app.syncConnections.isEmpty {
                @Bindable var settings = app.settings
                Section {
                    Picker("播放历史更新频率", selection: $settings.historySyncMinutes) {
                        ForEach(AppSettings.historySyncChoices, id: \.self) { minutes in
                            if minutes == 0 { Text("每次播放后立即同步").tag(0) } else { Text("每\(minutes)分钟同步").tag(minutes) }
                        }
                    }
                    .onChange(of: settings.historySyncMinutes) { _, minutes in app.core.sync.historyIntervalMinutes = Int32(minutes) }
                } footer: { Text("只影响听歌记录。改了歌单和收藏以后，总是过一会儿就自动同步。") }
                Section {
                    Toggle("只在 Wi‑Fi 下自动同步", isOn: $settings.syncsOnWifiOnly)
                        .onChange(of: settings.syncsOnWifiOnly) { app.syncPaceChanged() }
                } footer: { Text("低电量模式下只在离开和回到应用时自动同步。手动同步不受影响。") }
            }
            Section {} footer: {
                Text("会同步本地歌单、收藏、播放历史、听歌统计和歌曲的情绪。音乐文件和下载留在各自的设备上。安卓和电脑版要先更新到最新版。")
            }
        }
        .navigationTitle("同步")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $connecting) { target in
            if target == .github { GitHubForm() } else { WebDavForm() }
        }
        .publicRepositoryAlert(isPresented: .init(get: { asksPublic != nil }, set: { if !$0 { asksPublic = nil } })) { [asksPublic] in
            guard let asksPublic, !app.refusesSync() else { return }
            app.perform { try await app.core.sync.usePublicRepository(title: asksPublic.title) }
        }
    }

    private func section(_ target: SyncTarget) -> some View {
        Section {
            if let item = app.syncConnections.first(where: { $0.target == target }) {
                HStack(spacing: 12) {
                    Image(systemName: target.symbol).font(.title3).foregroundStyle(.tint).frame(width: 30)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(verbatim: item.title).lineLimit(1).truncationMode(.middle)
                        status(item).font(.footnote).foregroundStyle(item.trouble == nil ? AnyShapeStyle(.secondary) : AnyShapeStyle(.orange))
                    }
                }
                if item.trouble == .publicRepository { Button("仍然连接", role: .destructive) { asksPublic = item } }
                Button { if !app.refusesSync() { app.perform { try await app.core.sync.run(target: target) } } } label: {
                    HStack {
                        Text("立即同步")
                        Spacer()
                        if item.isRunning { ProgressView() }
                    }
                }
                .disabled(item.isRunning)
                Toggle("自动同步", isOn: .init(get: { item.isAutomatic }, set: { on in app.perform { try await app.core.sync.setAutomatic(target: target, enabled: on) } }))
                Button("断开", role: .destructive) { disconnecting = item }.disabled(item.isRunning)
                    .confirmationDialog("断开这个同步？", isPresented: .init(get: { disconnecting?.target == target }, set: { if !$0 { disconnecting = nil } }), titleVisibility: .visible, presenting: disconnecting) { item in
                        Button("断开", role: .destructive) { app.perform { try await app.core.sync.disconnect(target: item.target) } }
                    } message: { _ in Text("云端和这台设备上的数据都会留着，只是不再互相同步") }
            } else {
                Button { connecting = target } label: {
                    Label { Text("连接 \(target.displayName)") } icon: { Image(systemName: target.symbol) }
                }
            }
        } header: { Text(verbatim: target.displayName) } footer: {
            if target == .webdav { Text("坚果云、群晖、Nextcloud 等网盘都支持 WebDAV") } else { Text("数据存在你自己的私有仓库里") }
        }
    }

    private func status(_ item: SyncConnection) -> Text {
        if item.isRunning { return Text("正在同步…") }
        if let trouble = item.trouble { return Text(trouble.text) }
        guard item.lastSyncedAt > 0 else { return Text("还没有同步过") }
        let date = Date(timeIntervalSince1970: Double(item.lastSyncedAt) / 1000)
        return Text("上次同步：\(date.formatted(.relative(presentation: .named)))")
    }
}

extension SyncTarget: @retroactive Identifiable {
    public var id: String { name }

    var symbol: String { self == .github ? "chevron.left.forwardslash.chevron.right" : "externaldrive.connected.to.line.below" }
}

extension SyncTarget {
    var displayName: String { self == .github ? "GitHub" : "WebDAV" }
}

extension SyncTrouble {
    var text: LocalizedStringResource {
        switch self {
        case .signInFailed: "账号或密码不对，或登录已经失效"
        case .publicRepository: "这个仓库是公开的"
        case .accessDenied: "没有读写权限，请检查账号的权限"
        case .notFound: "找不到这个地址或目录"
        case .offline: "连不上，请检查网络和地址"
        case .rateLimited: "请求太频繁，请过一会儿再试"
        case .stillChanging: "同步时又有新的改动，还没有全部同步完，请再试一次"
        case .oldFormat: "云端还是旧版格式。请先把安卓或电脑版更新到最新，同步一次后再试"
        default: "同步没有成功，请稍后再试"
        }
    }
}

private extension View {
    /// 新连上的和从备份恢复来的问的是同一句
    func publicRepositoryAlert(isPresented: Binding<Bool>, agree: @escaping () -> Void) -> some View {
        alert("这个仓库是公开的", isPresented: isPresented) {
            Button("取消", role: .cancel) {}
            Button("仍然连接", role: .destructive, action: agree)
        } message: { Text("谁都能看到你的歌单、收藏和播放记录。可以换一个仓库名，或者先去 GitHub 把它改成私有的。") }
    }
}

private struct WebDavForm: View {
    @Environment(AppModel.self) private var app
    @State private var address = ""
    @State private var folder = ""
    @State private var username = ""
    @State private var password = ""

    var body: some View {
        ConnectForm(title: "连接 WebDAV", canConnect: !address.isEmpty && !username.isEmpty, hasInput: !(address + folder + username + password).isEmpty) {
            Section {
                TextField("地址，例如 https://dav.example.com/dav", text: $address).keyboardType(.URL).textContentType(.URL)
                TextField("目录（可不填）", text: $folder)
                TextField("用户名", text: $username).textContentType(.username)
                SecureField("密码", text: $password).textContentType(.password)
            } footer: {
                if address.lowercased().hasPrefix("http://") {
                    Label("这个地址没有加密，同一网络里的人可能看到你的密码和歌单。能用 https 时尽量用 https。", systemImage: "lock.open").foregroundStyle(.orange)
                } else {
                    Text("地址和目录要和安卓上填的一样。密码只存在这台设备的钥匙串里。")
                }
            }
        } connect: { _ in
            try await app.core.sync.connectWebDav(address: address, folder: folder, username: username, password: password)
        }
    }
}

private struct GitHubForm: View {
    @Environment(AppModel.self) private var app
    @State private var token = ""
    @State private var repository = "neriplayer-backup"

    var body: some View {
        ConnectForm(title: "连接 GitHub", canConnect: !token.isEmpty && !repository.isEmpty, hasInput: !token.isEmpty) {
            Section {
                SecureField("访问令牌", text: $token)
                TextField("仓库名", text: $repository)
                Link("去 GitHub 创建访问令牌", destination: URL(string: "https://github.com/settings/tokens/new?scopes=repo&description=NeriPlayer")!)
            } footer: { Text("令牌需要勾选 repo 权限。仓库不存在时会新建一个私有仓库。令牌只存在这台设备的钥匙串里。") }
        } connect: { allowsPublic in
            try await app.core.sync.connectGitHub(token: token, repository: repository, allowsPublic: allowsPublic)
        }
    }
}

private struct ConnectForm<Fields: View>: View {
    let title: LocalizedStringKey
    let canConnect: Bool
    /// 填过东西就不让一划就关
    let hasInput: Bool
    @ViewBuilder let fields: Fields
    /// 传的是公开的仓库能不能用
    let connect: (Bool) async throws -> SyncTrouble?
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var isConnecting = false
    @State private var problem: LocalizedStringResource?
    @State private var asksPublic = false

    var body: some View {
        NavigationStack {
            Form {
                fields
                if let problem { Label(String(localized: problem), systemImage: "exclamationmark.triangle").foregroundStyle(.red) }
            }
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") {
                        // 等页面收起来再停就晚了，这时服务器可能刚好回答
                        if isConnecting { app.core.sync.stopConnecting() }
                        dismiss()
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if isConnecting { ProgressView() } else { Button("连接") { run() }.disabled(!canConnect) }
                }
            }
            .publicRepositoryAlert(isPresented: $asksPublic) { run(allowsPublic: true) }
        }
        .interactiveDismissDisabled(isConnecting || hasInput)
        // 还没连上就关掉，等服务器回答了也不能再算数
        .onDisappear { if isConnecting { app.core.sync.stopConnecting() } }
    }

    private func run(allowsPublic: Bool = false) {
        isConnecting = true
        problem = nil
        Task {
            defer { isConnecting = false }
            do {
                let trouble = try await connect(allowsPublic)
                if trouble == .publicRepository { return asksPublic = true }
                problem = trouble?.text
            } catch {
                guard !error.isCancellation else { return }
                problem = error.kind.text
            }
            guard problem == nil else { return }
            app.show("已连接，正在同步", symbol: "arrow.triangle.2.circlepath")
            dismiss()
        }
    }
}
