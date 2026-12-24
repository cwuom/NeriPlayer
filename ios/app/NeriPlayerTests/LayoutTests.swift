import CoreGraphics
import Testing
@testable import NeriPlayer

struct LayoutTests {
    /// 八张统计卡片：手机三列补满末行，平板四列或八列，都不留缺口
    @Test(arguments: [(3, 3), (4, 4), (7, 4), (8, 8), (12, 8), (2, 2), (0, 1)])
    func tilesFillTheirRows(most: Int, expected: Int) {
        #expect(EvenGrid.columns(for: 8, fitting: most) == expected)
    }

    /// 手机一列，竖着的平板两列，13 英寸横过来三列；每一列都完整，后面露出一点边
    @Test(arguments: [(402.0, 1.0), (834, 2), (1086, 3)])
    func songColumnsAreShownWhole(width: CGFloat, columns: CGFloat) {
        let used = 20 + columns * SongPages.columnWidth(in: width) + (columns - 1) * 16
        #expect(used < width - 16 && used > width - 60)
    }

    @Test func fewTilesStayOnOneRowWhenTheyFit() {
        #expect(EvenGrid.columns(for: 5, fitting: 6) == 5)
        #expect(EvenGrid.columns(for: 5, fitting: 3) == 3)
    }
}
