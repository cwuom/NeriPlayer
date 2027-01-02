import NeriCore
import SwiftUI

/// 歌曲列表里的一行。点一下从这首开始放，长按出完整菜单
struct SongRow: View {
    let song: Song
    var number: Int?
    /// 编号是名次，前三名用主题色
    var isRanked = false
    /// 专辑里每首封面都一样，只显示序号
    var showsCover = true
    var detail: String?
    var showsDuration = false
    /// 播客的一期：标题都长，占两行，时长挪到第二行小字里
    var isEpisode = false
    /// 第三行小字，例如每日推荐的理由
    var note: String?
    /// 靠歌词找到的，第三行写对上的那一句
    var lyric: LyricFinding?
    /// 行尾换成“在歌单中查看”，按住仍有完整的菜单
    var showsPlace = false
    /// 多选时整行只负责勾选，不播放也不出菜单
    var isSelecting = false
    let play: () -> Void

    @Environment(AppModel.self) private var app
    @Environment(\.dynamicTypeSize) private var typeSize
    /// 播客的标题长；字很大时歌名也只看得见两三个字。这时标题占两行，时长挪到下面的小字里
    private var isRoomy: Bool { isEpisode || typeSize.isAccessibilitySize }

    /// 最外面固定只有一个视图。这里直接写 `if` 的话，列表不知道每首歌占几个，取第几行都要从头数一遍，
    /// 几千首的歌单滑到后面每一帧都要数上千行
    var body: some View {
        let isCurrent = app.player.isCurrent(song)
        // 整行按钮和“更多”并排放，嵌套在一起时点“更多”可能变成播放
        HStack(spacing: 4) {
            if isSelecting { summary(isCurrent).padding(.trailing, 12) } else { buttons(isCurrent) }
        }
        .buttonStyle(.plain)
        .heldMenu(covers: [song.coverUrl].compactMap { $0 }, title: Text(verbatim: song.title), detail: Text(verbatim: song.artistLine)) {
            if !isSelecting { SongMenu(song: song) }
        }
        .swipeActions(edge: .leading) {
            if !isSelecting {
                Button("接下来播放", systemImage: "text.line.first.and.arrowtriangle.forward") { app.playNext([song]) }
                    .tint(.indigo)
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            if !isSelecting {
                let liked = app.isFavorite(song)
                Button(liked ? "取消喜欢" : "喜欢", systemImage: liked ? "heart.slash" : "heart") { app.toggleFavorite(song) }
                    .tint(.pink)
            }
        }
    }

    private func summary(_ isCurrent: Bool) -> some View {
        HStack(spacing: 12) {
            leading(isCurrent)
            titles(isCurrent)
            Spacer(minLength: 0)
            DownloadIndicator(song: song)
            if showsDuration, !isRoomy, song.durationMs > 0 {
                Text(clock(song.durationMs)).font(.footnote.monospacedDigit()).foregroundStyle(.tertiary)
            }
        }
        .contentShape(.rect)
    }

    @ViewBuilder
    private func buttons(_ isCurrent: Bool) -> some View {
        Button { if let reason = song.blockedReason { app.refuse(reason) } else { play() } } label: { summary(isCurrent).opacity(song.blockedReason == nil ? 1 : 0.45) }
            .accessibilityAddTraits(isCurrent ? .isSelected : [])
        if showsPlace, let lyric { LyricPlaceButton(finding: lyric) } else { MoreButton(song: song) }
    }

    private func titles(_ isCurrent: Bool) -> some View {
        let length = isEpisode || showsDuration && isRoomy, time = length && song.durationMs > 0 ? clock(song.durationMs) : ""
        // 放不了的歌也照样写时长，和行尾有时长时一样
        let line = [time, song.blockedReason ?? detail ?? song.artistLine].filter { !$0.isEmpty }.joined(separator: " · ")
        let isDownloaded = app.downloads.isDownloaded(song)
        return VStack(alignment: .leading, spacing: 3) {
            Text(song.title)
                .font(.body)
                .foregroundStyle(isCurrent ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary))
                .lineLimit(isRoomy ? 2 : 1)
            songSubtitle(song, line: line, isDownloaded: isDownloaded, lines: song.blockedReason != nil && typeSize.isAccessibilitySize ? 2 : 1)
            if let note { Text(note).font(.caption).foregroundStyle(.tint).lineLimit(1) }
            if let lyric { LyricReason(finding: lyric) }
        }
        .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
    }

    @ViewBuilder
    private func leading(_ isCurrent: Bool) -> some View {
        if let number {
            ZStack {
                if isCurrent, !showsCover {
                    PlayingBars(isActive: app.player.isAdvancing, color: app.accentColor)
                } else {
                    Text(number, format: .number.grouping(.never))
                        .font(isRanked ? .subheadline.weight(.bold).monospacedDigit() : .footnote.monospacedDigit())
                        .foregroundStyle(isCurrent || isRanked && number <= 3 ? AnyShapeStyle(.tint) : isRanked ? AnyShapeStyle(.secondary) : AnyShapeStyle(.tertiary))
                        .lineLimit(1)
                        .minimumScaleFactor(0.6)
                        .dynamicTypeSize(...rankSize(number))
                }
            }
            .frame(width: showsCover ? 24 : 30)
            .padding(.trailing, showsCover ? -4 : 0)
        }
        if showsCover {
            CoverImage(reference: song.coverUrl, size: 48, cornerRadius: 7, symbol: song.symbol)
                .overlay {
                    if isCurrent {
                        RoundedRectangle(cornerRadius: 7, style: .continuous).fill(.black.opacity(0.45))
                        PlayingBars(isActive: app.player.isAdvancing)
                    }
                }
        }
    }
}

/// 歌名下面那一行
@ViewBuilder
func songSubtitle(_ song: Song, line: String, isDownloaded: Bool, lines: Int = 1) -> some View {
    // 没有标签的本机文件不知道歌手，歌名要居中，不能空出一行
    if isDownloaded || song.requiresMembership || !line.isEmpty || !song.badges.isEmpty {
        HStack(spacing: 5) {
            if isDownloaded {
                Image(systemName: "arrow.down.circle.fill")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .accessibilityLabel("已下载")
            }
            if song.requiresMembership { Badge("VIP") }
            ForEach(song.badges.prefix(3), id: \.text) { Badge($0.text, tone: $0.tone) }
            Text(line)
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .lineLimit(lines)
        }
    }
}

extension View {
    /// 用在歌曲列表上：滑动时新露出来的行先不建“更多”菜单，停下来再补上。菜单占了一行将近一半的开销
    func buildsRowMenusAtRest() -> some View { modifier(RowMenusAtRest()) }
}

private struct RowMenusAtRest: ViewModifier {
    @State private var rest = ScrollRest()

    func body(content: Content) -> some View {
        content
            .environment(rest)
            .onScrollPhaseChange { _, phase in rest.isResting = phase == .idle }
    }
}

@Observable
private final class ScrollRest {
    var isResting = true
}

/// 一行右边的“更多”
private struct MoreButton: View {
    let song: Song
    @Environment(ScrollRest.self) private var rest: ScrollRest?
    @Environment(\.isMeasuring) private var isMeasuring
    /// 建过就一直留着，再滑起来时不拆
    @State private var isBuilt = false

    var body: some View {
        if !isMeasuring, isBuilt || rest?.isResting != false {
            Menu { SongMenu(song: song) } label: { dots }
                .accessibilityLabel("更多操作")
                .onAppear { isBuilt = true }
        } else { dots }
    }

    private var dots: some View {
        Image(systemName: "ellipsis")
            .font(.body)
            .foregroundStyle(.secondary)
            .frame(width: 36, height: 44)
            .contentShape(.rect)
    }
}

/// 下载进度的小圆环，没有任务时不占位置
private struct DownloadIndicator: View {
    let song: Song
    @Environment(AppModel.self) private var app

    var body: some View {
        switch app.downloads.state(of: song) {
        case .waiting:
            ProgressView().controlSize(.mini)
        case .running(let fraction):
            Circle()
                .trim(from: 0, to: max(0.04, fraction))
                .stroke(.tint, style: .init(lineWidth: 2, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .background { Circle().stroke(.fill.secondary, lineWidth: 2) }
                .frame(width: 16, height: 16)
                .animation(.linear(duration: 0.3), value: fraction)
        case .failed:
            Image(systemName: "exclamationmark.circle").font(.footnote).foregroundStyle(.orange)
        case nil:
            EmptyView()
        }
    }
}

struct Badge: View {
    private let text: String
    private let tone: String?
    @Environment(AppModel.self) private var app

    /// `tone` 是模组写的颜色名字，认不出来时和平常的一样
    init(_ text: String, tone: String? = nil) { (self.text, self.tone) = (text, tone) }

    var body: some View {
        let role: String? = switch tone {
        case "primary", "info": "primary"
        case "secondary", "success": "secondary"
        case "tertiary", "warning": "tertiary"
        case "error", "danger": "error"
        default: nil
        }
        let color = role.map { app.palette(.white).color(.init(role: $0, argb: nil, alpha: 1)) } ?? .secondary
        Text(verbatim: text)
            .font(.system(size: 9, weight: .semibold))
            .foregroundStyle(color)
            .lineLimit(1)
            .padding(.horizontal, 4)
            .padding(.vertical, 1.5)
            .overlay { RoundedRectangle(cornerRadius: 3.5).strokeBorder(color.opacity(0.5), lineWidth: 0.8) }
            .fixedSize()
    }
}

/// 以后别再推荐和播放这首歌或这位歌手
private struct DislikeMenu: View {
    let song: Song
    @Environment(AppModel.self) private var app

    var body: some View {
        Menu("不喜欢", systemImage: "hand.thumbsdown") {
            let isMarked = app.dislikes.contains { !$0.isArtist && $0.key == song.key }
            Button(isMarked ? "已标记不喜欢" : "不喜欢这首歌", systemImage: isMarked ? "checkmark" : "music.note") { app.toggleDislike(song) }
            ForEach(song.artists, id: \.name) { artist in
                let isMarked = app.dislikes.contains { $0.isArtist } && app.core.dislikes.isArtistMarked(artist: artist, song: song)
                Button("不喜欢歌手：\(artist.name)", systemImage: isMarked ? "checkmark" : "music.microphone") {
                    app.toggleDislike(artist, song: song)
                }
            }
        }
    }
}

extension EnvironmentValues {
    /// 听歌识曲找来的歌，标题往往是视频的。菜单里真要用它时，先从这里换成记好了正经歌名的那一首
    @Entry var settledSong: (() async throws -> Song)?
}

/// 歌曲菜单，长按和“更多”按钮共用
struct SongMenu: View {
    let song: Song
    var showsQueueActions = true

    @Environment(\.settledSong) private var settled
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router

    var body: some View {
        // 在别人手机里的歌，这边收不进歌单，也下不了
        if song.isBorrowed { copyButton } else { actions }
    }

    private func playNow() {
        guard let settled else { return app.player.playNow(song) }
        app.perform { try await app.player.playNow(settled) }
    }

    /// 要放、要收、要下载之前，先换成可以用的那一首
    private func use(_ action: @escaping (Song) -> Void) {
        guard let settled else { return action(song) }
        app.perform { action(try await settled()) }
    }

    private var copyButton: some View {
        Button("复制歌名和歌手", systemImage: "doc.on.doc") {
            copyText([song.title, song.artist].filter { !$0.isEmpty }.joined(separator: " - "), app: app)
        }
    }

    @ViewBuilder
    private var actions: some View {
        if showsQueueActions {
            Section {
                Button("立刻播放，保留列表", systemImage: "play") { playNow() }
                Button("接下来播放", systemImage: "text.line.first.and.arrowtriangle.forward") { use { app.playNext([$0]) } }
                Button("加到播放列表末尾", systemImage: "text.append") { use { app.enqueue([$0]) } }
            }
        }
        Section {
            let liked = app.isFavorite(song)
            Button(liked ? "取消喜欢" : "喜欢", systemImage: liked ? "heart.slash" : "heart") { use { app.toggleFavorite($0) } }
            Button("添加到歌单…", systemImage: "text.badge.plus") { use { router.addingToPlaylist = AddRequest(songs: [$0]) } }
            if song.canDownload {
                if app.downloads.isDownloaded(song) {
                    Button("删除下载", systemImage: "trash", role: .destructive) {
                        app.perform {
                            try await app.downloads.delete(song)
                            app.show("已删除下载", symbol: "trash", action: .init(title: "重新下载") { app.download([song]) })
                        }
                    }
                } else {
                    Button("下载歌曲", systemImage: "arrow.down.circle") { use { app.download([$0]) } }
                }
            }
            if !song.isStation { Button("预处理…", systemImage: "clock.badge.checkmark") { use { router.preparing = PrepareRequest(songs: [$0]) } } }
        }
        Section {
            if let album = song.albumRef, app.mods.opens(album) { Button("查看专辑", systemImage: "square.stack") { router.open(.collection(album)) } }
            ForEach(song.artistRefs.filter(app.mods.opens), id: \.key) { artist in
                Button(song.platform == .bilibili ? "查看 UP 主：\(artist.title)" : "查看歌手：\(artist.title)", systemImage: "music.microphone") { router.open(.collection(artist)) }
            }
            if song.platform == .netease {
                Button("相似歌曲", systemImage: "wand.and.stars") { router.open(.similar(song)) }
            }
            if let source = song.modId, app.mods.core.radio.canStart(seed: song) {
                Button("播放相似歌曲", systemImage: "infinity") { app.roam(in: source, from: song) }
            }
            if song.serverId != nil, !song.isStation {
                Button("播放相似歌曲", systemImage: "infinity") { app.servers.playSimilar(to: song) }
                RatingMenu(song: song)
                Button("生成公开链接", systemImage: "link") { app.servers.link(to: song) }
            }
            if song.platform == .netease { DislikeMenu(song: song) }
            if song.platform == .bilibili {
                Button("查看全部分 P", systemImage: "list.number") {
                    router.open(.collection(.make(platform: .bilibili, kind: .video, id: song.id, title: song.album.isEmpty ? song.title : song.album, coverUrl: song.coverUrl)))
                }
            }
        }
        Section {
            if app.core.comments.isAvailable(song: song) { sheet("评论", "text.bubble", .comments) }
            Menu("歌曲资料", systemImage: "info.circle") {
                sheet("歌曲信息", "info.circle", .info)
                if !song.isStation { sheet("情绪与高潮", "waveform.path.ecg", .insight) }
                if song.platform == .netease { sheet("歌曲百科", "book.closed", .encyclopedia) }
                if !song.isStation { sheet("编辑歌曲信息", "pencil", .edit) }
                copyButton
            }
            if song.canShare { SongShareLink(song: song) { Label("分享", systemImage: "square.and.arrow.up") } }
        }
        if app.mods.hasMenu { ModMenuSection(about: app.mods.core.about(song: song)) }
    }

    private func sheet(_ title: LocalizedStringKey, _ symbol: String, _ kind: SongSheetRequest.Kind) -> some View {
        Button(title, systemImage: symbol) { router.songSheet = SongSheetRequest(kind: kind, song: song) }
    }
}
