import NeriCore
import SwiftUI
import Testing
@testable import NeriPlayer

/// 本地漫游的界面规则：标签排在哪、歌单叫什么名字、音柱和转盘
struct LocalRoamingTests {
    private let feelings: [(name: String?, mood: Mood?)] = [(nil, nil), ("CALM", .calm), ("SAD", .sad)]

    /// 升级以后新标签接在收藏后面；用户排过的顺序不动
    @Test func theNewTabFollowsSavedCollections() {
        #expect(LibrarySource.completed([]) == LibrarySource.allCases)
        #expect(LibrarySource.allCases.firstIndex(of: .roaming) == LibrarySource.allCases.firstIndex(of: .saved)! + 1)
        let stored = LibrarySource.allCases.filter { $0 != .roaming }
        #expect(LibrarySource.completed(stored) == LibrarySource.allCases)
        #expect(LibrarySource.completed(stored.reversed()).filter { $0 != .roaming } == stored.reversed())
        let moved = LibrarySource.completed([.netease, .saved, .local] + stored.filter { ![.netease, .saved, .local].contains($0) })
        #expect(moved.prefix(4) == [.netease, .saved, .roaming, .local])
        #expect(LibrarySource.completed(moved) == moved)
    }

    @Test func aPickIsNamedAfterWhatWasChosen() {
        func name(_ feeling: String?, _ scene: String?, _ kinds: Set<String>) -> String { RoamingPick(feeling: feeling, scene: scene, kinds: kinds, sources: []).label(feelings) }
        func text(_ resource: LocalizedStringResource) -> String { String(localized: resource) }
        #expect(name(nil, nil, []) == text("本地漫游"))
        #expect(name("SAD", nil, []) == text(Mood.sad.title))
        #expect(name("CALM", "STUDY", []) == "\(text(Mood.calm.title)) · \(text("学习"))")
        // 类型之间是“或”，先后不随集合变
        let both = name(nil, nil, ["language:CHINESE", "instrumental"])
        #expect(both == "\(text("纯音乐"))/\(text("中文"))")
        // 没见过的曲风照原样显示
        #expect(name(nil, nil, ["genre:后摇"]) == "后摇")
    }

    /// 四类情绪各一个轮廓，什么都行时又是另一个
    @Test func eachKindOfMoodHasItsOwnContour() {
        let contours = ([nil, .passionate, .happy, .calm, .sad] as [Mood?]).map(MoodContour.init)
        for one in contours.indices { for other in contours.indices where other > one { #expect(contours[one] != contours[other], "\(one) \(other)") } }
    }

    /// 起伏始终留在卡片里，一个来回首尾相接
    @Test(arguments: [nil] + Mood.allCases.map(Optional.some))
    func barsStayInsideTheCard(mood: Mood?) {
        let contour = MoodContour(mood)
        #expect(contour.heights.count == MoodContour.count)
        #expect(contour.heights.allSatisfy { $0 > 0 && $0 <= 1 } && contour.heights.max()! > 0.6)
        for bar in 0..<MoodContour.count {
            let sways = (0...32).map { contour.sway(bar, phase: Double($0) / 32) }
            #expect(sways.allSatisfy { $0 >= 0 && $0 <= 1.0001 } && abs(sways[0] - sways[32]) < 1e-6)
            #expect(sways.max()! - sways.min()! > 0.05, "第 \(bar) 根没有动")
        }
    }

    /// 柱子的高矮跟着转盘走，没有歌的缩成一个点
    @MainActor @Test func barsFollowTheDialAndTheSongCount() {
        let moods: [Mood?] = [nil] + Mood.allCases, look = MoodBarsView.Look(lit: 12, energy: 1, isRoaming: false, sways: false, isStill: true)
        let view = MoodBarsView(contours: moods.map(MoodContour.init), colors: moods.map { UIColor($0?.color ?? .red) }, look: look, position: 0)
        view.frame = CGRect(x: 0, y: 0, width: 295, height: 96)
        view.layoutIfNeeded()
        let bars = view.layer.sublayers!, width = bars[0].bounds.width
        #expect(bars.count == MoodContour.count && abs(width - 5) < 0.01 && abs(bars.last!.frame.maxX - 295) < 0.01)
        #expect(bars[..<12].allSatisfy { $0.bounds.height > width } && bars[12...].allSatisfy { $0.bounds.height == width })
        let first = bars[..<12].map(\.bounds.height)
        view.turn(to: 0.5)
        let between = bars[..<12].map(\.bounds.height)
        view.turn(to: 1)
        let second = bars[..<12].map(\.bounds.height)
        for index in first.indices { #expect(abs(between[index] - (first[index] + second[index]) / 2) < 0.01) }
        #expect(bars.allSatisfy { $0.animationKeys() == nil })
    }

    /// 放着歌时整段起伏交给系统，页面盖住或暂停就停下来
    @MainActor @Test func barsOnlySwayWhilePlaying() {
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 295, height: 96))
        var look = MoodBarsView.Look(lit: 30, energy: 1, isRoaming: true, sways: true, isStill: false)
        let view = MoodBarsView(contours: [.init(nil), .init(.calm)], colors: [.red, .blue], look: look, position: 0)
        view.frame = window.bounds
        window.addSubview(view)
        window.isHidden = false
        defer { window.isHidden = true }
        view.layoutIfNeeded()
        let bars = view.layer.sublayers!
        func sway() -> [CAKeyframeAnimation] { bars.compactMap { $0.animation(forKey: "sway") as? CAKeyframeAnimation } }
        #expect(sway().count == bars.count && sway().allSatisfy { $0.repeatCount == .infinity })
        // 手指带着转盘走到一半时先停下
        view.turn(to: 0.4)
        #expect(sway().isEmpty)
        view.turn(to: 1)
        #expect(sway().count == bars.count)
        look.sways = false
        view.update(contours: [.init(nil), .init(.calm)], colors: [.red, .blue], look: look)
        #expect(sway().isEmpty)
    }
}
