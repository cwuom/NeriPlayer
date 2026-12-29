import NeriCore
import SwiftUI

extension ModFollow {
    /// 模组没有给按钮起名时，按要做的事来
    var label: LocalizedStringKey { title.map { "\($0)" } ?? (isLogin ? "登录" : "打开网页") }
}

extension Song {
    /// 出自哪个模组，不是模组的歌时为空
    var modId: String? {
        guard platform == .mod else { return nil }
        let parts = id.split(separator: ":", maxSplits: 2)
        return parts.count == 3 ? String(parts[1]) : nil
    }

    /// 本机的歌没有可以给别人的
    var canShare: Bool { shareURL != nil || platform == .mod }
}

extension AppModel {
    /// 来源在“放不了”旁边给的按钮
    func follow(_ kind: ErrorKind?, for song: Song?) -> ModFollow? {
        guard kind == .mod, let song else { return nil }
        return core.mods.deeds.follow(song: song)
    }

    /// 对这首歌的评论能做什么
    func commentRights(for song: Song) -> CommentRights {
        guard song.platform == .mod else { return CommentRights(canWrite: true, canLike: true, needsSignIn: !accounts.canComment(on: song)) }
        // 登录和授权变了，列表也会变
        _ = mods.list
        return core.comments.modRights(song: song) ?? CommentRights(canWrite: false, canLike: false, needsSignIn: false)
    }

    /// 现在用谁的身份在这首歌下面说话
    func commenter(on song: Song) -> String {
        switch song.platform {
        case .netease: accounts.netease?.userId ?? ""
        case .bilibili: accounts.bilibili?.userId ?? ""
        default: song.modId.flatMap(mods.source)?.owner ?? ""
        }
    }

    /// 平台把现在的请求当成谁发的，看得到什么、点没点过赞都跟着它。登录过期以后和没登录一样，写到一半的话仍然记在 `commenter` 名下
    func reader(on song: Song) -> String { song.platform == .mod || accounts.canComment(on: song) ? commenter(on: song) : "" }

    /// `seed` 不为空时从这首开始放相近的，为空时由平台自己选
    func roam(in source: String, from seed: Song? = nil) {
        guard !isListeningTogether else { return show("一起听的时候不能开漫游", symbol: "person.2") }
        player.choose()
        core.mods.radio.start(modId: source, seed: seed)
    }
}

/// 和平台账号同步什么。默认都关着，由用户决定要不要告诉平台
struct ModSyncSection: View {
    let mod: ModInfo
    /// 不在它自己的页面里时，要写明是哪个平台
    var isNamed = false
    @Environment(AppModel.self) private var app

    var body: some View {
        if !mod.syncs.isEmpty {
            Section {
                ForEach(mod.syncs, id: \.kind) { choice in
                    Toggle(isOn: .init(get: { choice.isOn }, set: { app.mods.core.deeds.setSynced(modId: mod.id, kind: choice.kind, isOn: $0) })) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(choice.kind == .likes ? "同步喜欢的歌曲" : "上报播放记录")
                            Text(choice.kind == .likes ? "在这里收藏的歌，账号里也会点喜欢，反过来也一样" : "听过的歌会记到你的账号里").font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                }
            } header: { if isNamed { Text(verbatim: mod.name) } else { Text("和账号同步") } }
        }
    }
}

/// 自己分了音质的来源，各选一档
struct ModQualityPickers: View {
    let place: ModQualityPlace
    @Environment(AppModel.self) private var app

    var body: some View {
        ForEach(app.mods.qualities, id: \.modId) { choice in
            Picker(selection: .init(get: { choice.picked[place] ?? "" }, set: { app.mods.core.deeds.setQuality(modId: choice.modId, place: place, level: $0.isEmpty ? nil : $0) })) {
                Text("跟随应用的设置").tag("")
                ForEach(choice.levels.reversed(), id: \.id) { level in
                    VStack {
                        Text(level.name)
                        if let detail = level.detail { Text(verbatim: detail) }
                    }
                    .tag(level.id)
                }
            } label: { Text(verbatim: choice.name) } currentValueLabel: {
                Text(choice.levels.first { $0.id == choice.picked[place] }?.name ?? String(localized: "跟随应用的设置"))
            }
        }
    }
}

extension ModLevelChoice {
    var name: String { title ?? quality.map { String(localized: $0.title(on: .netease)) } ?? id }
}

/// 媒体库里让平台自己选歌一直放下去的那一行
struct ModStationRow: View {
    let source: ModSource
    @Environment(AppModel.self) private var app

    var body: some View {
        let state = app.mods.station, isMine = state.modId == source.id && state.seed == nil
        Button { if isMine { app.core.mods.radio.stop() } else { app.roam(in: source.id) } } label: {
            HStack(spacing: 14) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(isMine && !state.isStarting ? "结束漫游" : "开始漫游").font(.headline)
                    Text("一直放下去，直到你停止").font(.subheadline).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
                Group {
                    if isMine, state.isStarting { ProgressView() } else { Image(systemName: isMine ? "stop.fill" : "infinity").contentTransition(.symbolEffect(.replace)) }
                }
                .font(.title3.weight(.semibold)).foregroundStyle(.tint).frame(width: 44, height: 44).background(.tint.opacity(0.14), in: .circle)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 14)
            .background(.fill.quaternary, in: .rect(cornerRadius: 20, style: .continuous))
            .contentShape(.rect)
        }
        .buttonStyle(.pressable(0.98))
        .disabled(state.isStarting)
        .padding(.horizontal, 20)
        .animation(Motion.snappy, value: state)
        .haptic(.impact(weight: .light), trigger: isMine)
    }
}

/// 账号里收藏的专辑或者关注的歌手，由平台一页一页给
struct ModSavedRows: View {
    let source: ModSource
    let showsArtists: Bool
    let key: String
    let zoom: Namespace.ID
    @Environment(AppModel.self) private var app
    @State private var state = Loadable<[CollectionRef]>.loading
    /// 后面还有时是下一页的页码
    @State private var next: Int32?
    @State private var loaded: String?
    @State private var attempt = 0
    @State private var isLoadingMore = false
    /// 每次从头取都是新的一张。等下一页时刷新过，取回来的就不能再接上去
    @State private var list = UUID()

    var body: some View {
        VStack(spacing: 14) {
            switch state {
            case .loading: RowPlaceholder()
            case .failed(let kind): FailureView(kind: kind, source: source.id) { attempt += 1 }.padding(.top, 30)
            case .ready(let list) where list.isEmpty: ContentUnavailableView("这里还是空的", systemImage: showsArtists ? "music.microphone" : "square.stack").padding(.top, 30)
            case .ready(let list):
                CollectionRows(items: list, zoom: zoom)
                if let next {
                    Button { more(next) } label: {
                        Group { if isLoadingMore { ProgressView() } else { Text("加载更多").font(.subheadline.weight(.medium)) } }.frame(maxWidth: .infinity, minHeight: 44).contentShape(.rect)
                    }
                    .disabled(isLoadingMore)
                }
            }
        }
        .task(id: "\(key)-\(attempt)") {
            guard loaded != key else { return }
            do {
                let page = try await page(1)
                guard !Task.isCancelled else { return }
                (list, isLoadingMore) = (UUID(), false)
                loaded = key
                next = page.hasMore ? 2 : nil
                withAnimation(Motion.gentle) { state = .ready(page.collections) }
            } catch {
                guard !error.isCancellation, !Task.isCancelled else { return }
                withAnimation(Motion.gentle) { state = .failed(error.kind) }
            }
        }
    }

    private func page(_ number: Int32) async throws -> SearchPage {
        try await app.mods.core.sources.saved(sourceId: source.id, isArtists: showsArtists, page: number)
    }

    private func more(_ number: Int32) {
        isLoadingMore = true
        let asked = list
        app.perform {
            defer { if asked == list { isLoadingMore = false } }
            let page = try await page(number)
            guard asked == list, let rows = state.value else { return }
            next = page.hasMore ? number + 1 : nil
            let known = Set(rows.map(\.key)), fresh = page.collections.filter { !known.contains($0.key) }
            // 有的接口一直说还有下一页，却再也给不出新的
            if fresh.isEmpty { next = nil }
            withAnimation(Motion.gentle) { state = .ready(rows + fresh) }
        }
    }
}
