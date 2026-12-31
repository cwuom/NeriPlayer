import NeriCore
import SwiftUI

/// YouTube Music 首页的全部推荐，往下滑接着取后面几排
struct YouTubeHomePage: View {
    let zoom: Namespace.ID
    /// 从哪里取，测试时换掉
    var read: ((_ cursor: String?) async throws -> FeedPage)?
    @Environment(AppModel.self) private var app
    @State private var feed = Loadable<FeedPage>.loading
    @State private var rows: [Row] = []
    /// 从头取过几次，前一次的下一页迟到了不能接到后一次上
    @State private var turn = 0
    /// 每取到一批加一，模组据此只整理新来的几排
    @State private var batches = 0
    @State private var next: String?
    @State private var isLoadingMore = false
    /// 连着几批一排能显示的都没有。好几批都这样就停下来等人点，不一直取下去
    @State private var barren = 0
    @State private var hasFailed = false
    @State private var attempt = 0
    /// 现在这几排是给谁、照什么设置取的
    @State private var loaded: String?
    @State private var showsLogin = false

    private struct Row {
        let section: DetailSection
        /// 模组整理过的样子，被拿空时整排不显示
        var arranged: DetailSection?
        var askedFor: Int32 = 0

        var shown: DetailSection { arranged ?? section }
        var isHidden: Bool { arranged.map { $0.songs.isEmpty && $0.collections.isEmpty } ?? false }
    }

    private struct Batch: Equatable { let count: Int; let revision: Int32 }

    var body: some View {
        ScrollView {
            switch feed {
            case .loading: ForEach(0..<3, id: \.self) { _ in ShelfPlaceholder(look: .cards).padding(.bottom, 24) }
            case .failed(let kind): FailureView(kind: kind) { attempt += 1 }.padding(.top, 80)
            // 前几批里一排能显示的都没有、后面还有时，走下面接着取
            case .ready(let first) where rows.isEmpty && next == nil:
                ContentUnavailableView {
                    Label("这里还没有内容", systemImage: "music.note.house")
                } description: {
                    // 平台自己说的原因，例如所在地区不开放
                    if let notice = first.notice { Text(verbatim: notice) }
                } actions: {
                    if app.accounts.youtube == nil { Button("登录") { showsLogin = true }.buttonStyle(.borderedProminent).buttonBorderShape(.capsule) }
                }
                .padding(.top, 80)
            case .ready:
                LazyVStack(alignment: .leading, spacing: 14) {
                    ForEach(Array(rows.enumerated()).filter { !$0.element.isHidden }, id: \.offset) { index, row in
                        DetailShelf(section: row.shown, fillsPage: false, zoom: zoom).onAppear { if index >= rows.count - 2 { loadMore() } }
                    }
                    if hasFailed {
                        Button("后面的没有载入，点这里重试", action: loadMore).font(.subheadline).frame(maxWidth: .infinity, minHeight: 44)
                    } else if next != nil, barren > 4 {
                        if !isLoadingMore { LoadMoreButton(action: loadMore) }
                    } else if next != nil {
                        // 新来的几排全被模组藏起来时，露出来的就是它，接着取
                        ProgressView().frame(maxWidth: .infinity).padding(.vertical, 20).task(id: batches) { loadMore() }
                    }
                }
                .padding(.vertical, 8)
            }
        }
        .buildsRowMenusAtRest()
        .navigationTitle("YouTube Music")
        .refreshable { await load() }
        .task(id: "\(attempt)-\(audience)") {
            // 从下一页退回来时也会到这里，翻过的几排都留着
            if loaded != audience { await load() }
        }
        .task(id: Batch(count: batches, revision: app.mods.arranging.shelves)) { await arrange() }
        .sheet(isPresented: $showsLogin) { SignInSheet(site: .youtube) }
    }

    private var audience: String { "\(app.accounts.youtube?.userId ?? "")-\(app.settings.content.feedKey)" }

    private func page(after cursor: String?) async throws -> FeedPage {
        if let read { try await read(cursor) } else { try await app.core.catalog.youtubeHome(cursor: cursor) }
    }

    private func load() async {
        let audience = audience
        // 换了账号，前一个人的推荐不能留着
        if let loaded, loaded != audience { (rows, next, feed, self.loaded, isLoadingMore) = ([], nil, .loading, nil, false) }
        do {
            let first = try await page(after: nil)
            guard !Task.isCancelled, audience == self.audience else { return }
            loaded = audience
            turn += 1
            isLoadingMore = false
            withAnimation(Motion.gentle) {
                rows = first.sections.map { Row(section: $0) }
                batches += 1
                next = first.next
                barren = first.sections.isEmpty ? 1 : 0
                hasFailed = false
                feed = .ready(first)
            }
        } catch {
            guard !Task.isCancelled, !error.isCancellation, audience == self.audience else { return }
            // 下拉刷新没成，原来的还能看，说一声就行
            if !rows.isEmpty { return app.report(error) }
            // 之前取到的是空的，也要能再试
            loaded = nil
            withAnimation(Motion.gentle) { feed = .failed(error.kind) }
        }
    }

    private func arrange() async {
        let revision = app.mods.arranging.shelves
        if revision == 0 {
            if rows.contains(where: { $0.arranged != nil }) { withAnimation(Motion.gentle) { rows = rows.map { Row(section: $0.section) } } }
            return
        }
        for (index, row) in rows.enumerated() where row.askedFor != revision {
            let answer = (try? await app.mods.core.lists.youtubeSection(row: row.section)) ?? row.section
            guard !Task.isCancelled, rows.indices.contains(index), rows[index].section === row.section else { return }
            withAnimation(Motion.gentle) { (rows[index].arranged, rows[index].askedFor) = (answer, revision) }
        }
    }

    private func loadMore() {
        guard let cursor = next, !isLoadingMore else { return }
        isLoadingMore = true
        hasFailed = false
        let turn = turn
        Task {
            let page = try? await page(after: cursor)
            // 期间下拉刷新过或者换了账号，这一页就不要了
            guard turn == self.turn, next == cursor else { return }
            isLoadingMore = false
            guard let page else { return hasFailed = true }
            rows += page.sections.map { Row(section: $0) }
            batches += 1
            barren = page.sections.isEmpty ? barren + 1 : 0
            next = page.next == cursor ? nil : page.next
        }
    }
}
