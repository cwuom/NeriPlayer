import CoreHaptics
import Foundation
import NeriCore
import SwiftUI
import Testing
@testable import NeriPlayer

/// 模组画出来的东西里，由界面自己算的那几样
@MainActor
struct ModLookTests {
    private static let songs = (0..<5).map { song($0) }

    private static func song(_ index: Int, blocked: String? = nil) -> Song {
        Song(
            platform: .netease, id: "\(index)", title: "Song \(index)", artist: "", album: "", durationMs: 1000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: blocked
        )
    }

    /// 正在放第 `index` 首时，前后各两首是哪几首
    private func near(_ index: Int) -> [Int: Song] {
        [-2, -1, 1, 2].reduce(into: [:]) { $0[$1] = Self.songs.indices.contains(index + $1) ? Self.songs[index + $1] : nil }
    }

    private func deck(at index: Int) -> CoverDeck {
        let deck = CoverDeck()
        deck.canStep = { Self.songs.indices.contains(index + ($0 ? 1 : -1)) }
        deck.place(Self.songs[index], near: near(index))
        return deck
    }

    private func drag(_ deck: CoverDeck, by distance: CGFloat, velocity: CGFloat = 0) {
        deck.grab(at: 0)
        deck.pull(to: distance, width: 300)
        deck.release(velocity: velocity, width: 300)
    }

    /// 摆的时候宽度收窄成最长的那一行，折成几行必须和量的时候一样，不然会压住下面的内容
    @Test func rowsBreakTheSameWayWhenTheWidthShrinksToTheLongestRow() {
        let widths: [CGFloat] = [59.7, 59.7, 76.3, 59.7, 59.7, 92.9, 59.7], gap: CGFloat = 8.1
        let rows = ModFlow.rows(widths, in: 340, gap: gap)
        #expect(rows == [[0, 1, 2, 3], [4, 5, 6]])
        let longest = rows.map { $0.reduce(-gap) { $0 + widths[$1] + gap } }.max() ?? 0
        #expect(ModFlow.rows(widths, in: longest, gap: gap) == rows)
        #expect(ModFlow.rows(widths, in: longest - 1, gap: gap).count == 3)
        #expect(ModFlow.rows([500, 20], in: 100, gap: 8) == [[0], [1]])
        #expect(ModFlow.rows([], in: 100, gap: 8).isEmpty)
    }

    @Test func aListIsRefusedOnlyWhenNothingInItPlays() {
        let blocked = Self.song(0, blocked: "这首歌下架了")
        #expect([blocked, blocked].refusal == "这首歌下架了")
        #expect([blocked, Self.songs[1]].refusal == nil)
        #expect([Song]().refusal == nil)
    }

    /// 只能调音量的模组在 iOS 上没有用处。还能改分享文字、画页面，或者把播放状态告诉别的设备的就有，开关不能锁住
    @Test func onlyModsWithNothingToOfferAreLocked() {
        func rights(_ all: ModRightText...) -> [ModRight] {
            all.map { ModRight(id: $0.rawValue, isGranted: false, isRisky: false, isNew: false, isUnsupported: $0 == .volume) }
        }
        #expect(rights(.volume).isIdleHere)
        #expect(rights(.volume, .device, .playerRead).isIdleHere)
        #expect(!rights(.volume, .share).isIdleHere)
        #expect(!rights(.volume, .playerRead, .network).isIdleHere)
        #expect(!rights(.volume, .page).isIdleHere)
        #expect(!rights(.device).isIdleHere && !rights().isIdleHere)
    }

    /// 拖得够远就去换歌；歌真的换过来以后，停着的那张换了序号，画面上没有动
    @Test func aLongDragChangesTheSong() {
        let deck = deck(at: 2)
        var asked: [Bool] = []
        deck.step = { asked.append($0) }
        drag(deck, by: -120)
        #expect(asked == [true])
        #expect(deck.target == 1 && deck.base == 0)
        deck.place(Self.songs[3], near: near(3))
        #expect(deck.base == 1 && deck.target == 1 && deck.hasTurned)
        #expect(deck.scroll == 1)
        // 停下来只画中间这张，再按住时两边又有了：左边是刚才那首
        #expect(deck.cards(or: nil).map(\.id) == [1])
        deck.grab(at: 0)
        #expect(deck.cards(or: nil).map { $0.song?.key } == (1...4).map { Self.songs[$0].key })
        #expect(deck.cards(or: nil).map(\.id) == [-1, 0, 1, 2])
    }

    @Test(arguments: [(-60.0, 0.0, false), (-40, -900, true), (-120, 900, false), (120, 0, true)])
    func onlyAFarOrFastDragCounts(distance: CGFloat, velocity: CGFloat, changes: Bool) {
        let deck = deck(at: 2)
        var isAsked = false
        deck.step = { _ in isAsked = true }
        drag(deck, by: distance, velocity: velocity)
        #expect(isAsked == changes)
        #expect((deck.target != 0) == changes)
    }

    /// 那一边没有歌时只能拖开一点点，松手就回来
    @Test func thereIsNothingBeforeTheFirstSong() {
        let deck = deck(at: 0)
        deck.step = { _ in Issue.record("there is no song to go to") }
        deck.grab(at: 0)
        deck.pull(to: 200, width: 300)
        #expect(deck.scroll < 0 && deck.scroll > -0.2)
        deck.release(velocity: 2000, width: 300)
        #expect(deck.target == 0 && deck.scroll == 0)
    }

    /// 房间里不让换歌，或者模组没有换：等一会儿就回到原来那张
    @Test func theCoverComesBackWhenTheSongDoesNotChange() async throws {
        let deck = deck(at: 2)
        drag(deck, by: -200)
        #expect(deck.target == 1)
        // 机器忙的时候会晚一点，最多等五秒
        for _ in 0..<500 where deck.target != 0 { try await Task.sleep(for: .milliseconds(10)) }
        #expect(deck.target == 0 && deck.scroll == 0)
    }

    /// 拖着的时候这首正好放完，松手不能把刚开始的下一首也跳过去
    @Test func aSongThatEndsDuringADragIsNotSkipped() {
        let deck = deck(at: 1)
        deck.step = { _ in Issue.record("the new song was skipped") }
        deck.grab(at: 0)
        deck.pull(to: -150, width: 300)
        deck.place(Self.songs[2], near: near(2))
        // 换过来的就是拖出来的那张，接着滑到中间
        #expect(deck.base == 1 && deck.target == 1 && deck.hasTurned)
        deck.release(velocity: -900, width: 300)
        #expect(deck.target == 1 && deck.scroll == 1)

        // 往回拖着时换的是下一首，那张不在手里，留在原地换
        deck.grab(at: 0)
        deck.pull(to: 150, width: 300)
        deck.place(Self.songs[3], near: near(3))
        deck.release(velocity: 900, width: 300)
        #expect(deck.base == 1 && deck.target == 1 && deck.scroll == 1)

        // 再拖一次照常算数
        var asked: [Bool] = []
        deck.step = { asked.append($0) }
        drag(deck, by: 150)
        #expect(asked == [false])
    }

    /// 斜着往下拉是收起播放页，左右走得再远也不换歌
    @Test(arguments: [(CGSize(width: -120, height: 200), false), (CGSize(width: -120, height: 60), true), (CGSize(width: 120, height: -120), false)])
    func aSlantedPullDownKeepsTheSong(moved: CGSize, changes: Bool) {
        let deck = deck(at: 2)
        var isAsked = false
        deck.step = { _ in isAsked = true }
        deck.grab(at: 0)
        deck.pull(to: moved.width, width: 300)
        deck.end(moved: moved, velocity: 0, width: 300)
        #expect(isAsked == changes && !deck.isHeld)
        #expect((deck.target != 0) == changes)
    }

    /// 不是拖出来的换歌，封面在原地渐变，不滑动
    @Test func otherChangesHappenInPlace() {
        let deck = deck(at: 1)
        deck.place(Self.songs[2], near: near(2))
        #expect(deck.base == 0 && deck.scroll == 0 && !deck.hasTurned)
    }

    /// 系统的一条曲线最多 16 个点，多了要接成几条，中间不能断
    @Test func longVibrationsAreCutIntoSeveralCurves() throws {
        let shape = (0..<40).map { ModBuzzPoint(atMs: Int64($0 * 25), strength: Double($0) / 40, sharpness: 0.5) }
        let beats = [ModBuzzBeat(atMs: 0, millis: 1000, strength: 1, sharpness: 0.5, shape: shape), ModBuzzBeat(atMs: 1100, millis: 0, strength: 0.6, sharpness: 0.8, shape: [])]
        let pattern = try ModTouch.pattern(beats).exportDictionary()
        let entries = try #require(pattern[.pattern] as? [[CHHapticPattern.Key: Any]])
        let curves = entries.compactMap { $0[.parameterCurve] as? [CHHapticPattern.Key: Any] }
        let sizes = curves.compactMap { ($0[.parameterCurveControlPoints] as? [Any])?.count }
        #expect(sizes.allSatisfy { $0 <= 16 })
        #expect(curves.count == 8)
        #expect(entries.count { $0[.event] != nil } == 2)
    }

    /// 排好以后一块内容实际有多大
    private final class Placed { var size = CGSize.zero }

    private func placed(in width: CGFloat = 200, _ make: (AnyView) -> some View) -> CGSize {
        let note = Placed()
        let probe = AnyView(GeometryReader { room in
            note.size = room.size
            return Color.red
        })
        _ = ImageRenderer(content: make(probe).frame(width: width, height: 100, alignment: .topLeading)).uiImage
        return note.size
    }

    private func part(_ share: Float, _ content: AnyView) -> some View {
        ModFrame(width: ModsViewSize(dp: nil, part: KotlinFloat(float: share)), height: ModsViewSize(dp: 20, part: nil), ratio: nil, fill: []) { content }
    }

    /// 写了占上一层百分之几的内容，不管外面怎么排、外面自己占不占满，都只乘一次
    @Test(arguments: [ModAlign.start, .center, .stretch], [Axis.Set(), .horizontal])
    func sharesOfTheRoomAreTakenOnce(align: ModAlign, fill: Axis.Set) {
        let row = placed { probe in ModLine(isRow: true, gap: 0, align: align, justify: .start, fill: fill) { part(0.5, probe) } }
        // 自己不占满的一列里，拉伸是和最宽的那一项一样宽，百分之几没有固定的说法
        let column = align == .stretch && fill.isEmpty ? row : placed { probe in ModLine(isRow: false, gap: 0, align: align, justify: .start, fill: fill) { part(0.5, probe) } }
        let pile = placed { probe in ModPile(align: align, justify: .start, fill: fill) { part(0.5, probe) } }
        let flow = placed { probe in ModFlow(gap: 8, justify: .start, fillsWidth: !fill.isEmpty) { part(0.5, probe) } }
        for size in [row, column, pile, flow] { #expect(abs(size.width - 100) < 0.5 && abs(size.height - 20) < 0.5, "\(row) \(column) \(pile) \(flow)") }
    }

    /// 高度写死的一列里，写了占百分之几高的也只乘一次；拉伸只管宽，不能把高度弄丢
    @Test(arguments: [ModAlign.start, .center, .stretch])
    func tallSharesOfAColumnStayTheSame(align: ModAlign) {
        let size = placed { probe in
            ModLine(isRow: false, gap: 0, align: align, justify: .start, fill: [.horizontal, .vertical]) {
                ModFrame(width: ModsViewSize(dp: 30, part: nil), height: ModsViewSize(dp: nil, part: 0.5), ratio: nil, fill: []) { probe }
                Color.blue.frame(width: 10).layoutValue(key: ModWeight.self, value: 1)
            }
        }
        #expect(abs(size.height - 50) < 0.5, "\(size)")
    }

    /// 网页打不开时给重试；换地址、被规则拦下都不算出错
    @Test func onlyRealWebFailuresAreShown() {
        #expect(ModWebReader.trouble(URLError(.notConnectedToInternet)) == .offline)
        #expect(ModWebReader.trouble(URLError(.timedOut)) == .timeout)
        #expect(ModWebReader.trouble(URLError(.cancelled)) == nil)
        #expect(ModWebReader.trouble(NSError(domain: "WebKitErrorDomain", code: 102)) == nil)
    }
}
