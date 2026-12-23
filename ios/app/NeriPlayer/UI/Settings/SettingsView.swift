import NeriCore
import SwiftUI

struct SettingsView: View {
    @Environment(AppModel.self) private var app
    @Namespace private var zoom
    @State private var login: LoginSite?
    @State private var addsServer = false
    @State private var editing: ServerInfo?
    @State private var signingOut: Platform?
    @State private var query = ""

    var body: some View {
        let found = SettingEntry.matching(query)
        Form {
            if query.trimmingCharacters(in: .whitespaces).isEmpty {
                accounts
                if app.accounts.netease != nil { FavoriteSyncSection() }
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
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .automatic), prompt: "搜索设置")
        .navigationTitle("设置")
        .toolbarTitleDisplayMode(.inlineLarge)
        .navigationDestination(for: Route.self) { RouteView(route: $0, zoom: zoom) }
        .sheet(item: $login) { SignInSheet(site: $0) }
        .sheet(isPresented: $addsServer) { ServerLoginView() }
        .sheet(item: $editing) { ServerEditView(server: $0) }
        .confirmationDialog("退出登录？", isPresented: .init(get: { signingOut != nil }, set: { if !$0 { signingOut = nil } }), titleVisibility: .visible, presenting: signingOut) { platform in
            Button("退出\(String(localized: platform.displayName))", role: .destructive) { app.perform { try await app.core.signOut(platform: platform) } }
        }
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
            row(.together)
        }
        Section("下载与网络") {
            row(.storage)
            row(.traffic)
        }
        Section {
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
            account(.netease, info: app.accounts.netease, site: .netease)
            account(.bilibili, info: app.accounts.bilibili, site: .bilibili)
            account(.youtube, info: app.accounts.youtube, site: .youtube)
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
                .swipeActions { Button("移除", role: .destructive) { app.perform { try await app.core.removeServer(id: server.id) } } }
            }
            Button("添加音乐服务器", systemImage: "plus") { addsServer = true }
        } header: { Text("账号") } footer: { Text("支持 Navidrome 等兼容 Subsonic 的服务器。登录信息只存在这台设备的钥匙串里。") }
    }

    private func account(_ platform: Platform, info: AccountInfo?, site: LoginSite) -> some View {
        Button {
            if info == nil { login = site } else { signingOut = platform }
        } label: {
            HStack(spacing: 12) {
                CoverImage(reference: info?.avatarUrl, size: 32, cornerRadius: 16, symbol: "person")
                VStack(alignment: .leading, spacing: 2) {
                    Text(platform.displayName).foregroundStyle(.primary)
                    if let info { Text(info.name).font(.footnote).foregroundStyle(.secondary) }
                }
                Spacer()
                Text(info == nil ? "登录" : "退出").font(.subheadline).foregroundStyle(info == nil ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }
}
