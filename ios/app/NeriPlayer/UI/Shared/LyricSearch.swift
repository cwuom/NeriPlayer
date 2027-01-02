import NeriCore
import Observation
import SwiftUI

/// 一个页面上的歌词搜索。怎么找、什么时候联网都在核心里，和安卓是同一份，这里只把结果交给界面
@Observable
final class LyricFinder {
    private(set) var findings = LyricFinder.nothing
    @ObservationIgnored private let work = Work()

    /// 页面走了以后要在主线程上停掉的东西
    private final class Work {
        var search: LyricSongSearch?
        var watching: NeriCore.Subscription?
        /// 核心里现在放的是哪一版列表，是不是已经载入完了
        var listing: (version: UUID, isComplete: Bool)?

        func stop() {
            watching?.cancel()
            search?.clear()
        }
    }

    private static let nothing = LyricFindings(words: "", stage: .idle, songs: [], elsewhereTitle: nil, elsewhereArtist: "", foundNoMore: false)

    nonisolated deinit {
        let work = work
        Task { @MainActor in work.stop() }
    }

    /// 在整个媒体库里找。按名字找完以后再叫它，[hasOthers] 是按名字有没有找到
    func find(_ words: String, app: AppModel, hasOthers: Bool) {
        ready { app.core.searchLibraryLyrics() }.search(words: words, isOnline: !app.isOffline, asksItself: true, hasOtherMatches: hasOthers)
    }

    /// 只在一张列表里找
    func find(_ words: String, in songs: [Song], version: UUID, isComplete: Bool, app: AppModel, hasOthers: Bool) {
        let search = ready { app.core.searchListedLyrics() }
        if work.listing?.version != version || work.listing?.isComplete != isComplete {
            search.setSongs(songs: songs, isComplete: isComplete)
            work.listing = (version, isComplete)
        }
        search.search(words: words, isOnline: !app.isOffline, asksItself: true, hasOtherMatches: hasOthers)
    }

    func askOnline() { work.search?.askOnline() }

    func pause() { work.search?.pause() }

    func clear() {
        work.search?.clear()
        findings = Self.nothing
    }

    /// 这句话找完了，什么也没有。还没轮到它时不能说没有
    func hasNothing(for words: String) -> Bool { findings.words == words && findings.isEmpty }

    private func ready(_ open: () -> LyricSongSearch) -> LyricSongSearch {
        if let search = work.search { return search }
        let opened = open()
        work.search = opened
        work.watching = opened.observe { [weak self] next in MainActor.assumeIsolated { self?.findings = next } }
        return opened
    }
}

/// 为什么搜到这首歌：对上的那一句。没核对过的要说明白，免得以为歌词里真有这一句
struct LyricReason: View {
    let finding: LyricFinding
    @Environment(AppModel.self) private var app

    var body: some View {
        Group {
            if !finding.isSameSong { Text("同名歌曲，可能是别的版本") } else if finding.line.isEmpty { Text("联网找到，歌词没有核对") } else { Text(finding.marked(app.accentColor)).lineLimit(2) }
        }
        .font(.caption)
        .foregroundStyle(.secondary)
    }
}

extension LyricFinding {
    /// 对上的那几个字标成主题色。核心给的位置按 UTF-16 算
    func marked(_ accent: Color) -> AttributedString {
        let text = line as NSString, range = NSRange(location: Int(matchStart), length: Int(matchLength))
        guard NSMaxRange(range) <= text.length else { return AttributedString(line) }
        var match = AttributedString(text.substring(with: range))
        match.inlinePresentationIntent = .stronglyEmphasized
        match.foregroundColor = accent
        return AttributedString(text.substring(to: range.location)) + match + AttributedString(text.substring(from: NSMaxRange(range)))
    }
}

/// 结果后面的一行：正在找、可以联网找，或者联网得到的答复
struct LyricSearchStatus: View {
    let finder: LyricFinder
    /// 只在一张列表里找，说法不一样
    var isListed = false

    var body: some View {
        switch finder.findings.stage {
        case .reading: waiting("正在搜索已保存的歌词…")
        case .asking: waiting("正在联网查找这句歌词…")
        case .offering: asking("联网查找这句歌词")
        case .failed: asking("联网查找失败，点按重试")
        default: answer
        }
    }

    /// 有没有话要说。没有时列表里不留空行；[hasOthers] 是按名字找到了别的，页面上什么都没有时另有“未找到”，不再说没有更多
    static func isShown(_ findings: LyricFindings, hasOthers: Bool) -> Bool {
        switch findings.stage {
        case .idle: false
        case .done: findings.elsewhereTitle != nil || findings.foundNoMore && (hasOthers || !findings.songs.isEmpty)
        default: true
        }
    }

    @ViewBuilder
    private var answer: some View {
        let findings = finder.findings
        if let title = findings.elsewhereTitle {
            said(isListed ? "这句歌词出自《\(title)》（\(findings.elsewhereArtist)），不在这个歌单里" : "这句歌词出自《\(title)》（\(findings.elsewhereArtist)），不在你的歌单里")
        } else if findings.foundNoMore {
            said(isListed ? "联网没有在这个歌单里找到更多歌曲" : "联网没有在你的歌单里找到更多歌曲")
        }
    }

    private func said(_ text: LocalizedStringKey) -> some View {
        line(Image(systemName: "quote.bubble"), text).foregroundStyle(.secondary)
    }

    private func waiting(_ text: LocalizedStringKey) -> some View {
        line(ProgressView().controlSize(.small), text).foregroundStyle(.secondary)
    }

    private func asking(_ text: LocalizedStringKey) -> some View {
        Button { finder.askOnline() } label: { line(Image(systemName: "globe"), text).contentShape(.rect) }.buttonStyle(.borderless)
    }

    private func line(_ symbol: some View, _ text: LocalizedStringKey) -> some View {
        HStack(spacing: 10) {
            symbol.frame(width: 24).accessibilityHidden(true)
            Text(text).multilineTextAlignment(.leading)
            Spacer(minLength: 0)
        }
        .font(.subheadline)
        .frame(minHeight: 44)
    }
}

extension AppModel {
    /// 搜到的歌所在的地方，按当前语言写
    func title(of spot: LyricSpot) -> String {
        switch spot.kind {
        case .downloads: String(localized: "下载")
        case .history: String(localized: "最近播放")
        default: playlists.first { spot.kind == .playlist && $0.id == spot.playlistId }?.displayName ?? spot.name
        }
    }
}

/// 打开歌所在的歌单并滑到这首歌。在几个歌单里都有时先选一个
struct LyricPlaceButton: View {
    let finding: LyricFinding
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router

    var body: some View {
        let spots = finding.spots
        Group {
            if spots.count == 1 {
                Button { router.open(spots[0], locating: finding) } label: { glyph }
            } else if !spots.isEmpty {
                Menu {
                    Section("在歌单中查看") {
                        ForEach(Array(spots.enumerated()), id: \.offset) { _, spot in Button(app.title(of: spot)) { router.open(spot, locating: finding) } }
                    }
                } label: { glyph }
            }
        }
        .accessibilityLabel("在歌单中查看")
    }

    private var glyph: some View {
        Image(systemName: "music.note.list").font(.body).foregroundStyle(.secondary).frame(width: 40, height: 44).contentShape(.rect)
    }
}

extension Router {
    /// 从歌词结果过去看一首歌，打开后滑到它那一行
    func open(_ spot: LyricSpot, locating finding: LyricFinding) {
        let route: Route? = switch spot.kind {
        case .playlist: spot.playlistId == LocalPlaylist.filesId ? .localSongs : .playlist(id: spot.playlistId, name: AppModel.shared.title(of: spot))
        case .downloads: .downloads
        case .history: .history
        default: spot.collection.map { .collection($0) }
        }
        guard let route else { return }
        locating = finding
        open(route)
    }
}

/// 媒体库里歌单下面的歌词结果，点一首就从它开始放搜到的这些
struct LyricShelfResults: View {
    let finder: LyricFinder
    /// 上面按名字找到了歌单
    let hasPlaylists: Bool
    @Environment(AppModel.self) private var app

    var body: some View {
        let songs = finder.findings.songs
        VStack(alignment: .leading, spacing: 10) {
            if !songs.isEmpty {
                SectionTitle("歌词")
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 280), spacing: 24)], spacing: 14) {
                    ForEach(Array(songs.enumerated()), id: \.element.song.key) { index, finding in
                        let song = finding.song, place = finding.spots.first.map { app.title(of: $0) } ?? ""
                        SongRow(song: song, detail: [song.artist, place].filter { !$0.isEmpty }.joined(separator: " · "), lyric: finding, showsPlace: true) {
                            app.player.play(songs.map(\.song), at: index)
                        }
                    }
                }
                .padding(.leading, 20)
                .padding(.trailing, 10)
            }
            if LyricSearchStatus.isShown(finder.findings, hasOthers: hasPlaylists) { LyricSearchStatus(finder: finder).padding(.horizontal, 20) }
        }
    }
}
