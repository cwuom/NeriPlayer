import NeriCore
import SwiftUI

extension ModHomeClaim: @retroactive @unchecked Sendable {}

/// 模组的页面当首页用，标题、边距和下拉刷新都和应用自己的首页一样。脚本说这一页做完了也不管，首页没有上一层可以回去
struct ModHomePage: View {
    let owner: ModHomeClaim
    let link: ModPageLink
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router

    var body: some View {
        ModPageHolder(link: link, use: .home) { model in
            let title = model.look?.title ?? ""
            ScrollView {
                if let look = model.look, !look.isReady, !look.isGone, let trouble = look.trouble {
                    failure(trouble, retry: model.session.retry)
                } else {
                    ModPageContent(model: model).padding(.top, 4).padding(.bottom, 28)
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .refreshable { try? await model.session.refresh() }
            .navigationTitle(Text(verbatim: title.isEmpty ? owner.modName : title))
            .toolbarTitleDisplayMode(.inlineLarge)
            .toolbar {
                ModPageActions(model: model, most: 2)
                ToolbarItemGroup { ModBarButtons(bar: .home) }
                ToolbarItem { menu(model) }
            }
        }
    }

    /// 换掉首页的是谁、怎么回到原来的，点一下就看得到
    private func menu(_ model: ModPageModel) -> some View {
        Menu {
            Section("首页来自 \(owner.modName)") {
                Button("刷新", systemImage: "arrow.clockwise") { Task { try? await model.session.refresh() } }
                Button("首页设置", systemImage: "gearshape") { router.open(.setting(.home)) }
                Button("用回应用自己的首页", systemImage: "house", action: giveBack)
            }
        } label: {
            ModTile(look: owner.look, size: 28)
        }
        .accessibilityLabel("首页来自 \(owner.modName)")
    }

    private func failure(_ trouble: ModTrouble, retry: @escaping () -> Void) -> some View {
        ContentUnavailableView {
            Label("\(owner.modName) 没能载入首页", systemImage: "wifi.exclamationmark")
        } description: {
            Text(verbatim: trouble.words)
        } actions: {
            Button("重试", action: retry).buttonStyle(.borderedProminent).buttonBorderShape(.capsule)
            Button("用回应用自己的首页", action: giveBack).buttonStyle(.bordered).buttonBorderShape(.capsule)
        }
        .padding(.top, 60)
    }

    /// 点错了当场就能撤销，以后也可以在设置里再选它
    private func giveBack() {
        let homes = app.mods.core.homes, modId = owner.modId
        homes.choose(modId: nil)
        app.show("已经换回应用自己的首页。想再用模组的，可以到设置的“首页内容”里选择", symbol: "house", action: .init(title: "撤销") { homes.choose(modId: modId) })
    }
}

/// 设置里说首页现在归谁、怎么要回来。没有模组想要首页时不占地方
struct ModHomeSection: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        if let turn = app.mods.homeTurn, !turn.asking.isEmpty {
            let isPickable = turn.owner == nil || turn.asking.count > 1
            Section {
                ForEach(turn.asking, id: \.modId) { claim in
                    let isOwner = claim.modId == turn.owner?.modId
                    Button { app.mods.core.homes.choose(modId: claim.modId) } label: {
                        HStack(spacing: 12) {
                            ModTile(look: claim.look, size: 36)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(verbatim: claim.modName)
                                if !claim.summary.isEmpty { Text(verbatim: claim.summary).font(.caption).foregroundStyle(.secondary).lineLimit(3) }
                            }
                            Spacer(minLength: 0)
                            if isOwner { Image(systemName: "checkmark").font(.body.weight(.semibold)).foregroundStyle(.tint) }
                        }
                        .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    // 只有它一个时点了也不变，但不能变灰，看着像不能用
                    .allowsHitTesting(isPickable)
                    .accessibilityAddTraits(isOwner ? .isSelected : [])
                }
                if let owner = turn.owner {
                    NavigationLink(value: Route.mod(owner.modId)) { Text("\(owner.modName) 的设置") }
                    Button("用回应用自己的首页") { app.mods.core.homes.choose(modId: nil) }
                }
            } header: {
                Text("来自模组的首页")
            } footer: {
                switch turn.owner {
                case nil: Text("现在用的是应用自己的首页。选择一个模组，就把首页交给它")
                case let owner? where owner.page != nil: Text("\(owner.modName) 把首页换成了自己的页面。下面的设置都保留着，换回应用自己的首页后就能继续用")
                case let owner?: Text("首页各部分的先后由 \(owner.modName) 决定，它也可以藏起其中几个。你在下面关掉的部分不会再出现")
                }
            }
        }
    }
}
