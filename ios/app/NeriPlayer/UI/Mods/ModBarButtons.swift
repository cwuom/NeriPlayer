import NeriCore
import SwiftUI

extension ModBarItem: @retroactive @unchecked Sendable {}

/// 模组放在页面顶栏上的按钮。最多露出两个，再多就收进菜单，应用自己的按钮不会被挤走
struct ModBarButtons: View {
    let bar: ModBar
    var about: ModAbout?
    /// 不在系统的顶栏里，点得到的地方要自己留够
    var isLoose = false
    @Environment(AppModel.self) private var app

    var body: some View {
        let items = app.mods.bars[bar] ?? []
        let shown = items.count > 2 ? 1 : items.count
        ForEach(items.prefix(shown), id: \.key) { item in
            Button { app.mods.core.places.press(item: item, about: about) } label: { face(item).modifier(ModBadgeMark(text: item.badge)).frame(minWidth: isLoose ? 40 : nil, minHeight: isLoose ? 36 : nil).contentShape(.rect) }
                .accessibilityLabel(Text(verbatim: item.title))
                .accessibilityHint(Text("来自模组「\(item.modName)」"))
        }
        if items.count > shown {
            Menu {
                ForEach(items.dropFirst(shown), id: \.key) { item in
                    Button { app.mods.core.places.press(item: item, about: about) } label: {
                        Label { Text(verbatim: item.badge.map { $0.isEmpty ? item.title : "\(item.title) (\($0))" } ?? item.title) } icon: { face(item) }
                        Text(verbatim: item.modName)
                    }
                }
            } label: {
                Image(systemName: "puzzlepiece.extension").modifier(ModBadgeMark(text: items.dropFirst(shown).contains { $0.badge != nil } ? "" : nil))
                    .frame(minWidth: isLoose ? 40 : nil, minHeight: isLoose ? 36 : nil).contentShape(.rect)
            }
            .accessibilityLabel("更多操作")
        }
    }

    @ViewBuilder
    private func face(_ item: ModBarItem) -> some View {
        if let art = ModArt(item.shapes) { Image(uiImage: art.image(size: 24)) } else { Image(systemName: "puzzlepiece.extension") }
    }
}

private extension ModBarItem {
    var key: String { "\(modId)/\(id)" }
}

/// 角标。空文字只画一个小圆点
private struct ModBadgeMark: ViewModifier {
    let text: String?

    func body(content: Content) -> some View {
        content.overlay(alignment: .topTrailing) {
            if let text {
                if text.isEmpty {
                    Circle().fill(.red).frame(width: 8, height: 8).offset(x: 3, y: -2)
                } else {
                    Text(verbatim: String(text.prefix(4))).font(.system(size: 10, weight: .bold)).foregroundStyle(.white)
                        .padding(.horizontal, 4).frame(minWidth: 16, minHeight: 16).background(.red, in: .capsule).fixedSize().offset(x: 9, y: -7)
                }
            }
        }
    }
}
