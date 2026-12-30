import NeriCore
import SwiftUI

/// 歌曲评论。登录后可以点赞、回复和发言
struct CommentsSheet: View {
    let song: Song
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var sort = CommentSort.hot
    @State private var feed = CommentFeed()
    @State private var path: [CommentThread] = []
    @State private var likes = CommentLikes()

    var body: some View {
        NavigationStack(path: $path) {
            CommentList(song: song, feed: feed, open: { path.append(CommentThread(root: $0, reader: app.reader(on: song))) }, reload: showNewest) {
                VStack(alignment: .leading, spacing: 18) {
                    SongHeading(song: song)
                    let sorts = app.core.comments.sorts(song: song)
                    if sorts.count > 1 {
                        Picker("排序", selection: $sort) { ForEach(sorts, id: \.self) { Text($0.title).tag($0) } }.pickerStyle(.segmented)
                    }
                }
                .padding(.vertical, 6)
            }
            .navigationTitle(feed.total > 0 ? "评论 \(compactCount(feed.total))" : "评论")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
            .navigationDestination(for: CommentThread.self) { thread in
                // 在回复页里登录以后，外面那张列表重新读过，自己点没点过赞以新的为准
                CommentThreadPage(song: song, root: feed.comments.first { $0.id == thread.root.id } ?? thread.root, opener: thread.reader)
            }
        }
        .environment(likes)
        .onChange(of: app.reader(on: song)) { likes.restart() }
        // 登录以后看得到的多一些，也才有自己点过的赞
        .task(id: Query(sort: sort, reader: app.reader(on: song))) {
            let core = app.core, song = song, sort = sort
            await feed.restart { try await core.comments.page(song: song, sort: sort, page: $0, cursor: $1) }
        }
        .presentationDetents([.medium, .large])
    }

    private struct Query: Equatable { let sort: CommentSort; let reader: String }

    /// 刚发出去的排在“最新”里
    private func showNewest() {
        if sort != .newest, app.core.comments.sorts(song: song).contains(.newest) { sort = .newest } else { Task { await feed.again() } }
    }
}

private struct CommentThread: Hashable {
    let root: SongComment
    /// 点开时登录的是谁
    let reader: String
}

/// 一条评论下的全部回复
private struct CommentThreadPage: View {
    let song: Song
    let root: SongComment
    let opener: String
    @Environment(AppModel.self) private var app
    @State private var feed = CommentFeed()
    /// 读这些回复时登录的是谁
    @State private var reader: String?

    var body: some View {
        CommentList(song: song, feed: feed, replyingTo: root, reload: { Task { await feed.again() } }) {
            // 主评论不在外面那张列表的第一页时，登录以后点没点过赞只有这里问得到
            CommentRow(song: song, comment: feed.root ?? root, isStale: opener != app.reader(on: song) && feed.isLoading && feed.comments.isEmpty).padding(.vertical, 4)
        }
        .navigationTitle("回复")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: app.reader(on: song)) {
            guard feed.comments.isEmpty || reader != app.reader(on: song) else { return }
            reader = app.reader(on: song)
            feed.forgetRoot()
            let core = app.core, song = song, id = root.id
            await feed.restart { try await core.comments.replies(song: song, rootId: id, page: $0, cursor: $1) }
        }
    }
}

/// 在这里点过的赞，按评论记着：列表里点了，进到回复页顶上那条也是点过的
@Observable
final class CommentLikes {
    private(set) var marks: [String: Bool] = [:]
    /// 正在告诉平台的那几条。列表和回复页里是同一条，不能两边各发一次
    private(set) var sending: Set<String> = []
    @ObservationIgnored private var turn = 0

    /// 换了账号从头记起。上一个人还没得到回音的那几下，后面怎么样都不再写进来
    func restart() {
        turn += 1
        (marks, sending) = ([:], [])
    }

    /// 先变样子，平台没答应再退回去，用 `failed` 说一声。这期间换过账号就都不管了
    @discardableResult
    func set(_ id: String, _ isLiked: Bool, tell: @escaping () async throws -> Void, failed: @escaping (any Error) -> Void) -> Task<Void, Never> {
        let turn = turn
        marks[id] = isLiked
        sending.insert(id)
        return Task {
            var failure: (any Error)?
            do { try await tell() } catch { failure = error }
            guard turn == self.turn else { return }
            sending.remove(id)
            guard let failure else { return }
            marks[id] = !isLiked
            failed(failure)
        }
    }
}

/// 一页接一页往下读
@Observable
final class CommentFeed {
    typealias Fetch = (Int32, String?) async throws -> CommentPage

    private(set) var comments: [SongComment] = []
    private(set) var total: Int64 = 0
    /// 读回复时平台一起给的主评论
    private(set) var root: SongComment?
    /// 在列表里直接回复了谁几条，平台给的回复数还没算上
    private(set) var replied: [String: Int] = [:]
    private(set) var hasMore = false
    private(set) var isLoading = true
    private(set) var failure: ErrorKind?
    @ObservationIgnored private var page: Int32 = 0
    @ObservationIgnored private var cursor: String?
    @ObservationIgnored private var fetch: Fetch?
    /// 每次从头读都是新的一张。换排序、换账号以后，前一张迟到的结果不能混进来
    @ObservationIgnored private(set) var turn = 0

    func restart(_ fetch: @escaping Fetch) async {
        self.fetch = fetch
        turn += 1
        (comments, replied, page, cursor, hasMore, failure) = ([], [:], 0, nil, false, nil)
        await load()
    }

    /// 换了账号，上一个人点没点过赞不算数
    func forgetRoot() { root = nil }

    func more() async {
        guard hasMore, !isLoading else { return }
        await load()
    }

    func retry() async { await load() }

    func again() async { if let fetch { await restart(fetch) } }

    /// 刚发出去的排在最前面。`turn` 是发送时的那一张，等的时候重新读过，这条就可能已经在里面了，不再加
    func insert(_ comment: SongComment, into turn: Int) -> Bool {
        guard turn == self.turn else { return false }
        withAnimation(Motion.gentle) { comments.insert(comment, at: 0) }
        total += 1
        return true
    }

    func addReply(to id: String, in turn: Int) {
        guard turn == self.turn else { return }
        withAnimation(Motion.gentle) { replied[id, default: 0] += 1 }
    }

    private func load() async {
        guard let fetch else { return }
        let turn = turn
        isLoading = true
        failure = nil
        do {
            let next = try await fetch(page + 1, cursor)
            guard turn == self.turn else { return }
            page += 1
            cursor = next.cursor
            let known = Set(comments.map(\.id))
            let fresh = next.comments.filter { !known.contains($0.id) }
            withAnimation(Motion.gentle) { comments += fresh }
            if next.total > 0 { total = next.total }
            if let latest = next.root { root = latest }
            // 有的接口一直说还有下一页，却再也给不出新的
            hasMore = next.hasMore && !fresh.isEmpty
        } catch {
            guard turn == self.turn, !error.isCancellation else { return }
            failure = error.kind
        }
        isLoading = false
    }
}

private struct CommentList<Header: View>: View {
    let song: Song
    let feed: CommentFeed
    var replyingTo: SongComment?
    var open: ((SongComment) -> Void)?
    /// 平台没有把刚发的那条还回来时，重新读一遍
    let reload: () -> Void
    @ViewBuilder let header: Header

    @Environment(AppModel.self) private var app
    /// 没发出去的话先留着，关掉再打开还在
    private let drafts = CommentDrafts.shared
    @State private var login: LoginSite?
    @State private var modLogin: ModSignInRequest?
    @FocusState private var isWriting: Bool

    /// 每首歌、每一楼各记一份。换了账号，前一个人写到一半的不能让后一个人发出去
    private var place: String { "\(app.commenter(on: song))|\(song.key)|\(replyingTo?.id ?? "")" }
    private var draft: CommentDrafts.Draft { drafts[place] }

    private var rights: CommentRights { app.commentRights(for: song) }
    private var canWrite: Bool { rights.canWrite && !rights.needsSignIn }
    private var limit: Int { Int(app.core.comments.lengthLimit(song: song)) }

    var body: some View {
        List {
            header.listRowSeparator(.hidden)
            ForEach(feed.comments, id: \.id) { comment in
                CommentRow(song: song, comment: comment, replies: Int(comment.replyCount) + (feed.replied[comment.id] ?? 0), open: open.map { open in { open(comment) } }, reply: canWrite ? { begin(comment) } : nil)
                    .onAppear { if comment.id == feed.comments.last?.id { Task { await feed.more() } } }
                    .alignmentGuide(.listRowSeparatorLeading) { _ in 52 }
            }
            footer.frame(maxWidth: .infinity).listRowSeparator(.hidden)
        }
        .listStyle(.plain)
        .scrollDismissesKeyboard(.interactively)
        .safeAreaInset(edge: .bottom) { if canWrite { composer } else if feed.failure != .unavailable, rights.needsSignIn, rights.canWrite || rights.canLike { invitation } }
        .sheet(item: $login) { SignInSheet(site: $0) }
        .sheet(item: $modLogin) { request in if let mod = app.mods.info(request.id) { ModSignInSheet(mod: mod) } }
    }

    @ViewBuilder
    private var footer: some View {
        if let failure = feed.failure {
            if failure == .unavailable {
                ContentUnavailableView("看不了评论", systemImage: "bubble", description: Text("评论区已经关闭，或者没有对外开放"))
            } else {
                // 模组没取到评论的原因单独记着
                FailureView(kind: failure, source: song.modId.map { "\($0)/comments" }) { Task { await feed.retry() } }
            }
        } else if feed.isLoading {
            ProgressView().padding(.vertical, 24)
        } else if feed.comments.isEmpty {
            ContentUnavailableView("还没有评论", systemImage: "bubble")
        } else if !feed.hasMore {
            Text("没有更多了").font(.footnote).foregroundStyle(.tertiary).padding(.vertical, 12)
        }
    }

    private var prompt: LocalizedStringKey {
        if let target = draft.target { return "回复 \(target.userName)" }
        return replyingTo == nil ? "说点什么" : "写回复"
    }

    private var invitation: some View {
        HStack(spacing: 12) {
            Text(song.platform == .bilibili ? "登录后能看到全部评论，也能点赞和回复" : "登录后可以点赞和评论").font(.subheadline).foregroundStyle(.secondary)
            Spacer(minLength: 0)
            Button("登录") { if let id = song.modId { modLogin = .init(id: id) } else { login = LoginSite(song.platform) } }.buttonStyle(.borderedProminent).buttonBorderShape(.capsule).oneLine()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(.bar)
    }

    private var composer: some View {
        let place = place, draft = draft, left = limit - draft.text.count
        return VStack(alignment: .leading, spacing: 6) {
            // 写了字以后就看不到提示了，要一直看得出是在回复谁
            if let target = draft.target, !draft.text.isEmpty {
                HStack(spacing: 4) {
                    Text("回复 \(target.userName)").lineLimit(1)
                    Button { drafts[place].target = nil } label: { Image(systemName: "xmark.circle.fill").frame(width: 32, height: 32).contentShape(.rect) }
                        .buttonStyle(.plain)
                        .disabled(draft.isSending)
                        .accessibilityLabel("取消")
                }
                .font(.footnote)
                .foregroundStyle(.secondary)
                .padding(.leading, 14)
                .padding(.vertical, -6)
            }
            writing(place, draft, left: left)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(.bar)
        .onChange(of: isWriting) { _, writing in if !writing, drafts[place].text.isEmpty { drafts[place].target = nil } }
    }

    private func writing(_ place: String, _ draft: CommentDrafts.Draft, left: Int) -> some View {
        HStack(alignment: .bottom, spacing: 8) {
            TextField(prompt, text: Binding { drafts[place].text } set: { drafts[place].text = $0 }, axis: .vertical)
                .lineLimit(1...5)
                .focused($isWriting)
                .padding(.horizontal, 14)
                .padding(.vertical, 9)
                .background(.fill.tertiary, in: .rect(cornerRadius: 20))
            VStack(spacing: 4) {
                // 快写满时才提醒还能写几个字
                if left <= 20 { Text(left, format: .number).font(.caption2.monospacedDigit()).foregroundStyle(left < 0 ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary)) }
                Button { send() } label: {
                    Group {
                        if draft.isSending { ProgressView() } else { Image(systemName: "arrow.up.circle.fill").font(.system(size: 32)).symbolRenderingMode(.hierarchical) }
                    }
                    .frame(width: 34, height: 34)
                }
                .disabled(draft.isSending || left < 0 || draft.trimmed.isEmpty)
                .accessibilityLabel("发送")
            }
        }
    }

    private func begin(_ comment: SongComment) {
        // 上一条还在发，这时换人会分不清框里的字是给谁的
        if !draft.isSending { drafts[place].target = comment }
        isWriting = true
    }

    private func send() {
        let place = place, account = app.commenter(on: song), list = feed.turn, text = draft.trimmed, addressee = draft.target
        // 在回复页里都挂在这条主评论下；在列表里回复别人，主评论就是那个人的这条
        let root = replyingTo ?? addressee
        let parent = addressee ?? replyingTo
        drafts[place].isSending = true
        Task {
            defer { drafts[place].isSending = false }
            do {
                let sent = try await app.core.comments.send(song: song, text: text, rootId: root?.id, parentId: parent?.id, userId: account)
                let isListed = replyingTo != nil || addressee == nil
                let isShown = isListed && sent.map { feed.insert($0, into: list) } == true
                if !isShown { app.show("已发送") }
                // 等的时候换过排序或账号，那张新的列表已经是后来读的了
                if isListed, sent == nil, list == feed.turn { reload() }
                if !isListed, let addressee { feed.addReply(to: addressee.id, in: list) }
                // 等的时候又写了别的，那是下一条的，不能一起清掉
                guard drafts[place].trimmed == text else { return }
                (drafts[place].text, drafts[place].target) = ("", nil)
                if place == self.place { isWriting = false }
            } catch {
                // 断在半路时可能已经发出去了，不能自动再发一遍
                if [.offline, .timeout].contains(error.kind) { app.show("没收到平台的回应，先刷新看看有没有发出去", symbol: "exclamationmark.bubble") } else { app.report(error) }
            }
        }
    }
}

/// 没发出去的话，退出应用就不留了。面板关掉再打开，正在发的那条也还是同一份，不会让人再发一遍
@Observable
final class CommentDrafts {
    struct Draft {
        var text = ""
        /// 回复谁也一起记着，不然再打开时发出去的就成了单独一条
        var target: SongComment?
        var isSending = false

        var trimmed: String { text.trimmed }
        fileprivate var isBlank: Bool { text.isEmpty && target == nil && !isSending }
    }

    static let shared = CommentDrafts()
    private var kept: [String: Draft] = [:]

    subscript(place: String) -> Draft {
        get { kept[place] ?? Draft() }
        set { kept[place] = newValue.isBlank ? nil : newValue }
    }
}

private struct CommentRow: View {
    let song: Song
    let comment: SongComment
    var replies = 0
    /// 刚换了账号，点没点过赞还在问
    var isStale = false
    var open: (() -> Void)?
    var reply: (() -> Void)?

    @Environment(AppModel.self) private var app
    @Environment(CommentLikes.self) private var marks

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            CoverImage(reference: comment.avatarUrl, size: 36, cornerRadius: 18, symbol: "person.fill")
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 6) {
                    Text(comment.userName).font(.subheadline.weight(.medium)).foregroundStyle(.secondary).lineLimit(1)
                    if comment.userLevel > 0 { Badge("LV\(comment.userLevel)") }
                }
                CommentText(text: comment.text, emotes: comment.emotes).font(.body).textSelection(.enabled)
                if let name = comment.quotedName {
                    Text(comment.quotedText.map { "@\(name)：\($0)" } ?? String(localized: "@\(name)：这条评论已经删除"))
                        .font(.footnote).foregroundStyle(.secondary).lineLimit(3)
                        .padding(10).frame(maxWidth: .infinity, alignment: .leading)
                        .background(.fill.quaternary, in: .rect(cornerRadius: 10))
                }
                if !comment.pictures.isEmpty { CommentPictures(pictures: comment.pictures) }
                actions
                if let open, replies > 0 { thread(open) }
            }
        }
        .padding(.vertical, 6)
        .contextMenu {
            Button("复制", systemImage: "doc.on.doc") { copyText(comment.text, app: app) }
            if let reply { Button("回复", systemImage: "arrowshape.turn.up.left", action: reply) }
        } preview: {
            Text(verbatim: comment.text).lineLimit(10).padding(16).frame(width: 300, alignment: .leading).background(Color(.secondarySystemGroupedBackground))
        }
    }

    private var actions: some View {
        let isLiked = marks.marks[comment.id] ?? comment.isLiked
        let likes = comment.likes + (isLiked == comment.isLiked ? 0 : isLiked ? 1 : -1)
        let rights = app.commentRights(for: song), canLike = rights.canLike && !rights.needsSignIn
        return HStack(spacing: 6) {
            if comment.timeMs > 0 {
                Text(Date(timeIntervalSince1970: Double(comment.timeMs) / 1000), format: .dateTime.year().month().day())
            }
            Spacer(minLength: 0)
            if let reply {
                Button(action: reply) { Image(systemName: "bubble.right").frame(minWidth: 44, minHeight: 44).contentShape(.rect) }.accessibilityLabel("回复")
            }
            Button {
                let wanted = !isLiked, account = app.commenter(on: song)
                marks.set(comment.id, wanted) {
                    try await app.core.comments.setLiked(song: song, commentId: comment.id, liked: wanted, userId: account)
                } failed: { app.report($0) }
            } label: {
                Label { if likes > 0 { Text(compactCount(likes)).monospacedDigit() } } icon: { Image(systemName: isLiked ? "hand.thumbsup.fill" : "hand.thumbsup") }
                    .frame(minWidth: 44, minHeight: 44, alignment: .trailing).contentShape(.rect)
            }
            .foregroundStyle(isLiked ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
            .disabled(!canLike || isStale || marks.sending.contains(comment.id))
            .accessibilityLabel("点赞")
            .accessibilityAddTraits(isLiked ? .isSelected : [])
            .accessibilityValue(Text(verbatim: "\(likes)"))
        }
        .font(.footnote)
        .foregroundStyle(.tertiary)
        .buttonStyle(.plain)
        // 点得到的范围够大，看上去不多占地方
        .padding(.vertical, -9)
    }

    private func thread(_ open: @escaping () -> Void) -> some View {
        Button(action: open) {
            VStack(alignment: .leading, spacing: 5) {
                ForEach(comment.previews.prefix(2), id: \.id) { item in
                    Text("\(Text(item.userName).foregroundStyle(.secondary))：\(item.text)").lineLimit(2)
                }
                Text("\(replies) 条回复").foregroundStyle(.tint)
            }
            .font(.footnote)
            .padding(10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(.fill.quaternary, in: .rect(cornerRadius: 10))
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }
}

/// 正文里的表情代码换成小图；图没到之前先显示代码
private struct CommentText: View {
    let text: String
    let emotes: [CommentEmote]
    @ScaledMetric(relativeTo: .body) private var side: CGFloat = 21
    @State private var images: [String: UIImage] = [:]

    var body: some View {
        rendered.task(id: text) {
            let used = emotes.filter { text.contains($0.token) }
            for emote in used where images[emote.token] == nil {
                guard let image = await ImagePipeline.shared.image(emote.url, pixels: 120) else { continue }
                let size = CGSize(width: side, height: side)
                images[emote.token] = UIGraphicsImageRenderer(size: size).image { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
            }
        }
    }

    private var rendered: Text {
        guard !images.isEmpty else { return Text(verbatim: text) }
        var result = Text(verbatim: "")
        var rest = text[...]
        while !rest.isEmpty {
            // 找最靠前的一个表情
            let next = images.keys.compactMap { token in rest.range(of: token).map { (token, $0) } }.min { $0.1.lowerBound < $1.1.lowerBound }
            guard let (token, range) = next, let image = images[token] else { return Text("\(result)\(Text(verbatim: String(rest)))") }
            let before = Text(verbatim: String(rest[..<range.lowerBound]))
            result = Text("\(result)\(before)\(Text(Image(uiImage: image)).baselineOffset(-4))")
            rest = rest[range.upperBound...]
        }
        return result
    }
}

private struct CommentPictures: View {
    let pictures: [CommentPicture]
    @State private var shown: PictureRequest?

    var body: some View {
        FlowLayout(spacing: 6) {
            ForEach(Array(pictures.enumerated()), id: \.offset) { index, picture in
                Button { shown = PictureRequest(references: pictures.map(\.url), index: index) } label: {
                    CoverImage(reference: picture.url, size: pictures.count == 1 ? 180 : 96, cornerRadius: 10, symbol: "photo")
                }
                .buttonStyle(.pressable(0.96))
                .accessibilityLabel("查看图片")
            }
        }
        .fullScreenCover(item: $shown) { PictureViewer(request: $0) }
    }
}

extension CommentSort {
    var title: LocalizedStringKey {
        switch self {
        case .newest: "最新"
        case .recommended: "推荐"
        default: "最热"
        }
    }
}
