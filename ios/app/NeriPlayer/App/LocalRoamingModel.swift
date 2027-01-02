import NeriCore
import Observation
import SwiftUI

/// 本地漫游：选着什么、够不够歌、自动凑成的歌单。挑歌的规则和安卓是同一份代码
@Observable
final class LocalRoamingModel {
    private(set) var state = LocalRoamingState(pick: .any, running: nil, isStarting: false, shortages: 0)
    /// 曲库还没读出来时为空
    private(set) var overview: RoamingOverview?
    private(set) var sources: [RoamingSource] = []
    /// 正在多选时，选中的自动歌单；不在多选时为空
    private(set) var picked: Set<RoamingPick>?
    /// 选中的这些歌单里的歌，每首一次。只在多选时留着
    private(set) var pickedSongs: [Song] = []
    /// 卡片上从左到右的心情，第一个是什么都行
    @ObservationIgnored let feelings: [(name: String?, mood: Mood?)]
    @ObservationIgnored private unowned let app: AppModel
    @ObservationIgnored private let core: LocalRoaming
    @ObservationIgnored private var subscription: Subscription?

    init(app: AppModel) {
        self.app = app
        core = app.core.localRoaming
        feelings = [(nil, nil)] + core.feelings.map { ($0.name, Mood(rawValue: $0.mood)) }
        subscription = core.observe { [weak self] state in MainActor.assumeIsolated { self?.changed(state) } }
    }

    var scenes: [String] { core.scenes }
    var leastSongs: Int { Int(core.leastSongs) }

    private func changed(_ state: LocalRoamingState) {
        let ranShort = state.shortages > self.state.shortages
        self.state = state
        if ranShort { app.show(ErrorKind.disliked.text, symbol: ErrorKind.disliked.symbol) }
    }

    /// 页面开着时才跟着曲库算
    func watch() async {
        let subscriptions = [
            core.observeOverview { [weak self] value in MainActor.assumeIsolated { self?.show(value) } },
            core.observeSources { [weak self] list in MainActor.assumeIsolated { self?.sources = list } }
        ]
        defer {
            subscriptions.forEach { $0.cancel() }
            // 里面有每个歌单没分析过的歌，大曲库有几千首，离开这一页就不留着
            sources = []
        }
        while (try? await Task.sleep(for: .seconds(3_600))) != nil {}
    }

    private func show(_ value: RoamingOverview) {
        guard value != overview else { return }
        // 第一次直接摆好，之后再变才动
        if overview == nil { overview = value } else { withAnimation(Motion.gentle) { overview = value } }
    }

    /// 正在漫游时跟着换歌
    func choose(_ pick: RoamingPick) {
        guard pick != state.pick else { return }
        guard state.running == nil || !refuses() else { return }
        attempt { try await self.core.choose(next: pick) }
    }

    /// 给了 `album` 时只在那个自动歌单里漫游
    func start(_ album: RoamingPick? = nil) {
        guard !refuses() else { return }
        app.player.choose()
        attempt { try await self.core.start(album: album) }
    }

    func stop() { core.stop() }

    /// 挑几个歌单去预处理。漫游靠情绪挑歌，关着的话算不出来，要一起打开
    func prepare(_ chosen: Set<String>) -> [Song] {
        if !app.settings.insight.findsMood {
            app.settings.insight.findsMood = true
            app.insightSettingsChanged()
        }
        var seen: Set<String> = []
        return sources.filter { chosen.contains($0.key) }.flatMap(\.remaining).filter { seen.insert($0.key).inserted }
    }

    // MARK: 多选

    /// 已经在多选时就是再选上它；不给是先进到多选里再挑
    func beginPicking(_ album: RoamingPick? = nil) { picked = (picked ?? []).union([album].compactMap(\.self)) }

    func togglePick(_ album: RoamingPick) { picked?.formSymmetricDifference([album]) }

    func pickAll() {
        let all = Set(albums.map(\.pick))
        picked = picked == all ? [] : all
    }

    func stopPicking() { (picked, pickedSongs) = (nil, []) }

    /// 选的、歌单里的歌变了都重新合一次。歌变少后凑不成的歌单也就不算选着了
    func refreshPicked() async {
        guard let picked else { return pickedSongs = [] }
        let kept = albums.map(\.pick).filter(picked.contains)
        if kept.count < picked.count { return self.picked = Set(kept) }
        let songs = (try? await core.songsIn(albums: kept)) ?? []
        if !Task.isCancelled, self.picked == picked { pickedSongs = songs }
    }

    /// 每个选中的自动歌单各存一张
    func savePicked() {
        let chosen = albums.map(\.pick).filter { picked?.contains($0) ?? false }, names = chosen.map { $0.label(feelings) }
        guard !chosen.isEmpty else { return }
        app.perform {
            let titles = try await self.core.saveAlbums(albums: chosen, names: names)
            if titles.count == 1 { self.app.show("已存为本地歌单「\(titles[0])」") } else { self.app.show("已存为 \(titles.count) 个本地歌单") }
            self.stopPicking()
        }
    }

    private var albums: [RoamingAlbum] { overview?.albums ?? [] }

    private func refuses() -> Bool {
        guard app.isListeningTogether else { return false }
        app.show("一起听的时候不能开漫游", symbol: "person.2")
        return true
    }

    private func attempt(_ work: @escaping () async throws -> Void) {
        Task {
            do { try await work() } catch {
                if error.kind == .unavailable { app.show("没有符合的歌，换个选择试试", symbol: "waveform") } else { app.report(error) }
            }
        }
    }
}

extension RoamingPick {
    static let any = RoamingPick(feeling: nil, scene: nil, kinds: [], sources: [])

    func with(feeling: String?) -> RoamingPick { .init(feeling: feeling, scene: scene, kinds: kinds, sources: sources) }
    func with(scene: String?) -> RoamingPick { .init(feeling: feeling, scene: scene, kinds: kinds, sources: sources) }
    func with(kinds: Set<String>) -> RoamingPick { .init(feeling: feeling, scene: scene, kinds: kinds, sources: sources) }
    func with(sources: Set<String>) -> RoamingPick { .init(feeling: feeling, scene: scene, kinds: kinds, sources: sources) }

    /// 自动歌单的名字，也是正在漫游什么；哪一项都没限时就叫本地漫游
    func label(_ feelings: [(name: String?, mood: Mood?)]) -> String {
        // 类型之间是“或”，和其他几项的“且”分开写
        let kinds = sortedKinds.map { String(localized: RoamingText.kind($0)) }.joined(separator: "/")
        let mood = feeling.flatMap { name in feelings.first { $0.name == name }?.mood }.map { String(localized: $0.title) }
        let parts = [mood, scene.map { String(localized: RoamingText.scene($0)) }, kinds.isEmpty ? nil : kinds].compactMap(\.self)
        return parts.isEmpty ? String(localized: "本地漫游") : parts.joined(separator: " · ")
    }
}

/// 场景和类型在数据里的名字换成界面上的字
enum RoamingText {
    static func scene(_ name: String) -> LocalizedStringResource {
        switch name {
        case "STUDY": "学习"
        case "WORKOUT": "运动"
        case "COMMUTE": "出行"
        case "CAFE": "咖啡馆"
        default: "助眠"
        }
    }

    static func sceneSymbol(_ name: String) -> String {
        switch name {
        case "STUDY": "book"
        case "WORKOUT": "figure.run"
        case "COMMUTE": "tram"
        case "CAFE": "cup.and.saucer"
        default: "moon.zzz"
        }
    }

    /// 平台的曲风只有中文名，常见的换成界面语言，其余照原样显示
    static func kind(_ key: String) -> LocalizedStringResource {
        switch key {
        case "instrumental": "纯音乐"
        case "language:CHINESE": "中文"
        case "language:JAPANESE": "日语"
        case "language:KOREAN": "韩语"
        case "language:WESTERN": "欧美"
        case "genre:摇滚": "摇滚"
        case "genre:民谣": "民谣"
        case "genre:电子": "电音"
        case "genre:说唱", "genre:嘻哈说唱": "说唱"
        case "genre:节奏布鲁斯", "genre:R&B": "R&B"
        case "genre:爵士": "爵士"
        case "genre:古典": "古典"
        case "genre:布鲁斯", "genre:蓝调": "蓝调"
        case "genre:乡村": "乡村"
        case "genre:拉丁": "拉丁"
        case "genre:国风": "国风"
        case "genre:流行": "流行"
        default: "\(key.split(separator: ":", maxSplits: 1).last.map(String.init) ?? key)"
        }
    }
}
