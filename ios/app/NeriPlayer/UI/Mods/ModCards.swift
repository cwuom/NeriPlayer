import NeriCore
import SwiftUI

extension ModAbout: @retroactive @unchecked Sendable {}
extension ModCardItem: @retroactive @unchecked Sendable {}

/// 应用里的一个页面，以及它说的是哪个歌单、专辑或歌手。模组放在这里的按钮、卡片和菜单都要用
struct ModSpot {
    let bar: ModBar
    let about: ModAbout

    init(bar: ModBar, about: ModAbout) { (self.bar, self.about) = (bar, about) }

    /// 只属于账号自己的列表不告诉模组
    init?(_ collection: CollectionRef, mods: Mods) {
        guard let about = mods.about(collection: collection) else { return nil }
        self.init(bar: collection.kind == .artist ? .artist : collection.kind == .album ? .album : .playlist, about: about)
    }
}

/// 模组放在应用自己页面里的几块内容。取到之前和没有内容时都不占地方
struct ModCards: View {
    let bar: ModBar
    var about: ModAbout?
    /// 外面在每两项之间留的空，没有东西可看时收回来
    var spacing: CGFloat = 0
    @Environment(AppModel.self) private var app
    @State private var shown: Set<String> = []

    var body: some View {
        let items = app.mods.cards[bar] ?? []
        if !items.isEmpty {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(items, id: \.key) { item in
                    ModCard(item: item, link: app.mods.core.places.page(page: item.page, about: about)) { isShown in
                        withAnimation(Motion.gentle) { if isShown { shown.insert(item.key) } else { shown.remove(item.key) } }
                    }
                    // 歌单的歌曲数后来才载入完时，不必把整页重新打开
                    .id("\(item.key) \(about?.id ?? "")")
                    .padding(.top, item.key != items.first?.key && shown.contains(item.key) ? 24 : 0)
                }
            }
            .padding(.bottom, shown.isEmpty ? -spacing : 0)
            .buttonStyle(.borderless)
        }
    }
}

/// 一页开头的几块。太高的从下面截断，点标题看整页
private struct ModCard: View {
    let item: ModCardItem
    let link: ModPageLink
    let changed: (Bool) -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        ModPageHolder(link: link, use: .card) { model in
            let isShown = model.look.map { $0.isReady && !$0.isGone && !$0.parts.isEmpty } == true
            VStack(alignment: .leading, spacing: 4) {
                if isShown {
                    if !item.title.isEmpty {
                        SectionTitle(Text(verbatim: item.title)) {
                            Button { app.mods.core.places.open(link: link) } label: {
                                HStack(spacing: 4) {
                                    Text(verbatim: item.modName).lineLimit(1)
                                    Image(systemName: "chevron.right").font(.caption2.weight(.semibold))
                                }
                                .foregroundStyle(.secondary)
                            }
                        }
                    }
                    ModPageContent(model: model).frame(maxHeight: 480, alignment: .top).clipped()
                }
            }
            .onChange(of: isShown, initial: true) { changed(isShown) }
        }
    }
}

/// 只有菜单、放不下卡片的地方，写成打开整页的一行
struct ModCardLinks: View {
    let bar: ModBar
    var about: ModAbout?
    @Environment(AppModel.self) private var app

    var body: some View {
        ForEach((app.mods.cards[bar] ?? []).filter { !$0.title.isEmpty }, id: \.key) { item in
            Button { app.mods.core.places.open(link: app.mods.core.places.page(page: item.page, about: about)) } label: {
                Label { Text(verbatim: item.title) } icon: { Image(systemName: "puzzlepiece.extension") }
                Text(verbatim: item.modName)
            }
        }
    }
}

/// 模组加到菜单里的操作，排在最后，和应用自己的分开
struct ModMenuSection: View {
    let about: ModAbout?
    @Environment(AppModel.self) private var app

    var body: some View {
        if app.mods.hasMenu, let about {
            Section {
                ForEach(app.mods.core.menu(about: about), id: \.self) { entry in
                    Button { app.mods.core.runMenu(entry: entry, about: about) } label: {
                        Label { Text(verbatim: entry.title) } icon: {
                            if let art = ModArt(entry.shapes) { Image(uiImage: art.image(size: 24)) } else { Image(systemName: "puzzlepiece.extension") }
                        }
                    }
                }
            }
        }
    }
}
