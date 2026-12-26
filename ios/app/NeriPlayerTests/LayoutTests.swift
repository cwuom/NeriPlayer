import CoreGraphics
import Foundation
import SwiftUI
import Testing
@testable import NeriPlayer

struct LayoutTests {
    /// 八张统计卡片：手机三列补满末行，平板四列或八列，都不留缺口
    @Test(arguments: [(3, 3), (4, 4), (7, 4), (8, 8), (12, 8), (2, 2), (0, 1)])
    func tilesFillTheirRows(most: Int, expected: Int) {
        #expect(EvenGrid.columns(for: 8, fitting: most) == expected)
    }

    /// 手机一列，竖着的平板两列，13 英寸横过来三列；每一列都完整，正好占满两边留白之间
    @Test(arguments: [(335.0, 1), (794, 2), (1046, 3)])
    func songColumnsAreShownWhole(room: CGFloat, columns: Int) {
        let layout = ColumnLayout(room: room, least: 300, spacing: 20, count: 7)
        #expect(layout.visible == columns)
        #expect(abs(layout.width * CGFloat(columns) + 20 * CGFloat(columns - 1) - room) < 0.01)
    }

    /// 页码点数的是能停下的位置，列数比一屏少时不翻页
    @Test func pagesFollowTheColumns() {
        let layout = ColumnLayout(room: 335, least: 150, spacing: 10, count: 5)
        #expect(layout.visible == 2 && layout.pages(5) == 4)
        #expect(layout.page(at: 0, of: 5) == 0)
        #expect(layout.page(at: layout.width + 10, of: 5) == 1)
        #expect(layout.page(at: 5000, of: 5) == 3)
        #expect(layout.page(at: -80, of: 5) == 0)
        let short = ColumnLayout(room: 335, least: 150, spacing: 10, count: 1)
        #expect(short.visible == 1 && short.pages(1) == 1 && short.width == 335)
    }

    /// 横着的一排按最高的那张占地方，排在很后面的也算；还没有卡片时留给载入和重试的那一格
    @MainActor @Test func railsLeaveRoomForTheirTallestCard() {
        func height(_ view: some View) -> CGFloat { UIHostingController(rootView: view).sizeThatFits(in: CGSize(width: 375, height: 10_000)).height }
        let cards = Array(0..<40)
        #expect(height(Rail(cards, id: \.self, words: { $0 == 33 ? 9 : 1 }) { Color.red.frame(width: 100, height: $0 == 33 ? 180 : 150) }) == 180)
        #expect(height(Rail(cards, id: \.self) { _ in Color.red.frame(width: 100, height: 150) }) == 150)
        #expect(height(Rail([Int](), id: \.self) { _ in Color.red } tail: { Color.blue.frame(width: 120, height: 72) }) == 72)
        #expect(cardWords("短", "有说明") > cardWords("没有说明的名字再长也没有它高"))
        #expect(cardWords("四个汉字") == cardWords("abcdefgh"))
    }

    @Test func fewTilesStayOnOneRowWhenTheyFit() {
        #expect(EvenGrid.columns(for: 5, fitting: 6) == 5)
        #expect(EvenGrid.columns(for: 5, fitting: 3) == 3)
    }

    /// 引导里的歌词预览唱完要接着从头滚，暂停多久都停在原处
    @MainActor @Test
    func theSampleSongGoesRoundAndKeepsItsPlaceWhilePaused() {
        var clock = PlayerSample.Clock()
        let count = PlayerSample.lines.count, later = Date.now.addingTimeInterval(PlayerSample.lineSeconds * (Double(count) + 0.5))
        #expect(clock.turn(later) == count)
        #expect(PlayerSample.line(clock.turn(later)).id == 0)
        #expect(abs(clock.position(later) - PlayerSample.lineSeconds / 2) < 0.1)

        clock.toggle()
        #expect(!clock.isPlaying)
        #expect(clock.elapsed(later) == clock.elapsed(later.addingTimeInterval(100)))

        let held = clock.elapsed(.now)
        clock.toggle()
        #expect(clock.isPlaying)
        #expect(abs(clock.elapsed(.now) - held) < 0.1)
    }
}
