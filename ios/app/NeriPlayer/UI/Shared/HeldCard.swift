import SwiftUI

extension View {
    /// 长按出菜单。弹起来的是一张有底色的卡片：列表里的一行本身是透明的，直接弹起来会和下面的字叠在一起
    func heldMenu<Items: View>(covers: [String], symbol: String = "music.note", isRound: Bool = false, title: Text, detail: Text? = nil, @ViewBuilder items: () -> Items) -> some View {
        contextMenu(menuItems: items) { HeldCard(covers: covers, symbol: symbol, isRound: isRound, title: title, detail: detail) }
    }
}

private struct HeldCard: View {
    let covers: [String]
    let symbol: String
    let isRound: Bool
    let title: Text
    let detail: Text?

    var body: some View {
        HStack(spacing: 14) {
            MosaicCover(covers: covers, size: 64, cornerRadius: isRound ? 32 : 10, symbol: symbol)
            VStack(alignment: .leading, spacing: 4) {
                title.font(.headline).lineLimit(2)
                detail?.font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .padding(14)
        .frame(width: 300)
        .background(Color(.secondarySystemGroupedBackground))
    }
}
