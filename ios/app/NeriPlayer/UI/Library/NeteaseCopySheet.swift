import NeriCore
import SwiftUI

/// 把歌加进网易云的歌单，或者“我喜欢的音乐”
struct NeteaseCopySheet: View {
    let songs: [Song]
    @State private var playlists = Loadable<[CollectionRef]>.loading
    @State private var attempt = 0
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let supported = songs.count(where: \.fitsNeteasePlaylist)
        NavigationStack {
            List {
                NeteaseTargets(playlists: playlists, retry: { attempt += 1 }) { target in
                    app.copyToNetease(songs, target: target)
                    dismiss()
                }
                if supported < songs.count {
                    Section {} footer: { Text("只有网易云曲库里的歌能加进去，其余 \(songs.count - supported) 首会跳过") }
                }
            }
            .navigationTitle("同步到网易云")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
        .task(id: attempt) {
            playlists = .loading
            do { playlists = .ready(try await app.core.likes.ownPlaylists()) } catch { if !error.isCancellation { playlists = .failed(error.kind) } }
        }
    }
}

/// 可以往里加歌的网易云歌单，传 nil 表示“我喜欢的音乐”
struct NeteaseTargets: View {
    let playlists: Loadable<[CollectionRef]>
    let retry: () -> Void
    let choose: (CollectionRef?) -> Void

    var body: some View {
        Section {
            Button { choose(nil) } label: { ShelfLabel(cover: nil, symbol: "heart.fill", title: String(localized: "我喜欢的音乐"), count: nil) }
            switch playlists {
            case .loading: HStack(spacing: 10) { ProgressView(); Text("正在拉取网易云歌单").foregroundStyle(.secondary) }
            case .failed(let kind): FailureView(kind: kind, retry: retry)
            case .ready(let list): ForEach(list, id: \.key) { item in Button { choose(item) } label: { ShelfLabel(cover: item.coverUrl, symbol: "music.note.list", title: item.title, count: item.trackCount) } }
            }
        }
        .buttonStyle(.plain)
    }
}

/// 往平台的歌单里加歌时，每张歌单的样子
struct ShelfLabel: View {
    let cover: String?
    let symbol: String
    let title: String
    let count: Int32?

    var body: some View {
        HStack(spacing: 14) {
            CoverImage(reference: cover, size: 46, cornerRadius: 8, symbol: symbol)
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                if let count { Text("\(count) 首").font(.subheadline).foregroundStyle(.secondary) }
            }
            .lineLimit(1)
            Spacer(minLength: 0)
        }
        .contentShape(.rect)
    }
}

/// 设置里的网易云红心和歌单收藏同步
struct FavoriteSyncSection: View {
    @State private var isRunning = false
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        Section {
            Picker("网易云歌曲收藏同步", selection: $settings.favoriteTarget) {
                Text("仅本地").tag(SyncFavoriteTarget.local)
                Text("仅网易云").tag(SyncFavoriteTarget.netease)
                Text("本地和网易云").tag(SyncFavoriteTarget.both)
            }
            .onChange(of: settings.favoriteTarget) { _, target in
                app.perform {
                    try await app.core.setFavoriteTarget(target: target)
                    if target != .local { run() }
                }
            }
            if settings.favoriteTarget != .local {
                Button { run() } label: {
                    HStack {
                        Text(isRunning ? "正在同步收藏" : "立即同步")
                        Spacer()
                        if isRunning { ProgressView() }
                    }
                }
                .disabled(isRunning)
            }
        } footer: { Text("两边同步会先合并已有收藏，之后同步新增和取消收藏。") }
        Section {
            Toggle("网易云歌单收藏同步", isOn: $settings.syncsNeteasePlaylists).onChange(of: settings.syncsNeteasePlaylists) { _, value in app.core.syncsNeteasePlaylists = value }
        } footer: { Text("在歌单详情或长按菜单中收藏、取消收藏时，同时更新网易云账号。已有收藏不受影响。") }
    }

    private func run() {
        guard !isRunning else { return }
        isRunning = true
        Task {
            defer { isRunning = false }
            await app.syncLikes(isManual: true)
        }
    }
}
