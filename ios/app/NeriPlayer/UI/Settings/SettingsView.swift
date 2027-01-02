import NeriCore
import SwiftUI

struct SettingsView: View {
    @Environment(AppModel.self) private var app
    @Namespace private var zoom
    @State private var login: LoginSite?
    @State private var addsServer = false
    @State private var editing: ServerInfo?
    @State private var removing: ServerInfo?
    @State private var shown: LoginSite?
    @State private var query = ""

    var body: some View {
        let found = SettingEntry.matching(query)
        Form {
            if query.trimmingCharacters(in: .whitespaces).isEmpty {
                if app.mods.cards[.settings]?.isEmpty == false {
                    Section { ModCards(bar: .settings).environment(\.pageInset, 0).listRowBackground(Color.clear).listRowInsets(.init()) }
                }
                accounts
                sections
            } else {
                ForEach(found) { entry in
                    NavigationLink(value: entry.route) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(entry.title)
                            if String(localized: entry.title) != String(localized: entry.place) { Text(entry.place).font(.footnote).foregroundStyle(.secondary) }
                        }
                    }
                }
            }
        }
        .overlay { if found.isEmpty, !query.trimmingCharacters(in: .whitespaces).isEmpty { ContentUnavailableView.search(text: query) } }
        .pageTitle(Text("设置"), buttons: min(2, app.mods.bars[.settings]?.count ?? 0))
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .automatic), prompt: "搜索设置")
        .toolbar { ToolbarItemGroup(placement: .topBarTrailing) { ModBarButtons(bar: .settings) } }
        .navigationDestination(for: Route.self) { RouteView(route: $0, zoom: zoom) }
        .sheet(item: $login) { SignInSheet(site: $0) }
        .sheet(isPresented: $addsServer) { ServerLoginView() }
        .sheet(item: $editing) { ServerEditView(server: $0) }
        .sheet(item: $shown) { site in AccountSheet(site: site) { login = site } }
        .task { try? await app.core.checkAccounts() }
    }

    @ViewBuilder
    private var sections: some View {
        Section {
            NavigationLink(value: Route.sync) {
                LabeledContent {
                    if app.syncConnections.contains(where: \.isRunning) {
                        Text("正在同步…")
                    } else if app.syncConnections.contains(where: { $0.trouble != nil }) {
                        Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange).accessibilityLabel("同步没有成功")
                    } else {
                        Text(app.syncConnections.isEmpty ? "未连接" : "已连接")
                    }
                } label: { Label("多设备同步", systemImage: "arrow.triangle.2.circlepath") }
            }
            row(.reporting)
            row(.backup)
        } footer: { Text("歌单、收藏、历史和统计与安卓、电脑版保持一致") }
        Section("外观") {
            row(.look)
            row(.home)
            row(.tabs)
            row(.mods)
        }
        Section("播放与声音") {
            row(.playback)
            row(.sound) { SoundPresetName.summary(app.sound) }
            row(.lyrics)
            row(.recommend)
            row(.prepare)
            row(.spatial)
            row(.together)
        }
        Section("下载与网络") {
            row(.storage)
            row(.network)
            row(.traffic)
        }
        Section {
            row(.content)
            row(.general)
            row(.about)
        }
    }

    private func row(_ page: SettingsPage) -> some View { row(page) { EmptyView() } }

    private func row(_ page: SettingsPage, @ViewBuilder detail: () -> some View) -> some View {
        NavigationLink(value: Route.setting(page)) {
            LabeledContent { detail() } label: { Label { Text(page.title) } icon: { Image(systemName: page.symbol) } }
        }
    }

    private var accounts: some View {
        Section {
            ForEach(app.settings.content.streamingPlatforms.compactMap(LoginSite.init)) { account($0) }
            ForEach(app.accounts.servers, id: \.id) { server in
                Button { editing = server } label: {
                    HStack(spacing: 12) {
                        Image(systemName: "server.rack").foregroundStyle(.tint).frame(width: 32)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(server.name)
                            Text(verbatim: "\(server.username) · \(server.address)").font(.footnote).foregroundStyle(.secondary).lineLimit(1)
                        }
                        Spacer(minLength: 0)
                        Text("编辑").font(.subheadline).foregroundStyle(.secondary)
                    }
                    .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .swipeActions { Button("移除") { removing = server }.tint(.red) }
            }
            Button("添加音乐服务器", systemImage: "plus") { addsServer = true }
        } header: { Text("账号") } footer: { Text("支持 Navidrome 等兼容 Subsonic 的服务器。登录信息只存在这台设备的钥匙串里。") }
        .alert("移除“\(removing?.name ?? "")”？", isPresented: .init(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { server in
            Button("移除", role: .destructive) { app.perform { try await app.core.removeServer(id: server.id) } }
            Button("取消", role: .cancel) {}
        } message: { _ in Text("在线歌曲不能再播放，已下载的会留着，服务器上的音乐不受影响。") }
    }

    private func account(_ site: LoginSite) -> some View {
        let info = app.accounts[site]
        return Button {
            if info == nil { login = site } else { shown = site }
        } label: {
            HStack(spacing: 12) {
                CoverImage(reference: info?.avatarUrl, size: 32, cornerRadius: 16, symbol: "person")
                VStack(alignment: .leading, spacing: 2) {
                    Text(site.platform.displayName).foregroundStyle(.primary)
                    if let info {
                        if info.isExpired { AccountStatus(info: info) } else { Text(info.name).font(.footnote).foregroundStyle(.secondary) }
                    }
                }
                Spacer()
                if info == nil { Text("登录").font(.subheadline).foregroundStyle(.tint) } else { Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary) }
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }
}
