import NeriCore
import SwiftUI

/// 喜欢的歌和服务器同步的开关，在编辑服务器和听歌记录的页面里
struct ServerLikesSection: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        Section {
            Toggle("音乐服务器收藏同步", isOn: $settings.syncsServerLikes)
                .onChange(of: settings.syncsServerLikes) { _, isOn in app.servers.setSyncsLikes(isOn) }
            if settings.syncsServerLikes, let text = app.servers.likesStatus.text {
                Label { Text(text) } icon: { app.servers.likesStatus.icon }.font(.subheadline).foregroundStyle(.secondary)
            }
        } footer: {
            Text("让「我喜欢的音乐」和服务器上喜欢的歌曲保持一致，任一边喜欢或取消，另一边也会跟着变。其他来源的歌曲不受影响。")
        }
        .animation(Motion.gentle, value: app.servers.likesStatus)
        .animation(Motion.gentle, value: settings.syncsServerLikes)
    }
}

/// 服务器的“喜欢”页上，只有需要人知道的时候才出现
struct ServerLikesNotice: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let status = app.servers.likesStatus
        if app.settings.syncsServerLikes, status == .held || status == .failed, let text = status.text {
            Label { Text(text) } icon: { status.icon }
                .font(.footnote)
                .padding(14)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(.fill.quaternary, in: .rect(cornerRadius: 14, style: .continuous))
        }
    }
}

private extension ServerLikesStatus {
    var text: LocalizedStringKey? {
        switch self {
        case .syncing: "正在同步收藏…"
        case .synced: "收藏已同步"
        case .failed: "上次同步失败，下次打开应用或改动收藏时会再试"
        case .held: "服务器上一下子少了很多喜欢的歌，这里先全部留着。想加回服务器，请在“编辑服务器”里关掉再打开“音乐服务器收藏同步”；确实不要了，请在“我喜欢的音乐”里取消喜欢"
        default: nil
        }
    }

    @ViewBuilder
    var icon: some View {
        switch self {
        case .syncing: ProgressView().controlSize(.small)
        case .synced: Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
        default: Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange)
        }
    }
}

/// 给服务器上的歌打分。先问现在是几分，问到之前不能改，免得把原来的盖掉
struct RatingMenu: View {
    let song: Song
    @Environment(AppModel.self) private var app
    @State private var rating: Int32?

    var body: some View {
        Menu {
            Section("评分保存在服务器上") {
                Picker("评分", selection: .init(get: { rating ?? -1 }, set: set)) {
                    ForEach((1...5).reversed(), id: \.self) { value in Text(verbatim: String(repeating: "★", count: value)).tag(Int32(value)).accessibilityLabel("\(value) / 5 分") }
                }
                .disabled(rating == nil)
            }
            if let rating, rating > 0 { Button("清除评分", systemImage: "star.slash") { set(0) } }
        } label: {
            if let rating, rating > 0 { Label("评分：\(Int(rating)) / 5 分", systemImage: "star.fill") } else { Label("评分", systemImage: "star") }
        }
        .task(id: song.key) { rating = try? await app.core.servers.rating(song: song).int32Value }
    }

    private func set(_ value: Int32) {
        let before = rating
        rating = value
        app.perform {
            do {
                try await app.core.servers.setRating(song: song, rating: value)
                app.show(value == 0 ? "已清除评分" : "已评 \(Int(value)) 分", symbol: value == 0 ? "star.slash" : "star.fill")
            } catch {
                rating = before
                throw error
            }
        }
    }
}

/// 服务器上的歌单、专辑和歌手，“更多”菜单里多出来的几项
struct ServerListActions: View {
    let ref: CollectionRef
    @Binding var asks: ServerListQuestion?
    @Environment(AppModel.self) private var app

    var body: some View {
        if ref.kind != .genre {
            Section {
                Button("播放相似歌曲", systemImage: "infinity") { app.servers.playSimilar(to: ref) }
                if ref.kind != .artist { Button("生成公开链接", systemImage: "link") { app.servers.link(to: ref) } }
            }
        }
        if ref.kind == .playlist, ref.isEditable {
            Section {
                Button("重命名", systemImage: "pencil") { asks = .name }
                Button(ref.isPublic ? "设为仅自己可见" : "对其他用户公开", systemImage: ref.isPublic ? "lock" : "person.2") { app.servers.setPublic(ref, !ref.isPublic) }
                Button("从服务器删除", systemImage: "trash", role: .destructive) { asks = .deletion }
            }
        }
    }
}

enum ServerListQuestion { case name, deletion }

/// 改名和删除前的确认
struct ServerListQuestions: ViewModifier {
    let ref: CollectionRef
    @Binding var asks: ServerListQuestion?
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""

    func body(content: Content) -> some View {
        content
            .alert("重命名歌单", isPresented: shows(.name)) {
                TextField("歌单名称", text: $name)
                Button("取消", role: .cancel) {}
                Button("保存") { if !name.trimmed.isEmpty { app.servers.rename(ref, to: name.trimmed) } }
            }
            .alert("从服务器删除「\(ref.title)」？", isPresented: shows(.deletion)) {
                Button("删除", role: .destructive) { app.servers.delete(ref) { dismiss() } }
                Button("取消", role: .cancel) {}
            } message: { Text("其他客户端也会看不到它，而且无法撤销。里面的歌曲不会被删除。") }
            .onChange(of: asks) { if asks == .name { name = ref.title } }
    }

    private func shows(_ question: ServerListQuestion) -> Binding<Bool> { .init(get: { asks == question }, set: { if !$0 { asks = nil } }) }
}

/// 服务器上的专辑和歌手能加进“喜欢”。读到现在的样子之前、正在改的时候都不能点
struct ServerHeart: View {
    let ref: CollectionRef
    @Environment(AppModel.self) private var app
    @State private var isLiked: Bool?
    @State private var isChanging = false

    var body: some View {
        Button(isLiked == true ? "取消喜欢" : "喜欢", systemImage: isLiked == true ? "heart.fill" : "heart", action: toggle)
            .contentTransition(.symbolEffect(.replace))
            .disabled(isLiked == nil || isChanging)
            .haptic(.selection, trigger: isLiked == true)
            .task(id: app.servers.likeEdits(on: ref.serverId)) {
                guard !isChanging, let now = try? await app.core.servers.isStarred(ref: ref).boolValue, !Task.isCancelled else { return }
                isLiked = now
            }
    }

    private func toggle() {
        guard let before = isLiked else { return }
        (isLiked, isChanging) = (!before, true)
        app.perform {
            defer { isChanging = false }
            do { try await app.core.servers.setStarred(ref: ref, starred: !before) } catch {
                isLiked = before
                throw error
            }
        }
    }
}

/// 歌手页最下面：热门歌曲和相似歌手。来自服务器连接的外部服务，来得慢，所以不排在专辑前面
struct ServerArtistMore: View {
    let about: ServerArtistAbout
    let zoom: Namespace.ID

    var body: some View {
        if !about.songs.isEmpty {
            DetailShelf(section: .init(kind: .other, collections: [], songs: about.songs, title: String(localized: "热门歌曲"), more: nil), fillsPage: false, zoom: zoom)
        }
        if !about.similar.isEmpty {
            DetailShelf(section: .init(kind: .artists, collections: about.similar, songs: [], title: String(localized: "相似歌手"), more: nil), fillsPage: false, zoom: zoom)
        }
    }
}

/// 往服务器的歌单里加歌
struct ServerPlaylistTargets: View {
    let playlists: Loadable<[CollectionRef]>
    /// 选中的歌里有几首不是这台服务器的
    var skipped = 0
    let retry: () -> Void
    let create: (String) -> Void
    let choose: (CollectionRef) -> Void
    @State private var isNaming = false

    var body: some View {
        Section {
            Button { isNaming = true } label: { Label("在服务器上新建并添加", systemImage: "plus.circle.fill") }
                .modifier(ModPlaylistNaming(isPresented: $isNaming, action: "创建并添加", create: create))
            switch playlists {
            case .loading: ProgressView().frame(maxWidth: .infinity)
            case .failed(let kind): FailureView(kind: kind, retry: retry)
            case .ready(let list):
                ForEach(list, id: \.key) { item in
                    Button { choose(item) } label: { ShelfLabel(cover: item.coverUrl, symbol: item.symbol, title: item.title, count: item.trackCount) }.buttonStyle(.plain)
                }
            }
        } footer: {
            if skipped > 0 { Text("只有这台服务器上的歌能加进去，其余 \(skipped) 首会跳过") }
        }
        .listRowSeparator(.hidden)
    }
}
