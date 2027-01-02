import SwiftUI

// 这里的排版 SwiftUI 可能放到后台线程算，不能归主线程

/// 自动换行地排一组小块
nonisolated struct FlowLayout: Layout {
    var spacing: CGFloat = 8
    /// 每一行都居中，不靠左
    var isCentered = false

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        let rows = arrange(subviews, width: proposal.width ?? .infinity)
        return CGSize(width: proposal.width ?? rows.map(\.width).max() ?? 0, height: rows.last.map { $0.y + $0.height } ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        for row in arrange(subviews, width: bounds.width) {
            let start = bounds.minX + (isCentered ? max(0, bounds.width - row.width) / 2 : 0)
            for (index, x) in zip(row.items, row.xs) {
                let fits = Self.measure(subviews[index], within: bounds.width).proposal
                subviews[index].place(at: CGPoint(x: start + x, y: bounds.minY + row.y + row.height / 2), anchor: .leading, proposal: fits)
            }
        }
    }

    private struct Row {
        var items: [Int] = []
        var xs: [CGFloat] = []
        var width: CGFloat = 0
        var height: CGFloat = 0
        var y: CGFloat = 0
    }

    /// 一块就比整行还宽的，按行宽再量一次，让它自己换行或者缩小
    private static func measure(_ item: LayoutSubview, within width: CGFloat) -> (size: CGSize, proposal: ProposedViewSize) {
        let ideal = item.sizeThatFits(.unspecified)
        guard ideal.width > width else { return (ideal, .unspecified) }
        let narrow = ProposedViewSize(width: width, height: nil)
        return (item.sizeThatFits(narrow), narrow)
    }

    private func arrange(_ subviews: Subviews, width: CGFloat) -> [Row] {
        var rows = [Row()]
        for index in subviews.indices {
            let size = Self.measure(subviews[index], within: width).size
            if !rows[rows.count - 1].items.isEmpty, rows[rows.count - 1].width + spacing + size.width > width {
                let last = rows[rows.count - 1]
                rows.append(Row(y: last.y + last.height + spacing))
            }
            let x = rows[rows.count - 1].items.isEmpty ? 0 : rows[rows.count - 1].width + spacing
            rows[rows.count - 1].items.append(index)
            rows[rows.count - 1].xs.append(x)
            rows[rows.count - 1].width = x + size.width
            rows[rows.count - 1].height = max(rows[rows.count - 1].height, size.height)
        }
        return rows
    }
}

/// 居中的一段字换行时，每一行尽量一样长，最后一行不会只剩一两个字。
/// 限了行数的字要再放一份不限行数的在后面，只用来量：光看高度分不清是换行还是省略了
nonisolated struct BalancedText: Layout {
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        subviews.first?.sizeThatFits(Self.fitted(subviews, within: proposal)) ?? .zero
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        let fitted = Self.fitted(subviews, within: proposal)
        for text in subviews { text.place(at: CGPoint(x: bounds.midX, y: bounds.midY), anchor: .center, proposal: fitted) }
    }

    /// 行数不变的前提下，能收到多窄就收到多窄。本来就放不下、有省略的，用足宽度
    private static func fitted(_ subviews: Subviews, within proposal: ProposedViewSize) -> ProposedViewSize {
        guard let shown = subviews.first, let text = subviews.last, let room = proposal.width, room.isFinite, text.sizeThatFits(.unspecified).width > room else { return proposal }
        let whole = ProposedViewSize(width: room, height: nil), widest = text.sizeThatFits(whole)
        guard shown.sizeThatFits(whole).height > widest.height - 0.5 else { return whole }
        var narrow = widest.width / 2, enough = widest.width
        while enough - narrow > 3 {
            let middle = (narrow + enough) / 2
            if text.sizeThatFits(ProposedViewSize(width: middle, height: nil)).height > widest.height + 0.5 { narrow = middle } else { enough = middle }
        }
        return ProposedViewSize(width: enough.rounded(.up), height: nil)
    }
}

/// 大小一样的卡片排成网格。能整除就整除，除不尽时最后一行拉宽补满，不留缺口
nonisolated struct EvenGrid: Layout {
    var minimum: CGFloat
    var spacing: CGFloat = 10

    static func columns(for count: Int, fitting most: Int) -> Int {
        let most = max(1, min(count, most))
        // 放得下四列以上时，宁可少几列也要排得整齐
        return stride(from: most, through: 4, by: -1).first { count % $0 == 0 } ?? most
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        let width = proposal.width ?? minimum * CGFloat(subviews.count)
        guard !subviews.isEmpty else { return CGSize(width: width, height: 0) }
        let plan = plan(width, subviews)
        let rows = (subviews.count + plan.columns - 1) / plan.columns
        return CGSize(width: width, height: CGFloat(rows) * (plan.height + spacing) - spacing)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        guard !subviews.isEmpty else { return }
        let plan = plan(bounds.width, subviews)
        for index in subviews.indices {
            let row = index / plan.columns, inRow = min(plan.columns, subviews.count - row * plan.columns)
            let width = cell(bounds.width, inRow)
            let origin = CGPoint(x: bounds.minX + CGFloat(index % plan.columns) * (width + spacing), y: bounds.minY + CGFloat(row) * (plan.height + spacing))
            subviews[index].place(at: origin, proposal: ProposedViewSize(width: width, height: plan.height))
        }
    }

    private func cell(_ width: CGFloat, _ columns: Int) -> CGFloat { max(0, (width - spacing * CGFloat(columns - 1)) / CGFloat(columns)) }

    private func plan(_ width: CGFloat, _ subviews: Subviews) -> (columns: Int, height: CGFloat) {
        let columns = Self.columns(for: subviews.count, fitting: Int((width + spacing) / (minimum + spacing)))
        let side = cell(width, columns)
        return (columns, subviews.map { $0.sizeThatFits(ProposedViewSize(width: side, height: nil)).height }.max() ?? 0)
    }
}

/// 多选时的按钮，每个一样宽。一行挤不下时排成上下对齐的两行，不像 `EvenGrid` 那样拉宽最后一行
nonisolated struct BatchLayout: Layout {
    private static let narrowest: CGFloat = 60
    private static let rowGap: CGFloat = 10

    static func columns(_ count: Int, width: CGFloat) -> Int { CGFloat(count) * narrowest <= width ? count : (count + 1) / 2 }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) -> CGSize {
        let width = proposal.replacingUnspecifiedDimensions(by: CGSize(width: CGFloat(subviews.count) * Self.narrowest, height: 0)).width
        let heights = rowHeights(subviews, width: width)
        return CGSize(width: width, height: heights.reduce(0, +) + Self.rowGap * CGFloat(max(0, heights.count - 1)))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Void) {
        guard !subviews.isEmpty else { return }
        let columns = Self.columns(subviews.count, width: bounds.width), cell = bounds.width / CGFloat(columns)
        var top = bounds.minY
        for (row, height) in rowHeights(subviews, width: bounds.width).enumerated() {
            for column in 0 ..< min(columns, subviews.count - row * columns) {
                let center = CGPoint(x: bounds.minX + cell * (CGFloat(column) + 0.5), y: top + height / 2)
                subviews[row * columns + column].place(at: center, anchor: .center, proposal: ProposedViewSize(width: cell, height: height))
            }
            top += height + Self.rowGap
        }
    }

    private func rowHeights(_ subviews: Subviews, width: CGFloat) -> [CGFloat] {
        guard !subviews.isEmpty else { return [] }
        let columns = Self.columns(subviews.count, width: width)
        let heights = subviews.map { $0.sizeThatFits(ProposedViewSize(width: width / CGFloat(columns), height: nil)).height }
        return stride(from: 0, to: heights.count, by: columns).map { heights[$0 ..< min($0 + columns, heights.count)].max() ?? 0 }
    }
}
